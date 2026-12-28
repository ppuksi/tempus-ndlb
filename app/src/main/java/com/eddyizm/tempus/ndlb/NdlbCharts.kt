package com.eddyizm.tempus.ndlb

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * `GET <bridge>/chart-catalog` — the Top Lists picker's table, served by the bridge — and the one
 * place the app reads it.
 *
 * The picker used to carry a static copy of the chart list in [NdlbDiscoverFragment] (`TL_GROUPS`
 * / `TL_KEYS` / `TL_LABELS`: 38 charts in six hand-kept groups). A chart added to the bridge's
 * CHART_GENRES stayed invisible in the app until a new build shipped. The bridge answers its own
 * grouping now (`groups[{key,label,items[{key,label}]}]` next to `charts[{key,label,kind}]`), and
 * the desktop fork reads the same answer, so a new chart shows up in both clients with no client
 * release:
 *
 *  - [picker] is what the screen draws: the bridge's groups, with every item that is not a chart
 *    the bridge serves (`charts[]`) dropped. That is how the `tracking` group goes: its item is
 *    the `__movers__` pseudo key, a movers lane and not a `/charts?genre=` chart — asking `/charts`
 *    for it answers 400. Every chart of `charts[]` sitting in no group is appended as a trailing
 *    "Bridge" group, exactly like the desktop fork's picker.
 *  - [FALLBACK] is the built-in table of the previous build, kept as the fallback for the two
 *    states where a catalog cannot be drawn: the first answer is still in flight, or the bridge
 *    refused (the page then draws a tappable note naming the bridge's reason). A stored
 *    chart/group id is validated against the CATALOG when one is there, never against these
 *    arrays: a chart the bridge adds is a valid position the moment the catalog names it, before
 *    the built-in table is ever touched again.
 *
 * One answer per process, kept [TTL_MS] (the catalog is pure data on the bridge: it changes only
 * when the bridge gains a chart): [refresh] from the page, [ensure] from the prefetch worker. A
 * failed refresh keeps the last good answer, and only the very first read stores a failure, so the
 * screen can say why it is on the built-in table. [stale] is the TTL test the page uses to decide
 * whether to ask again (a FAILED first answer is fresh for the TTL and the page offers a tap to
 * retry instead of looping).
 */
object NdlbCharts {
    private const val TAG = "NdlbCharts"
    const val TTL_MS = 10 * 60 * 1000L

    /** The trailing group for charts no bridge group lists (the desktop picker's key and label). */
    const val BRIDGE_GROUP = "bridge"
    const val BRIDGE_LABEL = "Bridge"

    /** One picker group: the chip row's keys and labels, in the bridge's order. */
    class Group(
        @JvmField val key: String,
        @JvmField val label: String,
        @JvmField val keys: Array<String>,
        @JvmField val labels: Array<String>,
    ) {
        fun has(key: String): Boolean = keys.contains(key)

        /** The bridge's own wording for a chart key; the key itself when it is not in this group. */
        fun labelOf(key: String): String = labels.getOrElse(keys.indexOf(key)) { key }
    }

    /** A resolved picker position: the group chip and the chart chip inside it. */
    class Pick(@JvmField val group: String, @JvmField val chart: String)

    /**
     * The built-in table = the pre-catalog `TL_*` arrays, verbatim (same order, same wording).
     * Deezer carries all 16 of its charts here, because the bridge's grouping puts the eight
     * "other genre" ones in the trailing Bridge group.
     */
    @JvmField
    val FALLBACK: List<Group> = listOf(
        Group(
            "deezer", "Deezer",
            arrayOf(
                "all", "pop", "rap", "rock", "dance", "electro", "rnb", "alternative",
                "jazz", "metal", "soul", "blues", "folk", "reggae", "classical", "latin",
            ),
            arrayOf(
                "Global Top", "Pop", "Rap / Hip-Hop", "Rock", "Dance", "Electro", "R&B", "Alternative",
                "Jazz", "Metal", "Soul & Funk", "Blues", "Folk", "Reggae", "Classical", "Latin",
            ),
        ),
        Group(
            "edm", "EDM Top 100",
            arrayOf("hardstyle", "trance", "techno", "tech-house", "house", "drum-and-bass", "dubstep", "hardcore"),
            arrayOf("Hardstyle", "Trance", "Techno", "Tech House", "House", "Drum & Bass", "Dubstep", "Hardcore"),
        ),
        Group(
            "hardstyle", "Hardstyle.com",
            arrayOf("hardstyle-com", "hardcore-com"),
            arrayOf("Hardstyle Top 100", "Hardcore Top 100"),
        ),
        Group(
            "beatport", "Beatport",
            arrayOf(
                "beatport-top", "beatport-releases-top", "beatport-hype", "beatport-hard-dance",
                "beatport-hard-techno", "beatport-trance", "beatport-techno", "beatport-tech-house",
                "beatport-house", "beatport-drum-bass", "beatport-dubstep", "beatport-psy-trance",
                "beatport-melodic",
            ),
            arrayOf(
                "Beatport Top 100", "Top 100 Releases", "Hype Top 100", "Hard Dance / Hardcore",
                "Hard Techno", "Trance", "Techno", "Tech House", "House", "Drum & Bass", "Dubstep",
                "Psy-Trance", "Melodic House & Techno",
            ),
        ),
        Group(
            "traxsource", "Traxsource",
            arrayOf("traxsource-top", "traxsource-preorders"),
            arrayOf("Traxsource Top 100", "Pre-orders"),
        ),
        Group(
            "spotify", "Spotify",
            arrayOf("spotify-global", "spotify-global-weekly", "spotify-finland", "spotify-finland-weekly"),
            arrayOf("Spotify Global", "Global Weekly", "Spotify Finland", "Finland Weekly"),
        ),
    )

    /* ---------- pure rules (unit-tested on the JVM, no Context) ---------- */

    /**
     * The groups one catalog answer yields. Empty when there is no answer, no groups, or every
     * group item is something the bridge does not serve as a chart — the caller then shows
     * [FALLBACK]. `charts[]` absent (a bridge answering groups only) means "trust the groups as
     * they are": nothing is filtered out and no Bridge group is added.
     */
    @JvmStatic
    fun groupsOf(outcome: NdlbOutcome<NdlbChartCatalog>?): List<Group> {
        val cat = (outcome as? NdlbOutcome.Ok)?.value ?: return emptyList()
        val raw = cat.groups ?: return emptyList()
        val charts = (cat.charts ?: emptyList()).mapNotNull { it.key?.trim()?.ifEmpty { null } }
        val known = charts.toSet()
        val listed = HashSet<String>()
        val out = ArrayList<Group>()
        for (g in raw) {
            val gkey = g.key?.trim().orEmpty()
            if (gkey.isEmpty()) continue
            val items = ArrayList<NdlbChartGroupItem>()
            for (it in g.items ?: emptyList()) {
                val k = it.key?.trim().orEmpty()
                if (k.isEmpty()) continue
                if (known.isNotEmpty() && !known.contains(k)) continue   // not a /charts lane (movers)
                if (!listed.add(k)) continue                             // a chart lives in one group
                items.add(it)
            }
            if (items.isEmpty()) continue
            out.add(
                Group(
                    gkey,
                    g.label?.trim()?.ifEmpty { null } ?: gkey,
                    items.map { it.key!!.trim() }.toTypedArray(),
                    items.map { it.label?.trim()?.ifEmpty { null } ?: it.key!!.trim() }.toTypedArray(),
                )
            )
        }
        val extra = ArrayList<NdlbChartRef>()
        for (c in cat.charts ?: emptyList()) {
            val k = c.key?.trim().orEmpty()
            if (k.isEmpty() || !listed.add(k)) continue
            extra.add(c)
        }
        if (extra.isNotEmpty()) {
            out.add(
                Group(
                    BRIDGE_GROUP, BRIDGE_LABEL,
                    extra.map { it.key!!.trim() }.toTypedArray(),
                    extra.map { it.label?.trim()?.ifEmpty { null } ?: it.key!!.trim() }.toTypedArray(),
                )
            )
        }
        return out
    }

    /** What the Top Lists page draws right now: the catalog's groups, else the built-in table. */
    @JvmStatic
    @JvmOverloads
    fun picker(outcome: NdlbOutcome<NdlbChartCatalog>? = peek()): List<Group> {
        val groups = groupsOf(outcome)
        return if (groups.isEmpty()) FALLBACK else groups
    }

    /** True while the page is drawing the built-in table (no catalog answer to draw). */
    @JvmStatic
    @JvmOverloads
    fun builtin(outcome: NdlbOutcome<NdlbChartCatalog>? = peek()): Boolean = groupsOf(outcome).isEmpty()

    /**
     * The catalog's `default` — the chart the bridge wants a cold open to land on (`all` today).
     * Null when there is no catalog answer or it names no default: the picker then keeps the old
     * rule (the asked group, else the first group's first chart).
     */
    @JvmStatic
    fun defaultOf(outcome: NdlbOutcome<NdlbChartCatalog>?): String? =
        ((outcome as? NdlbOutcome.Ok)?.value?.default)?.trim()?.ifEmpty { null }

    /**
     * Resolve a stored/asked position against [groups]: a chart the table knows keeps itself and
     * lands its group on the one that owns it; a chart nobody stored yet falls on the catalog's
     * [defaultKey] (in whatever group owns it); anything else falls to the group asked for, and to
     * that group's first chart. Never returns an empty chart while a group has one.
     */
    @JvmStatic
    @JvmOverloads
    fun resolve(
        groups: List<Group>,
        groupKey: String?,
        chartKey: String?,
        defaultKey: String? = null,
    ): Pick {
        if (groups.isEmpty()) return Pick(groupKey?.trim().orEmpty(), chartKey?.trim().orEmpty())
        val chart = chartKey?.trim().orEmpty()
        if (chart.isNotEmpty()) {
            for (g in groups) if (g.has(chart)) return Pick(g.key, chart)
        }
        val dflt = defaultKey?.trim().orEmpty()
        if (dflt.isNotEmpty()) {
            for (g in groups) if (g.has(dflt)) return Pick(g.key, dflt)
        }
        val want = groupKey?.trim().orEmpty()
        val g = groups.firstOrNull { it.key == want } ?: groups[0]
        return Pick(g.key, g.keys.firstOrNull() ?: "")
    }

    /** The table's own label for a chart key (falls back to the key itself). */
    @JvmStatic
    fun labelOf(groups: List<Group>, chartKey: String?): String {
        val key = chartKey?.trim().orEmpty()
        for (g in groups) if (g.has(key)) return g.labelOf(key)
        return key
    }

    /* ---------- one answer per process ---------- */

    // Lazy: the pure functions above are unit-tested on the JVM, where there is no Looper.
    private val MAIN: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val WORKER: ExecutorService by lazy {
        Executors.newSingleThreadExecutor(
            object : ThreadFactory {
                override fun newThread(r: Runnable): Thread =
                    Thread(r, "ndlb-chartcat").apply { isDaemon = true }
            }
        )
    }

    /** Guarded by `this`. */
    private var cached: NdlbOutcome<NdlbChartCatalog>? = null
    private var fetchedAt = 0L
    private var inFlight = false
    private val waiting = ArrayList<Runnable>()

    /**
     * Bumped by [clear]. A read that was in the air for the old bridge must not land on the new
     * one: without this, an answer to a request that started before the base URL changed was
     * stored with `fetchedAt = now` and read as fresh for a whole [TTL_MS], so the page kept the
     * old bridge's picker for ten minutes (audit ndlb.78 M1). [accept] drops any answer whose
     * generation is not the current one.
     */
    private var generation = 0

    /** The answer the page reads right now: null before the bridge has answered once. */
    @JvmStatic
    fun peek(): NdlbOutcome<NdlbChartCatalog>? = synchronized(this) { cached }

    /** True when there is nothing to read or the last read is older than [TTL_MS]. */
    @JvmStatic
    fun stale(): Boolean = synchronized(this) {
        fetchedAt == 0L || System.currentTimeMillis() - fetchedAt >= TTL_MS
    }

    /** Drop the cached answer: another bridge base URL means another chart table. */
    @JvmStatic
    fun clear() {
        synchronized(this) {
            cached = null
            fetchedAt = 0L
            inFlight = false
            waiting.clear()
            generation++
        }
    }

    /**
     * Ask the bridge when the answer is missing or older than [TTL_MS]; callers that arrive while
     * a read is running share its answer. `onAnswer` runs on the main thread after the answer that
     * is current has been stored — also when nothing had to be fetched. A plain Runnable so Java
     * callers pass an ordinary lambda.
     */
    @JvmStatic
    @JvmOverloads
    fun refresh(context: Context, onAnswer: Runnable? = null) {
        val app = context.applicationContext
        val fetchNow: Boolean
        val gen: Int
        synchronized(this) {
            if (onAnswer != null) waiting.add(onAnswer)
            if (inFlight) return
            fetchNow = cached !is NdlbOutcome.Ok || System.currentTimeMillis() - fetchedAt >= TTL_MS
            gen = generation
            if (fetchNow) inFlight = true
        }
        if (!fetchNow) {
            deliver()
            return
        }
        WORKER.execute {
            accept(read(app), gen)
            deliver()
        }
    }

    /**
     * Worker-thread form (the prefetch warm, the page's own thread): refresh when stale and
     * return whatever answer is current afterwards.
     */
    @JvmStatic
    fun ensure(context: Context): NdlbOutcome<NdlbChartCatalog>? {
        val app = context.applicationContext
        val need: Boolean
        val gen: Int
        synchronized(this) {
            need = cached !is NdlbOutcome.Ok || System.currentTimeMillis() - fetchedAt >= TTL_MS
            gen = generation
        }
        if (need) accept(read(app), gen)
        return peek()
    }

    /**
     * One read, never throwing: `NdlbApi.execute` folds IOException and bad JSON into Failed, and
     * anything else unchecked (a RuntimeException from the client itself, an OOM) would otherwise
     * skip [accept] and leave `inFlight` set forever — every later refresh would then register its
     * callback and never be answered (audit ndlb.78 L1).
     */
    private fun read(app: Context): NdlbOutcome<NdlbChartCatalog> = try {
        NdlbApi.chartCatalog(app)
    } catch (t: Throwable) {
        Log.d(TAG, "chart-catalog read threw " + t.javaClass.simpleName)
        NdlbOutcome.local("chart catalog read failed: " + t.javaClass.simpleName)
    }

    /**
     * Store one answer: an Ok always replaces the table, a failure only when nothing is cached.
     * An answer from another [generation] (the bridge was switched while this read was in the air)
     * is dropped whole: it must neither replace the table nor stamp `fetchedAt`, and it leaves
     * `inFlight` alone because the new bridge's own read owns it.
     */
    private fun accept(out: NdlbOutcome<NdlbChartCatalog>, gen: Int) {
        synchronized(this) {
            if (gen != generation) {
                Log.i(TAG, "chart-catalog answer dropped: bridge changed while it was in the air")
                return
            }
            fetchedAt = System.currentTimeMillis()
            if (out is NdlbOutcome.Ok) cached = out
            else if (cached == null) cached = out
            inFlight = false
        }
        Log.i(TAG, "chart-catalog answer: " + describe(out))
    }

    /** Hand the current answer to every waiting callback on the main thread. */
    private fun deliver() {
        val callbacks: List<Runnable>
        synchronized(this) {
            callbacks = ArrayList(waiting)
            waiting.clear()
        }
        MAIN.post { callbacks.forEach { it.run() } }
    }

    private fun describe(out: NdlbOutcome<NdlbChartCatalog>): String {
        if (out !is NdlbOutcome.Ok) return "failed: " + NdlbUi.describe(out)
        val v = out.value
        return "ok, charts=" + (v.charts?.size ?: 0) + ", groups=" + (v.groups?.size ?: 0) +
            ", picker=" + groupsOf(out).joinToString("+") { it.key + ":" + it.keys.size }
    }
}
