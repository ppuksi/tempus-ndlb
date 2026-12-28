package com.eddyizm.tempus.ndlb

import android.content.Context
import android.util.Log
import com.eddyizm.tempus.R
import com.google.gson.Gson
import com.google.gson.JsonParseException
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class NdlbOutcome<out T> {
    data class Ok<T>(val value: T) : NdlbOutcome<T>()

    /**
     * `code` is the HTTP status when the bridge answered; 0 means it did not answer at all
     * (timeout, refused, no route). `message` is the bridge's own `error` text when it sent one,
     * else "HTTP <code>" — the UI never shows this raw, see [NdlbUi.describe].
     */
    data class Failed(val message: String, val code: Int = 0) : NdlbOutcome<Nothing>() {
        val isTransport: Boolean
            get() = code == 0
    }

    companion object {
        /**
         * `code` for a failure raised inside the app before any request left it (missing bridge
         * URL, no token, bad URL): the bridge was never asked, so it must not be reported as
         * "bridge not answering".
         */
        const val LOCAL = -1

        /** A local failure — see [LOCAL]. */
        @JvmStatic
        fun local(why: String): Failed = Failed(why, LOCAL)

        /** A vanished job/row: the bridge answered 404 and retrying the same id is pointless. */
        @JvmStatic
        fun isNotFound(outcome: NdlbOutcome<*>?): Boolean = outcome is Failed && outcome.code == 404
    }
}

/** What the UI is allowed to show a user for a failed call. */
object NdlbUi {
    /**
     * How much bottom room a scrolling ndlb page must leave for the overlays that sit ON TOP of
     * the content: the peek player bar (bottom_sheet_behavior_peek_height), the bottom navigation
     * bar and the system navigation bar. Owner (2026-12-22): "the menus and active song eats the
     * bottom tracks. Those boundaries should be respected. You have to check each screen!".
     *
     * Measured off the owner's screenshots: nav + system bar 123 dp, the peek player reaches ~245 dp
     * from the bottom, so the old 136 + 56 + 16 = 208 dp left the last rows under the player.
     */
    @JvmStatic
    fun bottomReserve(context: Context): Int {
        val dm = context.resources.displayMetrics
        val peek = context.resources.getDimensionPixelSize(R.dimen.bottom_sheet_behavior_peek_height)
        var sys = 0
        var c: Context? = context
        var act: android.app.Activity? = null
        while (c != null && act == null) {
            if (c is android.app.Activity) act = c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        if (act != null) {
            val ins = androidx.core.view.ViewCompat.getRootWindowInsets(act.window.decorView)
            if (ins != null) {
                sys = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).bottom
            }
        }
        // No insets yet (view not attached): fall back to a gesture-nav-sized bar instead of 0, so
        // the reserve can only be generous, never short (audit ndlb.73 LOW 12).
        if (sys <= 0) sys = (24 * dm.density).toInt()
        // 84 dp labelled BottomNavigationView + a 16 dp gap.
        return peek + sys + (100 * dm.density).toInt()
    }

    /**
     * One screen-friendly line: the service's own error text when it carried one, "<service> not
     * answering" for a transport failure, "<service> error <code>" for an unexplained one. Never a
     * bare HTTP code or a Java exception class (that reads as a bug in the app to the owner).
     * `service` is "bridge" for the bridge endpoints and "gigs service" for the gigs service — a dead gigs
     * host must not be reported as the bridge failing.
     */
    @JvmStatic
    @JvmOverloads
    fun describe(outcome: NdlbOutcome<*>?, service: String = "bridge"): String {
        if (outcome !is NdlbOutcome.Failed) return ""
        if (outcome.code == NdlbOutcome.LOCAL) return outcome.message.ifBlank { "$service not configured" }
        if (outcome.isTransport) return "$service not answering"
        if (outcome.code >= 500 && outcome.message.startsWith("HTTP ")) return "$service error " + outcome.code
        return outcome.message.ifBlank { "$service error " + outcome.code }
    }
}

/**
 * Client for the navidrome-lidarr-bridge. Three calls only (docs/API-CONTRACT.md):
 *
 *   GET  /missing?id=<navidrome artist id>[&refresh=1]   no auth, cached 600 s on the bridge
 *   POST /request {"mbid": "<release-group id>"}         needs X-NDLB-Token, NO Origin header
 *   POST /request-discography {"id": "<navidrome artist id>"}
 *
 * Deliberately a bare OkHttp client, not the app's Retrofit/Subsonic stack: different server,
 * different auth, and `/missing` is slow (5-30 s cold, Discogs + Lidarr + MusicBrainz), which is
 * why the timeouts here are long and the calls belong on a background thread.
 *
 * The token is sent as a header and is NEVER logged. A native client sends no `Origin`, which is
 * exactly what the bridge's POST guard expects (it fails a browser origin, accepts the token).
 */
object NdlbApi {
    private const val TAG = "NdlbApi"
    private const val JSON = "application/json"
    private const val TOKEN_HEADER = "X-NDLB-Token"

    private val gson = Gson()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(150, TimeUnit.SECONDS)   // /missing cold is 5-30 s; /request may import an artist
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(200, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Pure so it can be unit-tested without a Context. */
    fun missingUrl(baseUrl: String, artistId: String, refresh: Boolean): String {
        val base = baseUrl.trim().trimEnd('/')
        val id = java.net.URLEncoder.encode(artistId, "UTF-8")
        return if (refresh) "$base/missing?id=$id&refresh=1" else "$base/missing?id=$id"
    }

    fun missing(context: Context, artistId: String, refresh: Boolean = false): NdlbOutcome<NdlbMissing> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val id = artistId.trim()
        if (id.isEmpty()) return NdlbOutcome.local("no artist id")
        val url = missingUrl(base, id, refresh).toHttpUrlOrNull()
            ?: return NdlbOutcome.local("bad base URL")
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .get()
            .build()
        return execute(request, NdlbMissing::class.java)
    }

    /** `mbid` is the release-group id `/missing` hands back on each row. */
    fun requestAlbum(context: Context, mbid: String): NdlbOutcome<NdlbRequestResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        // A settings typo (a URL with no scheme) must not throw IllegalArgumentException on the
        // worker thread and die silently: it becomes a Failed like any other unreachable bridge.
        val url = "$base/request".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        val body = gson.toJson(mapOf("mbid" to mbid.trim())).toRequestBody(JSON.toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .header(TOKEN_HEADER, token)
            .post(body)
            .build()
        return execute(request, NdlbRequestResult::class.java, pageScoped = false)
    }

    fun requestDiscography(context: Context, artistId: String): NdlbOutcome<NdlbDiscographyResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "$base/request-discography".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        val body = gson.toJson(mapOf("id" to artistId.trim())).toRequestBody(JSON.toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .header(TOKEN_HEADER, token)
            .post(body)
            .build()
        return execute(request, NdlbDiscographyResult::class.java, pageScoped = false)
    }

    private fun <T> execute(
        request: Request,
        type: Class<T>,
        pageScoped: Boolean = true,
        via: OkHttpClient = client,
    ): NdlbOutcome<T> {
        val path = request.url.encodedPath
        val call = via.newCall(request)
        // Only page-scoped GETs join this set (see cancelPageReads): POSTs and job polls must
        // finish whatever the screen does.
        if (pageScoped) pageReads.add(call)
        return try {
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    // A refused POST (403) and the bridge's own 400/502 bodies are JSON; an HTML
                    // body means the bridge was restarting or a pooled connection was poisoned.
                    Log.d(TAG, "HTTP ${response.code} for $path: ${text.take(160)}")
                    return NdlbOutcome.Failed(errorText(text, response.code), response.code)
                }
                try {
                    val parsed = gson.fromJson(text, type)
                        ?: return NdlbOutcome.Failed("empty response", response.code)
                    NdlbOutcome.Ok(parsed)
                } catch (e: JsonParseException) {
                    Log.d(TAG, "unparseable JSON for $path: ${text.take(160)}")
                    NdlbOutcome.Failed("unparseable response", response.code)
                }
            }
        } catch (e: IOException) {
            if (call.isCanceled()) {
                // The page moved on and cancelPageReads() aborted this read: the reply is
                // dropped by the caller's generation check, so the message never reaches a user.
                Log.d(TAG, "cancelled (page moved on): $path")
                NdlbOutcome.local("superseded")
            } else {
                Log.d(TAG, "network error for $path: ${e.javaClass.simpleName}")
                NdlbOutcome.Failed(e.javaClass.simpleName)
            }
        } finally {
            pageReads.remove(call)
        }
    }

    /**
     * Reads that belong to a screen. When the screen moves on (clear() / render() / onDestroyView)
     * the page calls this, so a GET that is still hanging (a dead bridge, a 200 s /mixes yt-dlp
     * call) does not hold a pool thread and does not queue the next page behind itself
     * (cassandra, 2026-12-20 — `NdlbApi.execute` blocked for up to 200 s). POSTs and job polls
     * are NOT in the set: a Request or a Fetch that was sent must finish even if the page is gone.
     */
    private val pageReads: MutableSet<Call> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @JvmStatic
    fun cancelPageReads() {
        val it = pageReads.iterator()
        while (it.hasNext()) {
            val c = it.next()
            it.remove()
            try {
                c.cancel()
            } catch (ignored: java.lang.Exception) {
            }
        }
    }

    /** The bridge's own `{"error": ...}` text when it sent one, else "HTTP <code>". */
    private fun errorText(body: String, code: Int): String {
        if (body.isBlank()) return "HTTP $code"
        return try {
            val obj = com.google.gson.JsonParser.parseString(body).asJsonObject
            val err = obj.get("error")?.takeIf { !it.isJsonNull }?.asString
                ?: obj.get("message")?.takeIf { !it.isJsonNull }?.asString
            if (err.isNullOrBlank()) "HTTP $code" else err
        } catch (e: Exception) {
            "HTTP $code"
        }
    }

    /* ---------- Discover half (docs/DISCOVER-CONTRACT.md) ---------- */

    fun discover(context: Context, artistId: String?): NdlbOutcome<NdlbDiscover> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val q = if (artistId.isNullOrBlank()) "" else "?artist=" + java.net.URLEncoder.encode(artistId.trim(), "UTF-8")
        val url = "$base/discover$q".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(url).header("Accept", JSON).get().build(), NdlbDiscover::class.java)
    }

    @JvmOverloads
    fun artistInfo(context: Context, mbid: String, refresh: Boolean = false): NdlbOutcome<NdlbArtistInfo> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/artist?mbid=" + java.net.URLEncoder.encode(mbid.trim(), "UTF-8") +
            if (refresh) "&refresh=1" else ""
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbArtistInfo::class.java)
    }

    /** `GET /similar-songs?artist=<nd artist id>` — fresh tracks from the seed's neighbours. */
    @JvmOverloads
    fun similarSongs(context: Context, artistId: String, limit: Int = 12,
                     refresh: Boolean = false): NdlbOutcome<NdlbSimilarSongs> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/similar-songs?artist=" + java.net.URLEncoder.encode(artistId.trim(), "UTF-8") +
            "&limit=$limit" + if (refresh) "&refresh=1" else ""
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbSimilarSongs::class.java)
    }

    fun topSongs(context: Context, mbid: String, name: String, limit: Int = 20): NdlbOutcome<NdlbTopSongs> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/top-songs?mbid=" + java.net.URLEncoder.encode(mbid.trim(), "UTF-8") +
            "&name=" + java.net.URLEncoder.encode(name.trim(), "UTF-8") + "&limit=$limit"
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbTopSongs::class.java)
    }

    /** "Grab all" for a Discover artist: imports it into Lidarr and requests its studio albums. */
    fun requestArtist(context: Context, mbid: String): NdlbOutcome<NdlbArtistRequestResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "$base/request-artist".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        val body = gson.toJson(mapOf("mbid" to mbid.trim())).toRequestBody(JSON.toMediaType())
        return execute(Request.Builder().url(url).header("Accept", JSON).header(TOKEN_HEADER, token)
            .post(body).build(), NdlbArtistRequestResult::class.java, pageScoped = false)
    }

    /** Single-song Fetch: hands the pair to the Soulseek tracklane (202 -> job id, then poll). */
    @JvmOverloads
    fun track(context: Context, artist: String, title: String,
              durationSec: Double = 0.0): NdlbOutcome<NdlbTrackJob> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "$base/track".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        // durationSec is the length of the row on screen: without it a 3:30 original can be
        // returned for an 8:40 remix that shares the title (owner, 2026-12-19).
        val payload = mutableMapOf<String, Any>("artist" to artist.trim(), "title" to title.trim())
        if (durationSec > 0.0) payload["duration"] = durationSec
        val body = gson.toJson(payload).toRequestBody(JSON.toMediaType())
        return execute(Request.Builder().url(url).header("Accept", JSON).header(TOKEN_HEADER, token)
            .post(body).build(), NdlbTrackJob::class.java, pageScoped = false)
    }

    fun trackJob(context: Context, id: String): NdlbOutcome<NdlbTrackJob> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/track/" + java.net.URLEncoder.encode(id.trim(), "UTF-8")
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbTrackJob::class.java, pageScoped = false)
    }

    /* ---------- Discover tab endpoints (charts / search / remixes / mixes) ---------- */

    fun searchArtists(context: Context, q: String, limit: Int = 8): NdlbOutcome<NdlbSearchResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/search?q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8") + "&limit=$limit"
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbSearchResult::class.java)
    }

    fun charts(context: Context, genre: String, limit: Int = 50): NdlbOutcome<NdlbChart> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/charts?genre=" + java.net.URLEncoder.encode(genre.trim(), "UTF-8") + "&limit=$limit"
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbChart::class.java)
    }

    @JvmOverloads
    fun remixes(context: Context, title: String, artist: String, limit: Int = 12,
                refresh: Boolean = false): NdlbOutcome<NdlbRemixes> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/remixes?title=" + java.net.URLEncoder.encode(title.trim(), "UTF-8") +
            "&artist=" + java.net.URLEncoder.encode(artist.trim(), "UTF-8") + "&limit=$limit" +
            if (refresh) "&refresh=1" else ""   // the reload glyph: fresh seven-source fan-out
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbRemixes::class.java)
    }

    /** Pure so it can be unit-tested without a Context. `source=youtube` is the bridge default
     *  (left out of the URL); `sources`/`perSource` only matter for `source=mixed`. */
    @JvmStatic
    @JvmOverloads
    fun mixesUrl(baseUrl: String, q: String, limit: Int, source: String = "youtube",
                 sources: String = "", perSource: Int = 0): String {
        val base = baseUrl.trim().trimEnd('/')
        var url = "$base/mixes?q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8") + "&limit=$limit"
        if (!source.isNullOrBlank() && source != "youtube") {
            url += "&source=" + java.net.URLEncoder.encode(source, "UTF-8")
        }
        if (!sources.isNullOrBlank()) {
            url += "&sources=" + java.net.URLEncoder.encode(sources, "UTF-8")
        }
        if (perSource > 0) url += "&perSource=$perSource"
        return url
    }

    private val NTS_LINK_RE = Regex("(?:^|[\\s/])(?:www\\.)?nts\\.live(?:/|\\b)", RegexOption.IGNORE_CASE)
    private val RA_LINK_RE = Regex("(?:^|[\\s/])(?:www\\.)?ra\\.co(?:/|\\b)", RegexOption.IGNORE_CASE)
    private val RA_NUM_RE = Regex("^\\s*(ra|ex)\\.?\\s*\\d{2,4}\\b", RegexOption.IGNORE_CASE)

    /**
     * A pasted nts.live / ra.co link or an RA.<n> / EX.<n> episode number. The bridge routes
     * those to the NTS engine or the podcast (RA feed) engine INSIDE `source=mixed` only, so the
     * phone sends such a query through the mixed path whatever source chip is picked.
     */
    @JvmStatic
    fun isRoutedQuery(q: String?): Boolean {
        val s = (q ?: "").trim()
        if (s.isEmpty()) return false
        return NTS_LINK_RE.containsMatchIn(s) || RA_LINK_RE.containsMatchIn(s) ||
            RA_NUM_RE.containsMatchIn(s)
    }

    /** Pure: the POST /mix-fetch body. `url` + `title` are what the new engines need (their ids
     *  are not YouTube ids); empty fields are left out so the bridge applies its own defaults. */
    @JvmStatic
    @JvmOverloads
    fun mixFetchBody(id: String, artist: String = "", url: String = "",
                     title: String = ""): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["id"] = id.trim()
        if (!artist.isNullOrBlank()) out["artist"] = artist.trim()
        if (!url.isNullOrBlank()) out["url"] = url.trim()
        if (!title.isNullOrBlank()) out["title"] = title.trim()
        return out
    }

    @JvmOverloads
    fun mixes(context: Context, q: String, limit: Int = 12, source: String = "youtube",
              sources: String = "", perSource: Int = 0): NdlbOutcome<NdlbMixes> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = mixesUrl(base, q, limit, source, sources, perSource).toHttpUrlOrNull()
            ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbMixes::class.java)
    }

    /** `GET /mix-engines` — the bridge's own list of mix engines (the source chips mirror it). */
    fun mixEngines(context: Context): NdlbOutcome<NdlbMixEngines> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/mix-engines".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbMixEngines::class.java)
    }

    /**
     * `GET /chart-catalog` — the bridge's own chart table (every chart + its picker grouping):
     * what the Top Lists page draws instead of a static list (see [NdlbCharts]). Open GET, no
     * token, pure bridge data (no upstream call). pageScoped = false: the answer is cached per
     * process by [NdlbCharts], so it must not be aborted when the page moves on.
     */
    fun chartCatalog(context: Context): NdlbOutcome<NdlbChartCatalog> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/chart-catalog".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbChartCatalog::class.java, pageScoped = false)
    }

    /** `GET /release-group?mbid=` — album detail + tracklist. */
    fun releaseGroup(context: Context, mbid: String): NdlbOutcome<NdlbReleaseGroup> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/release-group?mbid=" + java.net.URLEncoder.encode(mbid.trim(), "UTF-8")
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbReleaseGroup::class.java)
    }

    /** Absolute URL of an artist picture through the bridge (302 -> image). Null when unconfigured. */
    fun artistImageUrl(context: Context, mbid: String): String? {
        val base = NdlbSettings.baseUrl(context) ?: return null
        if (mbid.trim().isEmpty()) return null
        return "$base/artist-image?mbid=" + java.net.URLEncoder.encode(mbid.trim(), "UTF-8")
    }

    /** Fresh signed preview URL for one Deezer track id. */
    fun freshPreview(context: Context, deezerId: String): NdlbOutcome<NdlbPreview> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        if (deezerId.trim().isEmpty()) return NdlbOutcome.local("no deezer id")
        val url = "$base/preview?deezerId=" + java.net.URLEncoder.encode(deezerId.trim(), "UTF-8")
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbPreview::class.java)
    }

    /** `GET /search-tracks?q=` — title search (Deezer), with ownership flags. */
    fun searchTracks(context: Context, q: String, limit: Int = 20): NdlbOutcome<NdlbTrackSearch> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/search-tracks?q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8") + "&limit=$limit"
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbTrackSearch::class.java)
    }

    /** `GET /mix-meta?id=` — a mix's date, views, channel, description. */
    fun mixMeta(context: Context, id: String): NdlbOutcome<NdlbMixMeta> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/mix-meta?id=" + java.net.URLEncoder.encode(id.trim(), "UTF-8")
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbMixMeta::class.java)
    }

    /** `POST /mix-fetch` — download that mix into the Navidrome mixes folder.
     *  `url` + `title` are required for hearthis.at / NTS / House-Mixes rows (the bridge hands
     *  them to mixlane; a YouTube/SoundCloud row works with just the id). */
    @JvmOverloads
    fun mixFetch(context: Context, id: String, artist: String = "", url: String = "",
                 title: String = ""): NdlbOutcome<NdlbMixJob> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context)
        if (token.isNullOrEmpty()) return NdlbOutcome.local("bridge token missing")
        val parsed = "$base/mix-fetch".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        val body = gson.toJson(mixFetchBody(id, artist, url, title)).toRequestBody(JSON.toMediaType())
        return execute(Request.Builder().url(parsed).header("Accept", JSON)
            .header("X-NDLB-Token", token).post(body).build(), NdlbMixJob::class.java, pageScoped = false)
    }

    /** `GET /mix-job?id=` — download state. */
    fun mixJob(context: Context, id: String): NdlbOutcome<NdlbMixJob> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/mix-job?id=" + java.net.URLEncoder.encode(id.trim(), "UTF-8")
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbMixJob::class.java, pageScoped = false)
    }

    /** `GET /lib-mixes?artist=` — the DJ sets already in the library for this artist. */
    fun libMixes(context: Context, artist: String, limit: Int = 10): NdlbOutcome<NdlbLibMixes> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val url = "$base/lib-mixes?artist=" + java.net.URLEncoder.encode(artist.trim(), "UTF-8") +
            "&limit=$limit"
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbLibMixes::class.java)
    }

    /* ---------- Gigs & Festivals (the gigs service, served by the bridge as a module) ---------- */

    private fun enc(v: String) = java.net.URLEncoder.encode(v.trim(), "UTF-8")

    /**
     * The gate every `/gigs/` call passes (plan 1A M3). The gigs base IS the bridge base, and a
     * request leaves the app only while the bridge's module map says `modules.gigs` is
     * `configured && available` (`GET /modules`, kept ~30 s per process by [NdlbModules]). A shut
     * gate is a local failure that names why no request was made, so the page prints the reason
     * instead of timing out against a route that is not there.
     */
    private class GigsGate(val base: String, val failure: NdlbOutcome.Failed?)

    private fun gigsGate(context: Context): GigsGate {
        val base = NdlbSettings.gigsUrl(context)
            ?: return GigsGate("", NdlbOutcome.local("bridge not configured"))
        if (!NdlbModules.gigsReady()) return GigsGate("", NdlbOutcome.local(NdlbModules.gigsNotReadyText()))
        return GigsGate(base, null)
    }

    /**
     * `GET /modules` — the bridge's module envelope (contract §5): which service modules the
     * bridge serves right now. An open GET, no token. Its own 8 s call timeout (the bridge probes
     * each module itself, so a slower answer is a dead bridge) on a client that shares the pool.
     */
    fun modules(context: Context): NdlbOutcome<NdlbModuleMap> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/modules".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbModuleMap::class.java, pageScoped = false, via = modulesClient)
    }

    private val modulesClient: OkHttpClient by lazy {
        client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    }

    /**
     * Pure, so the URL shape is unit-tested without a Context: `<bridge>/gigs/events?…` with the
     * facets the Gigs page sends, the optional ones only when set.
     */
    @JvmStatic
    fun gigsEventsUrl(
        base: String,
        from: String?,
        to: String?,
        sort: String,
        q: String?,
        country: String?,
        radiusKm: Int?,
        match: Boolean,
        limit: Int,
        offset: Int,
        loc: String?,
    ): String {
        val sb = StringBuilder(base.trim().trimEnd('/')).append("/gigs/events?sort=").append(enc(sort))
            .append("&limit=").append(limit).append("&offset=").append(offset)
        if (!from.isNullOrBlank()) sb.append("&from=").append(enc(from))
        if (!to.isNullOrBlank()) sb.append("&to=").append(enc(to))
        if (!q.isNullOrBlank()) sb.append("&q=").append(enc(q))
        if (!country.isNullOrBlank()) sb.append("&country=").append(enc(country))
        if (radiusKm != null) sb.append("&radiusKm=").append(radiusKm)
        // saved search location (GET /gigs/locations → id); blank = the service's home
        if (!loc.isNullOrBlank()) sb.append("&loc=").append(enc(loc))
        if (match) sb.append("&match=1")
        return sb.toString()
    }

    /**
     * `GET /gigs/events` — one page of events. The service caps `limit` at 200 (asked 400 on
     * 2026-12-20 and got 200), so the page walks the rest with `offset`.
     */
    @JvmOverloads
    fun gigsEvents(
        context: Context,
        from: String?,
        to: String?,
        sort: String = "date",
        q: String? = null,
        country: String? = null,
        radiusKm: Int? = null,
        match: Boolean = false,
        limit: Int = 150,
        offset: Int = 0,
        loc: String? = null,
    ): NdlbOutcome<NdlbGigsResponse> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val parsed = gigsEventsUrl(g.base, from, to, sort, q, country, radiusKm, match, limit, offset, loc)
            .toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbGigsResponse::class.java)
    }

    /** `GET /gigs/locations` — the service's home plus the saved search locations. */
    fun gigsLocations(context: Context): NdlbOutcome<NdlbGigsLocations> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val url = "${g.base}/gigs/locations".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        return execute(Request.Builder().url(url).header("Accept", JSON).get().build(),
            NdlbGigsLocations::class.java, pageScoped = false)
    }

    /**
     * `POST /gigs/locations {label, lat, lon}` — save a search location. A WRITE through the
     * bridge's token gate (contract §3.4: no Origin from a native client, so the token is the way
     * through; without it the bridge answers 403). Same header as every other ndlb POST.
     */
    fun gigsLocationAdd(context: Context, label: String, lat: Double, lon: Double): NdlbOutcome<NdlbGigsLocationAdd> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "${g.base}/gigs/locations".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        val body = gson.toJson(mapOf("label" to label, "lat" to lat, "lon" to lon))
            .toRequestBody(JSON.toMediaType())
        return execute(Request.Builder().url(url).header("Accept", JSON).header(TOKEN_HEADER, token).post(body).build(),
            NdlbGigsLocationAdd::class.java, pageScoped = false)
    }

    /** `DELETE /gigs/locations?id=` — drop a saved location (token-gated like the POST above). */
    fun gigsLocationDelete(context: Context, id: Int): NdlbOutcome<NdlbGigsLocations> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "${g.base}/gigs/locations?id=$id".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        return execute(Request.Builder().url(url).header("Accept", JSON).header(TOKEN_HEADER, token).delete().build(),
            NdlbGigsLocations::class.java, pageScoped = false)
    }

    /** `GET /gigs/cities` — city centres for the "add a location" picker. */
    fun gigsCities(context: Context): NdlbOutcome<NdlbGigsCities> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val url = "${g.base}/gigs/cities".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        return execute(Request.Builder().url(url).header("Accept", JSON).get().build(),
            NdlbGigsCities::class.java, pageScoped = false)
    }

    /** `POST /follow {label}` — follow a weekly show (bridge keeps the list, /shows reads it). */
    fun followShow(context: Context, label: String): NdlbOutcome<NdlbFollowResult> =
        followPost(context, mapOf("label" to label.trim()))

    /** `POST /follow {remove: label}` — stop following a weekly show. */
    fun unfollowShow(context: Context, labelOrKey: String): NdlbOutcome<NdlbFollowResult> =
        followPost(context, mapOf("remove" to labelOrKey.trim()))

    private fun followPost(context: Context, payload: Map<String, String>): NdlbOutcome<NdlbFollowResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.local("bridge token not set")
        val url = "$base/follow".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        val body = gson.toJson(payload).toRequestBody(JSON.toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .header(TOKEN_HEADER, token)
            .post(body)
            .build()
        return execute(request, NdlbFollowResult::class.java, pageScoped = false)
    }

    /** `GET /gigs/event?id=` — one event with the full lineup and links. */
    fun gigEvent(context: Context, id: String): NdlbOutcome<NdlbGigEvent> {
        val g = gigsGate(context)
        if (g.failure != null) return g.failure
        val url = "${g.base}/gigs/event?id=" + enc(id)
        val parsed = url.toHttpUrlOrNull() ?: return NdlbOutcome.local("bad gigs URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbGigEvent::class.java)
    }

    /* ---------- DJ sets, weekly shows, new & fresh, recent (bridge) ---------- */

    /** `GET /dj-sets?limit=` — the DJ sets already in the library. */
    @JvmOverloads
    fun djSets(context: Context, limit: Int = 50, pageScoped: Boolean = true): NdlbOutcome<NdlbDjSets> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/dj-sets?limit=$limit".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbDjSets::class.java, pageScoped)
    }

    /**
     * `GET /shows` — weekly shows: the latest episode online + the newest you own.
     * pageScoped = false from the settings page: a page change elsewhere must not cancel it.
     */
    @JvmOverloads
    fun shows(context: Context, pageScoped: Boolean = true): NdlbOutcome<NdlbShows> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/shows".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbShows::class.java, pageScoped)
    }

    /** `GET /latest?limit=` — new artists, new albums and fresh feed tracks. */
    fun latest(context: Context, limit: Int = 10): NdlbOutcome<NdlbLatest> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/latest?limit=$limit".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(), NdlbLatest::class.java)
    }

    /** `GET /recent?limit=` — the newest albums added to the library. */
    @JvmOverloads
    fun recent(context: Context, limit: Int = 10, pageScoped: Boolean = true): NdlbOutcome<NdlbRecent> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/recent?limit=$limit".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbRecent::class.java, pageScoped)
    }

    /**
     * `GET /status` — the bridge's health line, used by the settings page's Test connection.
     * pageScoped = false: the page that triggers it is the settings screen and a concurrent
     * page wipe elsewhere must not cancel the check.
     */
    fun status(context: Context): NdlbOutcome<NdlbStatus> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.local("bridge not configured")
        val parsed = "$base/status".toHttpUrlOrNull() ?: return NdlbOutcome.local("bad base URL")
        return execute(Request.Builder().url(parsed).header("Accept", JSON).get().build(),
            NdlbStatus::class.java, pageScoped = false)
    }

    /**
     * Calendar link (ICS) for an event — the phone's browser/calendar app opens it. Through the
     * bridge like every gigs read; null when the gate is shut (the page then offers no link).
     */
    fun gigsIcsUrl(context: Context, id: String): String? {
        val g = gigsGate(context)
        if (g.failure != null) return null
        return "${g.base}/gigs/ics?id=" + enc(id)
    }
}
