package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture tests for the bridge wire models. The payloads below are copied from
 * docs/API-CONTRACT.md (full envelope section), which was read out of the deployed bridge, and from
 * the live 2026-12-18 proof run. Every shape the app can meet is here, per ADR-11:
 * the monitored envelope, the unmonitored "hint" shape (four keys absent), a Discogs row with
 * id:null, an optional cover, a `held[]` row, and the alreadyOwned response.
 */
class NdlbModelsTest {

    private val gson = Gson()

    private val monitored = """
    {
      "artist": "Above & Beyond",
      "monitored": true,
      "owned": 3,
      "artistMbid": "2d5f9b4f-0f7d-4a1c-9df1-2b6b2a4c9f11",
      "lidarrArtistId": 162,
      "discogsPressingsHidden": 61,
      "missing": [
        {"id": 578, "title": "Tri‐State", "year": "2006", "type": "Album",
         "requestable": true, "mbid": "fc08ee12-91d2-36fd-9b83-8294ab4e246e", "requested": false},
        {"id": null, "title": "Only On Discogs", "year": "", "type": "Album",
         "requestable": false, "source": "discogs", "cover": "https://i.discogs.com/x.jpg"},
        {"id": 579, "title": "Group Therapy", "year": "2011", "type": "Album",
         "requestable": true, "mbid": "7b1b0c7e-2a5a-3c1e-9c33-1f4a4a2f9a10", "requested": true}
      ],
      "held": [
        {"id": 101, "title": "Acoustic II", "year": "2016", "type": "Album",
         "requestable": true, "mbid": "11111111-2222-3333-4444-555555555555",
         "requested": false, "ndId": "abC123xyz0123456789012345"}
      ]
    }
    """.trimIndent()

    private val hintShape = """
    {"artist": "Some Unmonitored Band", "monitored": false, "owned": 0, "missing": [],
     "hint": "not monitored yet — star this artist in Navidrome"}
    """.trimIndent()

    @Test
    fun parsesTheMonitoredEnvelope() {
        val m = gson.fromJson(monitored, NdlbMissing::class.java)
        assertEquals("Above & Beyond", m.artist)
        assertEquals(true, m.monitored)
        assertEquals(3, m.owned)
        assertEquals(162, m.lidarrArtistId)
        assertEquals(61, m.discogsPressingsHidden)
        assertEquals(3, m.rows.size)
        assertEquals(1, m.held!!.size)
        assertNull(m.hint)
    }

    @Test
    fun discogsRowHasNullIdEmptyYearAndNoMbid() {
        val row = gson.fromJson(monitored, NdlbMissing::class.java).rows[1]
        assertNull(row.id)
        assertEquals("", row.year)
        assertEquals(false, row.requestable)
        assertNull(row.mbid)
        assertEquals("https://i.discogs.com/x.jpg", row.cover)
        assertFalse("a Discogs row must never be requestable", row.isRequestable)
    }

    @Test
    fun requestableRowCarriesItsMbid() {
        val row = gson.fromJson(monitored, NdlbMissing::class.java).rows[0]
        assertEquals(578, row.id)
        assertTrue(row.isRequestable)
        assertEquals("fc08ee12-91d2-36fd-9b83-8294ab4e246e", row.mbid)
    }

    @Test
    fun alreadyRequestedRowIsNotRequestableAgain() {
        val row = gson.fromJson(monitored, NdlbMissing::class.java).rows[2]
        assertEquals(true, row.requested)
        assertFalse(row.isRequestable)
    }

    @Test
    fun parsesTheUnmonitoredHintShapeWithFourKeysAbsent() {
        val m = gson.fromJson(hintShape, NdlbMissing::class.java)
        assertEquals("Some Unmonitored Band", m.artist)
        assertEquals(false, m.monitored)
        assertEquals(0, m.owned)
        assertTrue(m.rows.isEmpty())
        assertNull("held is absent in this shape", m.held)
        assertNull(m.artistMbid)
        assertNull(m.lidarrArtistId)
        assertNull(m.discogsPressingsHidden)
        assertNotNull(m.hint)
        assertFalse("a hint is a message, not an empty load", m.isEmpty)
    }

    @Test
    fun emptyResponseWithNoHintIsEmpty() {
        val m = gson.fromJson("""{"artist":"X","monitored":true,"owned":0,"missing":[]}""",
            NdlbMissing::class.java)
        assertTrue(m.isEmpty)
    }

    @Test
    fun parsesRequestResult() {
        val r = gson.fromJson("""{"requested":"Tri‐State","albumId":578}""", NdlbRequestResult::class.java)
        assertEquals("Tri‐State", r.requested)
        assertEquals(578, r.albumId)
        assertNull(r.alreadyOwned)

        val owned = gson.fromJson("""{"requested":"Tri‐State","albumId":578,"alreadyOwned":true}""",
            NdlbRequestResult::class.java)
        assertEquals(true, owned.alreadyOwned)
    }

    @Test
    fun parsesDiscographyResult() {
        val d = gson.fromJson("""{"artist":"A","requested":["One","Two"],"skipped":["Three"],
            "failed":[{"title":"Four","error":"could not keep it monitored"}],"count":2}""",
            NdlbDiscographyResult::class.java)
        assertEquals(2, d.count)
        assertEquals(listOf("One", "Two"), d.requested)
        assertEquals("could not keep it monitored", d.failed!![0].error)
    }

    @Test
    fun missingUrlIsBuiltAndEncoded() {
        assertEquals("http://192.168.1.24:8687/missing?id=4ptAxe9aMeVNxNG8Aft81L",
            NdlbApi.missingUrl("http://192.168.1.24:8687/", "4ptAxe9aMeVNxNG8Aft81L", false))
        assertEquals("https://pve.tail0fedfd.ts.net:8447/missing?id=4ptAxe9aMeVNxNG8Aft81L&refresh=1",
            NdlbApi.missingUrl("https://pve.tail0fedfd.ts.net:8447", "4ptAxe9aMeVNxNG8Aft81L", true))
    }

    @Test
    fun mixesUrlOmitsTheDefaultSourceAndAddsTheRest() {
        // default source youtube -> no source param (the bridge default, same call as before v44)
        assertEquals("http://b:8687/mixes?q=Cosmic+Gate&limit=8",
            NdlbApi.mixesUrl("http://b:8687/", "Cosmic Gate", 8))
        assertEquals("http://b:8687/mixes?q=house&limit=25&source=nts",
            NdlbApi.mixesUrl("http://b:8687", "house", 25, "nts"))
        assertEquals("http://b:8687/mixes?q=house&limit=25&source=mixed&sources=hearthis%2Cnts&perSource=2",
            NdlbApi.mixesUrl("http://b:8687", "house", 25, "mixed", "hearthis,nts", 2))
    }

    @Test
    fun routedQueriesAreDetected() {
        // nts.live / ra.co links and RA.<n> / EX.<n> numbers: the bridge routes these only inside
        // source=mixed, so the phone has to send them through the mixed path.
        assertTrue(NdlbApi.isRoutedQuery("https://www.nts.live/shows/guests/episodes/green-house-24th-march-2026"))
        assertTrue(NdlbApi.isRoutedQuery("nts.live/shows/guests"))
        assertTrue(NdlbApi.isRoutedQuery("https://ra.co/podcast/900"))
        assertTrue(NdlbApi.isRoutedQuery("RA.611"))
        assertTrue(NdlbApi.isRoutedQuery("EX.45"))
        assertTrue(NdlbApi.isRoutedQuery("ra 611"))
        assertFalse(NdlbApi.isRoutedQuery("house"))
        assertFalse(NdlbApi.isRoutedQuery("mynnts.livex dj set"))
        assertFalse(NdlbApi.isRoutedQuery("deep house mix"))
        assertFalse(NdlbApi.isRoutedQuery(""))
        assertFalse(NdlbApi.isRoutedQuery(null))
    }

    @Test
    fun mixFetchBodySendsIdAloneForYoutubeAndUrlTitleForTheNewEngines() {
        assertEquals(mapOf("id" to "qDs3iMAQU7Y"), NdlbApi.mixFetchBody("qDs3iMAQU7Y"))
        assertEquals(
            mapOf("id" to "443381", "artist" to "jackthehouse89",
                  "url" to "https://api.house-mixes.com/api/stream/443381", "title" to "House"),
            NdlbApi.mixFetchBody("443381", "jackthehouse89",
                "https://api.house-mixes.com/api/stream/443381", "House"))
        // artist alone (a SoundCloud row without a title) keeps the old bridge shape
        assertEquals(mapOf("id" to "x1", "artist" to "ASOT"),
            NdlbApi.mixFetchBody("x1", "ASOT"))
    }
}
