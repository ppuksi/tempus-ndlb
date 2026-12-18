package com.eddyizm.tempus.ndlb

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class NdlbOutcome<out T> {
    data class Ok<T>(val value: T) : NdlbOutcome<T>()
    data class Failed(val message: String) : NdlbOutcome<Nothing>()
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
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.Failed("bridge not configured")
        val id = artistId.trim()
        if (id.isEmpty()) return NdlbOutcome.Failed("no artist id")
        val url = missingUrl(base, id, refresh).toHttpUrlOrNull()
            ?: return NdlbOutcome.Failed("bad base URL")
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .get()
            .build()
        return execute(request, NdlbMissing::class.java)
    }

    /** `mbid` is the release-group id `/missing` hands back on each row. */
    fun requestAlbum(context: Context, mbid: String): NdlbOutcome<NdlbRequestResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.Failed("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.Failed("bridge token not set")
        // A settings typo (a URL with no scheme) must not throw IllegalArgumentException on the
        // worker thread and die silently: it becomes a Failed like any other unreachable bridge.
        val url = "$base/request".toHttpUrlOrNull() ?: return NdlbOutcome.Failed("bad base URL")
        val body = gson.toJson(mapOf("mbid" to mbid.trim())).toRequestBody(JSON.toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .header(TOKEN_HEADER, token)
            .post(body)
            .build()
        return execute(request, NdlbRequestResult::class.java)
    }

    fun requestDiscography(context: Context, artistId: String): NdlbOutcome<NdlbDiscographyResult> {
        val base = NdlbSettings.baseUrl(context) ?: return NdlbOutcome.Failed("bridge not configured")
        val token = NdlbSettings.token(context) ?: return NdlbOutcome.Failed("bridge token not set")
        val url = "$base/request-discography".toHttpUrlOrNull() ?: return NdlbOutcome.Failed("bad base URL")
        val body = gson.toJson(mapOf("id" to artistId.trim())).toRequestBody(JSON.toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", JSON)
            .header(TOKEN_HEADER, token)
            .post(body)
            .build()
        return execute(request, NdlbDiscographyResult::class.java)
    }

    private fun <T> execute(request: Request, type: Class<T>): NdlbOutcome<T> {
        val path = request.url.encodedPath
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    // A refused POST (403) and the bridge's own 400/502 bodies are JSON; an HTML
                    // body means the bridge was restarting or a pooled connection was poisoned.
                    Log.d(TAG, "HTTP ${response.code} for $path: ${text.take(160)}")
                    return NdlbOutcome.Failed("HTTP ${response.code}")
                }
                try {
                    NdlbOutcome.Ok(gson.fromJson(text, type))
                } catch (e: JsonSyntaxException) {
                    Log.d(TAG, "unparseable JSON for $path: ${text.take(160)}")
                    NdlbOutcome.Failed("unparseable response")
                }
            }
        } catch (e: IOException) {
            Log.d(TAG, "network error for $path: ${e.javaClass.simpleName}")
            NdlbOutcome.Failed(e.javaClass.simpleName)
        }
    }
}
