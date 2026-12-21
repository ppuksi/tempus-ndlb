package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures for the models added in ndlb.48 (Downloads "Latest tracks", the preview glyphs, the
 * Remixes dialog rows, the settings page's Test connection). Payloads copied from the live bridge
 * on 2026-12-21, trimmed to the fields the app reads:
 *   GET /recent?limit=   -> albums[] + tracks[]
 *   GET /top-songs       -> deezerId + preview (preview may be the empty string)
 *   GET /remixes         -> deezerId + preview + songId + owned
 *   GET /status          -> healthy / artists / last_sync
 */
class NdlbRecentRemixModelsTest {

    private val gson = Gson()

    private val recentWithTracks = """
    {
      "albums": [
        {"albumId": "4euSpkY3wqiz1pSJuogMOv", "title": "Balance", "artist": "Armin van Buuren",
         "artistId": "4AkPv8Pytm8WvsM0Umrs8S", "songCount": 28, "duration": 5440, "year": 2019,
         "created": "2026-12-20T20:17:46.37821875Z"}
      ],
      "tracks": [
        {"songId": "2TZQ5Sd305ezUa1si1AeyW", "title": "Sucker For Love",
         "artist": "Armin van Buuren; Avalan", "album": "Balance",
         "albumId": "4euSpkY3wqiz1pSJuogMOv", "durationMs": 176000, "owned": true},
        {"songId": "41Bik7GPR3LhYps0KD6HUG", "title": "Something Real",
         "artist": "Armin van Buuren; Avian Grays; Jordan Shaw", "album": "Balance",
         "albumId": "4euSpkY3wqiz1pSJuogMOv", "durationMs": 179000, "owned": true}
      ],
      "cached": false, "generatedAt": 1797845974
    }
    """.trimIndent()

    /** The shape an older bridge sends: albums only. The tab must still draw (album fallback). */
    private val recentWithoutTracks = """
    {"albums": [{"albumId": "abc", "title": "Balance", "artist": "Armin van Buuren",
                 "songCount": 28, "year": 2019}], "generatedAt": 1797845974}
    """.trimIndent()

    @Test
    fun recentCarriesTheTrackRowsTheTabDraws() {
        val r = gson.fromJson(recentWithTracks, NdlbRecent::class.java)
        assertEquals(1, r.albums!!.size)
        assertEquals(2, r.tracks!!.size)
        val t = r.tracks!![0]
        assertEquals("2TZQ5Sd305ezUa1si1AeyW", t.songId)
        assertEquals("Sucker For Love", t.title)
        assertEquals("Armin van Buuren; Avalan", t.artist)
        assertEquals("Balance", t.album)
        assertEquals(176000, t.durationMs)
        assertEquals(true, t.owned)
    }

    @Test
    fun recentWithoutTracksLeavesTracksNullSoTheAlbumFallbackRuns() {
        val r = gson.fromJson(recentWithoutTracks, NdlbRecent::class.java)
        assertNull(r.tracks)
        assertEquals("Balance", r.albums!![0].title)
    }

    private val topSongRow = """
    {"title": "In And Out Of Love", "artist": "Armin van Buuren", "deezerId": "6180078",
     "album": "In And Out of Love", "cover": "https://cdn-images.dzcdn.net/images/cover/x.jpg",
     "durationMs": 181000, "preview": "", "owned": true, "songId": "7xgaa7XtWbfhNcv5tIXIwl"}
    """.trimIndent()

    private val topSongRowOld = """
    {"title": "Exploration Of Space (Mixed)", "album": "Live at Tomorrowland Brasil 2024",
     "cover": "https://cdn-images.dzcdn.net/images/cover/x.jpg", "durationMs": 98000,
     "owned": false}
    """.trimIndent()

    @Test
    fun topSongCarriesDeezerIdAndPreviewSoTheGreyGlyphCanBeDrawn() {
        val s = gson.fromJson(topSongRow, NdlbTopSong::class.java)
        assertEquals("6180078", s.deezerId)
        assertEquals("", s.preview)   // empty string is a shape the bridge actually sends
        assertEquals(true, s.owned)
    }

    @Test
    fun topSongWithoutDeezerKeysLeavesThemNullAndTheRowStillParses() {
        val s = gson.fromJson(topSongRowOld, NdlbTopSong::class.java)
        assertNull(s.deezerId)
        assertNull(s.preview)
        assertEquals("Exploration Of Space (Mixed)", s.title)
    }

    private val remixes = """
    {"title": "No Fun", "artist": "Armin van Buuren",
     "items": [
       {"title": "No Fun (Extended Mix)", "artist": "Armin van Buuren & The Stickmen Project",
        "album": "", "preview": "https://cdnt-preview.dzcdn.net/api/1/1/b/e/7/0/x.mp3?hdnea=exp=1",
        "durationMs": 217000, "deezerId": "1534099362", "url": "https://www.youtube.com/watch?v=x",
        "source": "mixlane", "owned": true, "songId": "0mqQBelsA6gi3szVWSSFyM"},
       {"title": "No Fun (Goom Gum Remix) [Official Visualizer]",
        "artist": "Armin van Buuren & The Stickmen Project", "album": "",
        "preview": "", "durationMs": 253000, "deezerId": "1534099363",
        "url": "https://www.youtube.com/watch?v=y", "source": "mixlane", "owned": false}
     ],
     "count": 2}
    """.trimIndent()

    @Test
    fun remixRowsCarryPreviewDeezerIdSongIdAndOwned() {
        val rm = gson.fromJson(remixes, NdlbRemixes::class.java)
        assertEquals(2, rm.items!!.size)
        val owned = rm.items!![0]
        assertEquals(true, owned.owned)
        assertEquals("0mqQBelsA6gi3szVWSSFyM", owned.songId)
        assertEquals("1534099362", owned.deezerId)
        assertNotNull(owned.preview)
        val fresh = rm.items!![1]
        assertEquals(false, fresh.owned)
        assertEquals("", fresh.preview)
        assertNull(fresh.songId)
        assertEquals(253000, fresh.durationMs)
    }

    private val status = """
    {"artists": 0, "unresolved": {}, "last_sync": "2026-12-21T09:33:18+0000",
     "last_error": null, "last_push": null, "last_reap": null, "healthy": true}
    """.trimIndent()

    @Test
    fun statusParsesHealthyArtistsAndLastSync() {
        val s = gson.fromJson(status, NdlbStatus::class.java)
        assertEquals(true, s.healthy)
        assertEquals(0, s.artists)
        assertEquals("2026-12-21T09:33:18+0000", s.last_sync)
        assertNull(s.last_error)
    }

    @Test
    fun statusWithUnknownKeysStillParses() {
        val s = gson.fromJson("""{"ok": true, "service": "bridge"}""", NdlbStatus::class.java)
        assertNull(s.healthy)
        assertNull(s.artists)
        assertTrue(s.last_sync == null)
    }
}
