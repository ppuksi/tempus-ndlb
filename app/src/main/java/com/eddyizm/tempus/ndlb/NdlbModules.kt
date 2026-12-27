package com.eddyizm.tempus.ndlb

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * The bridge's module map — `GET <bridge>/modules` (module contract v1 §5) — and the one gate every
 * surface that reads a bridge module passes.
 *
 * The bridge is the only address the app knows (contract §1). The gigs service is a bridge module
 * (`modules.gigs`, prefix `/gigs/`), so a surface that reads it — the Gigs & Festivals tab, the
 * landing's gigs rail, the track menu's Gigs row — is shown only while `GET /modules` says the
 * module is `configured && available`, and `NdlbApi` lets no `/gigs/` request leave the app before
 * that (see `NdlbApi.gigsGate`).
 *
 * One answer per process, kept [TTL_MS] (the bridge's own health-probe cache is 30 s, so asking
 * more often learns nothing): [refresh] on a screen's entry, [ensureGigsReady] from a worker.
 * A failed refresh keeps the last good answer — a bridge restart must not blank the tab bar; the
 * page itself then says "bridge not answering" — and only the very first read may store a failure,
 * so the reason is on the screen instead of an empty tab.
 */
object NdlbModules {
    private const val TAG = "NdlbModules"
    const val GIGS = "gigs"
    const val TTL_MS = 30_000L

    // Lazy: the pure gate functions below (ready / notReadyText / stateText) are unit-tested on
    // the JVM, where there is no Looper; these are only touched by a real fetch.
    private val MAIN: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val WORKER: ExecutorService by lazy {
        Executors.newSingleThreadExecutor(
            object : ThreadFactory {
                override fun newThread(r: Runnable): Thread = Thread(r, "ndlb-modules").apply { isDaemon = true }
            }
        )
    }

    /** Guarded by `this`. */
    private var cached: NdlbOutcome<NdlbModuleMap>? = null
    private var fetchedAt = 0L
    private var inFlight = false
    private val waiting = ArrayList<Runnable>()

    /** The answer the gate reads right now: null before the bridge has answered once. */
    @JvmStatic
    fun peek(): NdlbOutcome<NdlbModuleMap>? = synchronized(this) { cached }

    /** Contract §5: a module is ready when its row says `configured && available`. Nothing else is. */
    @JvmStatic
    @JvmOverloads
    fun ready(outcome: NdlbOutcome<NdlbModuleMap>?, id: String = GIGS): Boolean {
        val row = (outcome as? NdlbOutcome.Ok)?.value?.modules?.get(id) ?: return false
        return row.configured == true && row.available == true
    }

    /** The gigs gate, read from the cached answer (false until the bridge answered once). */
    @JvmStatic
    fun gigsReady(): Boolean = ready(peek())

    /** Why the gigs gate is shut, as the line after "Gigs unavailable:" on the gigs page. */
    @JvmStatic
    fun gigsNotReadyText(): String = notReadyText(peek())

    /** Pure form of [gigsNotReadyText] over one answer (unit-tested on the JVM). */
    @JvmStatic
    fun notReadyText(outcome: NdlbOutcome<NdlbModuleMap>?): String {
        val out = outcome ?: return "gigs module not known yet (the bridge was not asked)"
        if (out !is NdlbOutcome.Ok) return "module state unavailable: " + NdlbUi.describe(out)
        val row = out.value.modules?.get(GIGS) ?: return "the bridge serves no gigs module"
        return when {
            row.configured != true -> "gigs module not configured on the bridge"
            row.available != true -> "gigs module not available on the bridge" + detailSuffix(row)
            else -> "gigs module not ready on the bridge"
        }
    }

    /** The gigs module's state for the settings note (never a URL, a probe number or a secret). */
    @JvmStatic
    fun gigsStateText(): String = stateText(peek())

    /** Pure form of [gigsStateText] over one answer (unit-tested on the JVM). */
    @JvmStatic
    fun stateText(outcome: NdlbOutcome<NdlbModuleMap>?): String {
        val out = outcome ?: return "not asked yet"
        if (out !is NdlbOutcome.Ok) return "unknown (" + NdlbUi.describe(out) + ")"
        val row = out.value.modules?.get(GIGS) ?: return "not served by the bridge"
        return when {
            row.configured != true -> "not configured on the bridge"
            row.available != true -> "configured, not available" + detailSuffix(row)
            else -> "configured and available on the bridge"
        }
    }

    private fun detailSuffix(row: NdlbModule): String =
        if (row.detail.isNullOrBlank()) "" else " (" + row.detail + ")"

    /**
     * Ask the bridge when the answer is missing or older than [TTL_MS]; callers that arrive while
     * a read is running share its answer. `onAnswer` runs on the main thread after the answer that
     * is current has been stored — also when nothing had to be fetched; it re-reads [gigsReady] /
     * [gigsStateText] itself. A plain Runnable so Java callers pass an ordinary lambda.
     */
    @JvmStatic
    @JvmOverloads
    fun refresh(context: Context, onAnswer: Runnable? = null) {
        val app = context.applicationContext
        val fetchNow: Boolean
        synchronized(this) {
            if (onAnswer != null) waiting.add(onAnswer)
            if (inFlight) return
            fetchNow = cached !is NdlbOutcome.Ok || System.currentTimeMillis() - fetchedAt >= TTL_MS
            if (fetchNow) inFlight = true
        }
        if (!fetchNow) {
            deliver()
            return
        }
        WORKER.execute {
            accept(NdlbApi.modules(app))
            deliver()
        }
    }

    /**
     * Worker-thread form (the prefetch warm, the landing's rail task): refresh when stale,
     * blocking until the answer is in, then say whether the gigs module is ready.
     */
    @JvmStatic
    fun ensureGigsReady(context: Context): Boolean {
        val app = context.applicationContext
        val stale = synchronized(this) {
            cached !is NdlbOutcome.Ok || System.currentTimeMillis() - fetchedAt >= TTL_MS
        }
        if (stale) accept(NdlbApi.modules(app))
        return gigsReady()
    }

    /** Store one answer by the rule in the class doc; `fetchedAt` always moves (the TTL is honest). */
    private fun accept(out: NdlbOutcome<NdlbModuleMap>) {
        synchronized(this) {
            fetchedAt = System.currentTimeMillis()
            if (out is NdlbOutcome.Ok) cached = out
            else if (cached == null) cached = out
            inFlight = false
        }
        Log.i(TAG, "modules answer: " + describe(out))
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

    private fun describe(out: NdlbOutcome<NdlbModuleMap>): String {
        if (out !is NdlbOutcome.Ok) return "failed: " + NdlbUi.describe(out)
        val row = out.value.modules?.get(GIGS)
            ?: return "ok, api_version=" + out.value.api_version + ", no gigs module"
        return "ok, api_version=" + out.value.api_version + ", gigs configured=" + row.configured +
            " available=" + row.available + " contract=" + row.contract
    }
}
