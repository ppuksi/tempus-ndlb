package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures for the Discover tab endpoints, taken from live probes of the 3659-line bridge
 * (2026-12-19 ~03:20 EET): /search?q=Cosmic Gate, /charts?genre=all, /remixes (empty answer),
 * /mixes?q=Cosmic Gate.
 */
class NdlbDiscoverTabModelsTest {

    private val gson = Gson()

    private val search = """
    {"query": "Cosmic Gate",
     "artists": [
       {"name": "Cosmic Gate", "mbid": "5f3b32e5-efb5-4096-9260-587c155e50b7",
        "disambiguation": "", "type": "Group", "country": "DE", "area": "Germany", "score": 100},
       {"name": "The Cosmic Gate", "mbid": "bf2eff54-0fef-47d7-85f8-581a7e8c8402",
        "disambiguation": "mp3.com artist", "type": "", "country": "", "area": "", "score": 67}
     ],
     "cached": false}
    """.trimIndent()

    private val chart = """
    {"genre": "all", "label": "Global Top", "source": "deezer-chart", "playlist": null,
     "items": [
       {"title": "Dracula (with JENNIE)", "artist": "Tame Impala", "album": "Dracula (with JENNIE)",
        "cover": "https://cdn-images.dzcdn.net/images/cover/b868.jpg",
        "preview": "https://cdnt-preview.dzcdn.net/api/1/1/6/2/5/0/6254.mp3?hdnea=exp=1797636006",
        "durationMs": 209000, "deezerId": "3818963601", "rank": 1}
     ]}
    """.trimIndent()

    private val remixesEmpty = """
    {"title": "Exploration of Space", "artist": "Cosmic Gate", "items": [], "count": 0}
    """.trimIndent()

    private val mixes = """
    {"query": "Cosmic Gate",
     "items": [
       {"title": "Cosmic Gate live from Berlin | Full Set at Ritter Butzke", "id": "qDs3iMAQU7Y",
        "url": "https://www.youtube.com/watch?v=qDs3iMAQU7Y", "durationSec": 7667,
        "channel": "Ritter Butzke and Cosmic Gate",
        "thumbnail": "https://i.ytimg.com/vi/qDs3iMAQU7Y/hq720.jpg", "views": 82258}
     ]}
    """.trimIndent()

    @Test
    fun parsesArtistSearchHits() {
        val r = gson.fromJson(search, NdlbSearchResult::class.java)
        assertEquals("Cosmic Gate", r.query)
        assertEquals(2, r.artists!!.size)
        assertEquals("5f3b32e5-efb5-4096-9260-587c155e50b7", r.artists!![0].mbid)
        assertEquals(100, r.artists!![0].score)
        assertEquals("mp3.com artist", r.artists!![1].disambiguation)
    }

    @Test
    fun parsesChartItemsWithPreviewAndDuration() {
        val c = gson.fromJson(chart, NdlbChart::class.java)
        assertEquals("Global Top", c.label)
        assertEquals("deezer-chart", c.source)
        assertEquals(1, c.items!!.size)
        assertEquals("Tame Impala", c.items!![0].artist)
        assertEquals(209000, c.items!![0].durationMs)
        assertTrue(c.items!![0].preview!!.startsWith("https://cdnt-preview.dzcdn.net/"))
    }

    @Test
    fun parsesAnEmptyRemixAnswerWithoutBlowingUp() {
        val r = gson.fromJson(remixesEmpty, NdlbRemixes::class.java)
        assertEquals(0, r.count)
        assertTrue(r.items!!.isEmpty())
    }

    @Test
    fun parsesMixesWithDurationAndChannel() {
        val m = gson.fromJson(mixes, NdlbMixes::class.java)
        assertEquals(1, m.items!!.size)
        assertEquals("qDs3iMAQU7Y", m.items!![0].id)
        assertEquals(7667, m.items!![0].durationSec)
        assertEquals(82258L, m.items!![0].views)
        assertEquals("Ritter Butzke and Cosmic Gate", m.items!![0].channel)
    }

    /** Live shape 2026-12-20: /mixes?source=mixed&sources=hearthis,nts,house-mixes (contract
     *  UPDATE ~16:45) — the additive fields the app now reads. */
    private val mixedBag = """
    {"items": [
       {"id": "nts9a0e9238fe868e5f5", "title": "Green-House", "channel": "NTS Radio",
        "url": "https://www.nts.live/shows/guests/episodes/green-house-24th-march-2026",
        "audioUrl": "https://soundcloud.com/user-202286394-991268468/green-house-240326",
        "uploadDate": "2026-03-24", "tags": ["Minimal", "Ambient"], "source": "nts",
        "sources": ["nts"], "thumbnail": "https://media2.ntslive.co.uk/resize/800x800/x.jpeg"},
       {"id": "1981106", "title": "DREAMAUDIO", "channel": "plurtec", "durationSec": 5713,
        "url": "https://www.house-mixes.com/plurtec/dreamaudio",
        "downloadUrl": "https://api.house-mixes.com/api/stream/1981106",
        "uploadDate": "2026-12-19", "views": 3, "tags": ["deep-house"],
        "source": "house-mixes", "sources": ["house-mixes"],
        "thumbnail": "https://ik.imagekit.io/housemixes/x.jpg"},
       {"id": "14807705", "title": "E212 Music Always x uNosii", "channel": "Music Always",
        "durationSec": 3849, "url": "https://hearthis.at/63musicalways/e212-music-always-x-unosii/",
        "uploadDate": "2026-12-14", "tags": ["house"], "source": "hearthis", "sources": ["hearthis"]}
     ],
     "query": "house", "source": "mixed", "count": 3, "total": 6,
     "engines": {"hearthis": "ok", "nts": "ok", "house-mixes": "ok"},
     "asked": ["hearthis", "nts", "house-mixes"], "perSource": 2}
    """.trimIndent()

    @Test
    fun parsesTheMixedBagFieldsTheNewEnginesCarry() {
        val m = gson.fromJson(mixedBag, NdlbMixes::class.java)
        assertEquals("mixed", m.source)
        assertEquals(6, m.total)
        assertEquals("ok", m.engines!!["nts"])
        assertEquals(listOf("hearthis", "nts", "house-mixes"), m.asked)
        assertEquals(2, m.perSource)
        val nts = m.items!![0]
        assertEquals("nts", nts.source)
        assertEquals("https://soundcloud.com/user-202286394-991268468/green-house-240326", nts.audioUrl)
        assertEquals("2026-03-24", nts.uploadDate)
        assertEquals(listOf("nts"), nts.sources)
        val hm = m.items!![1]
        assertEquals("https://api.house-mixes.com/api/stream/1981106", hm.downloadUrl)
        assertEquals("https://www.house-mixes.com/plurtec/dreamaudio", hm.url)
        assertEquals(5713, hm.durationSec)
        // the 600 s filter / relevance guard leave hearthis rows bare of views and audioUrl
        val hs = m.items!![2]
        assertEquals(null, hs.audioUrl)
        assertEquals(null, hs.views)
        assertEquals("house", hs.tags!![0])
    }

    @Test
    fun parsesMixEnginesList() {
        val e = gson.fromJson(
            """{"engines": ["youtube", "mixcloud", "soundcloud", "podcast", "itunes",
                           "hearthis", "nts", "house-mixes"], "perSource": 4,
                "feeds": [{"id": "ra-podcast", "label": "RA Podcast"}]}""",
            NdlbMixEngines::class.java)
        assertEquals(8, e.engines!!.size)
        assertEquals("house-mixes", e.engines!![7])
        assertEquals(4, e.perSource)
    }

    @Test
    fun missingFieldsStayNullInsteadOfThrowing() {
        val r = gson.fromJson("""{"query":"x"}""", NdlbSearchResult::class.java)
        assertNull(r.artists)
        val c = gson.fromJson("""{"genre":"trance"}""", NdlbChart::class.java)
        assertNull(c.items)
    }

    /** Live probe 2026-12-19 03:55: GET /release-group?mbid=148dedb3-... (Cosmic Gate — Perspectives). */
    private val releaseGroup = """
    {"album": {"mbid": "148dedb3-ed31-4524-bf0e-304a27e7063a", "title": "Perspectives",
               "year": "2026", "date": "2026-02-13", "type": "Album", "secondaryTypes": [],
               "tags": [], "label": "Black Hole Recordings",
               "cover": "https://coverartarchive.org/release-group/148dedb3/front-500",
               "trackCount": 14, "lengthMs": 4900000, "owned": false,
               "tracks": [
                 {"position": "1", "title": "I'm on Fire (extended mix)", "lengthMs": 355000, "owned": false},
                 {"position": "2", "title": "Perspectives", "lengthMs": 300000, "owned": true}
               ]},
     "artist": {"name": "Cosmic Gate", "mbid": "5f3b32e5-efb5-4096-9260-587c155e50b7"},
     "owned": false, "partial": false, "cached": false}
    """.trimIndent()

    @Test
    fun parsesReleaseGroupWithTracklist() {
        val rg = gson.fromJson(releaseGroup, NdlbReleaseGroup::class.java)
        assertEquals("Perspectives", rg.album!!.title)
        assertEquals("Black Hole Recordings", rg.album!!.label)
        assertEquals(14, rg.album!!.trackCount)
        assertEquals(2, rg.album!!.tracks!!.size)
        assertEquals("1", rg.album!!.tracks!![0].position)
        assertEquals(355000, rg.album!!.tracks!![0].lengthMs)
        assertEquals(true, rg.album!!.tracks!![1].owned)
        assertEquals("Cosmic Gate", rg.artist!!.name)
        assertEquals(false, rg.owned)
    }
}
