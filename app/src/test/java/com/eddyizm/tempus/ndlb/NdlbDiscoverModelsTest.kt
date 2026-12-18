package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures for the Discover half (docs/DISCOVER-CONTRACT.md). The payloads are the live shapes
 * captured 2026-12-19 (Above & Beyond /discover, Cosmic Gate /top-songs, Cosmic Gate
 * /request-artist, a tracklane job) trimmed to the fields the app reads.
 */
class NdlbDiscoverModelsTest {

    private val gson = Gson()

    private val discover = """
    {"artist": {"id": "4ptAxe9aMeVNxNG8Aft81L", "name": "Above & Beyond",
                "mbid": "370bd5a3-4abf-4356-8576-3a8fc0c11d65"},
     "source": "listenbrainz",
     "similar": [
       {"mbid": "6aa077a2-7234-4520-a02a-053633c82312", "name": "Richard Bedford", "score": 960,
        "comment": "", "owned": false, "artistId": null, "albumCount": 0, "matchedBy": null},
       {"mbid": "4a00ec9d-c635-463a-8cd4-eb61725f0c60", "name": "deadmau5", "score": 767,
        "comment": "", "owned": true, "artistId": "6L8jcyvXTYyeHiHKwoz1FW", "albumCount": 6,
        "matchedBy": "mbid"}
     ],
     "generatedAt": 1797629000, "pending": false, "stale": false}
    """.trimIndent()

    private val topSongs = """
    {"artist": {"name": "Cosmic Gate", "mbid": "5f3b32e5-efb5-4096-9260-587c155e50b7",
                "deezerArtistId": "3712", "matchedBy": "name-exact"},
     "source": "deezer",
     "songs": [
       {"title": "Exploration Of Space (Mixed)", "album": "Live at Tomorrowland Brasil 2024",
        "cover": "https://cdn-images.dzcdn.net/images/cover/x.jpg", "durationMs": 98000,
        "owned": false},
       {"title": "The Truth (7\u201d Mix)", "album": "The Truth",
        "cover": "https://cdn-images.dzcdn.net/images/cover/y.jpg", "durationMs": 210000,
        "owned": true}
     ],
     "count": 2, "cached": false, "generatedAt": 1797629000}
    """.trimIndent()

    private val artistInfo = """
    {"artist": {"mbid": "5f3b32e5-efb5-4096-9260-587c155e50b7", "name": "Cosmic Gate"},
     "discography": [
       {"mbid": "aaaa1111-2222-3333-4444-555555555555", "title": "Earth Mover", "year": "2006",
        "cover": "https://coverartarchive.org/release-group/aaaa/front-250",
        "owned": false, "albumId": null},
       {"mbid": "bbbb1111-2222-3333-4444-555555555555", "title": "Wake Your Mind", "year": "2011",
        "cover": "https://coverartarchive.org/release-group/bbbb/front-250",
        "owned": true, "albumId": "xyz123"}
     ],
     "owned": true, "discographyError": false, "artistId": "61A3scZqo2bZ7V4xtfakON", "albumCount": 15,
     "matchedBy": "mbid", "cached": true, "generatedAt": 1797629000}
    """.trimIndent()

    private val requestArtist = """
    {"artist": "Cosmic Gate", "lidarrArtistId": 795,
     "requested": ["Rhythm & Drums", "Earth Mover"], "skipped": [], "failed": [], "count": 2}
    """.trimIndent()

    private val trackAccepted = """
    {"id": "job-abc123", "artist": "Cosmic Gate", "title": "Exploration Of Space (Mixed)",
     "status": "searching", "path": null, "already": false, "error": null}
    """.trimIndent()

    private val trackHave = """
    {"id": "have-7d59075c6522", "artist": "Daft Punk", "title": "One More Time",
     "status": "done", "path": "/singles/Daft Punk/Daft Punk - One More Time.mp3",
     "already": true, "error": null}
    """.trimIndent()

    @Test
    fun parsesDiscoverAndExposesTheArtistMbid() {
        val d = gson.fromJson(discover, NdlbDiscover::class.java)
        assertEquals("Above & Beyond", d.artist!!.name)
        assertEquals("370bd5a3-4abf-4356-8576-3a8fc0c11d65", d.artist!!.mbid)
        assertEquals(2, d.similar!!.size)
    }

    @Test
    fun similarRowsCarryOwnershipSoOwnedOnesOpenTheLibraryPage() {
        val sim = gson.fromJson(discover, NdlbDiscover::class.java).similar!!
        assertEquals(false, sim[0].owned)
        assertNull(sim[0].artistId)
        assertEquals(true, sim[1].owned)
        assertEquals("6L8jcyvXTYyeHiHKwoz1FW", sim[1].artistId)
    }

    @Test
    fun parsesTopSongsWithOwnedFlag() {
        val t = gson.fromJson(topSongs, NdlbTopSongs::class.java)
        assertEquals(2, t.count)
        assertEquals(2, t.songs!!.size)
        assertFalse(t.songs!![0].owned!!)
        assertTrue(t.songs!![1].owned!!)
        assertEquals("The Truth", gson.fromJson(topSongs, NdlbTopSongs::class.java).songs!![1].album)
    }

    @Test
    fun parsesArtistInfoDiscographyWithOwnership() {
        val a = gson.fromJson(artistInfo, NdlbArtistInfo::class.java)
        assertEquals("Cosmic Gate", a.artist!!.name)
        assertEquals(2, a.discography!!.size)
        assertFalse(a.discography!![0].owned!!)
        assertNull(a.discography!![0].albumId)
        assertTrue(a.discography!![1].owned!!)
        assertEquals("xyz123", a.discography!![1].albumId)
    }

    /** The live Cosmic Gate case: a Navidrome artist with no MusicBrainz tag answers mbid: null. */
    private val discoverNoMbid = """
    {"artist": {"id": "61A3scZqo2bZ7V4xtfakON", "name": "Cosmic Gate", "mbid": null},
     "source": "listenbrainz", "similar": [],
     "error": "no musicbrainz id for this artist", "generatedAt": 1797629000}
    """.trimIndent()

    @Test
    fun discoverWithoutMbidKeepsNullSoTheFetchFallsBackToNameOnly() {
        val d = gson.fromJson(discoverNoMbid, NdlbDiscover::class.java)
        assertEquals("Cosmic Gate", d.artist!!.name)
        assertNull(d.artist!!.mbid)
        assertTrue(d.similar!!.isEmpty())
    }

    @Test
    fun parsesRequestArtistResult() {
        val r = gson.fromJson(requestArtist, NdlbArtistRequestResult::class.java)
        assertEquals("Cosmic Gate", r.artist)
        assertEquals(795, r.lidarrArtistId)
        assertEquals(2, r.count)
        assertEquals(listOf("Rhythm & Drums", "Earth Mover"), r.requested)
    }

    @Test
    fun trackJobKnowsTerminalStates() {
        val accepted = gson.fromJson(trackAccepted, NdlbTrackJob::class.java)
        assertEquals("searching", accepted.status)
        assertFalse("accepted is not terminal", accepted.isTerminal)
        assertEquals("job-abc123", accepted.id)

        val have = gson.fromJson(trackHave, NdlbTrackJob::class.java)
        assertEquals("done", have.status)
        assertEquals(true, have.already)
        assertTrue(have.isTerminal)
        assertEquals("/singles/Daft Punk/Daft Punk - One More Time.mp3", have.path)
    }
}
