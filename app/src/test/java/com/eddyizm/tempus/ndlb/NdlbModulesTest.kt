package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan 1A M3: the gigs service is reached through the bridge (`<bridge>/gigs/...`) and every gigs
 * surface is gated on `GET <bridge>/modules` → `modules.gigs.configured && available`
 * (module contract v1 §5). The URL shape and the gate rule are pure, so they are pinned here
 * without a Context; the live bridge answered exactly the §5 envelope quoted below.
 */
class NdlbModulesTest {
    private val gson = Gson()

    /** The §5 envelope as the bridge answers it (2026-12-27). */
    private val liveEnvelope = """{"api_version":1,"modules":{"gigs":{"configured":true,"available":true,
        "contract":1,"prefix":"/gigs/","capabilities":["events:read","locations:write"],
        "last_probe_ms":1,"probe_age_s":0}}}"""

    private fun parse(json: String): NdlbOutcome<NdlbModuleMap> =
        NdlbOutcome.Ok(gson.fromJson(json, NdlbModuleMap::class.java))

    @Test
    fun gigsEventsUrlIsBuiltOnTheBridgeBase() {
        // the landing rail's call: base + /gigs/events, the optional facets only when set
        assertEquals(
            "http://bridge.test:8687/gigs/events?sort=date&limit=6&offset=0&from=2026-12-27&to=2027-04-27",
            NdlbApi.gigsEventsUrl("http://bridge.test:8687/", "2026-12-27", "2027-04-27", "date",
                null, null, null, false, 6, 0, null),
        )
        // the Gigs page's facets, in the order the page has always sent them (q before country)
        assertEquals(
            "https://bridge.test:8447/gigs/events?sort=distance&limit=150&offset=150&q=Helsinki&country=FI&radiusKm=25&loc=2&match=1",
            NdlbApi.gigsEventsUrl("https://bridge.test:8447", null, null, "distance",
                "Helsinki", "FI", 25, true, 150, 150, "2"),
        )
    }

    @Test
    fun moduleEnvelopeParsesAndTheGateNeedsConfiguredAndAvailable() {
        val live = parse(liveEnvelope)
        assertEquals(1, (live as NdlbOutcome.Ok).value.api_version)
        assertTrue(NdlbModules.ready(live))
        assertTrue(NdlbModules.ready(live, "gigs"))
        // an id the bridge does not serve is simply absent (§5: tolerate a missing module id)
        assertFalse(NdlbModules.ready(live, "tracklane"))

        // configured but not available: the module exists, its health probe did not answer
        assertFalse(NdlbModules.ready(parse(
            """{"api_version":1,"modules":{"gigs":{"configured":true,"available":false,"detail":"refused"}}}""")))
        // available but not configured cannot happen on the bridge, and the gate still says no
        assertFalse(NdlbModules.ready(parse(
            """{"api_version":1,"modules":{"gigs":{"configured":false,"available":true}}}""")))
        // the unconfigured row (§5: configured false, available false, no probe)
        assertFalse(NdlbModules.ready(parse(
            """{"api_version":1,"modules":{"gigs":{"configured":false,"available":false}}}""")))
        // an envelope with no modules at all, and no answer yet
        assertFalse(NdlbModules.ready(parse("""{"api_version":1,"modules":{}}""")))
        assertFalse(NdlbModules.ready(null))
        // a failed read is never "ready"
        assertFalse(NdlbModules.ready(NdlbOutcome.Failed("HTTP 502", 502)))
        assertFalse(NdlbModules.ready(NdlbOutcome.local("bridge not configured")))
    }

    @Test
    fun gateTextsSayWhyTheGateIsShutOrOpen() {
        assertEquals("gigs module not known yet (the bridge was not asked)", NdlbModules.notReadyText(null))
        assertEquals("module state unavailable: bridge not answering",
            NdlbModules.notReadyText(NdlbOutcome.Failed("SocketTimeoutException")))
        assertEquals("the bridge serves no gigs module",
            NdlbModules.notReadyText(parse("""{"api_version":1,"modules":{}}""")))
        assertEquals("gigs module not configured on the bridge",
            NdlbModules.notReadyText(parse("""{"modules":{"gigs":{"configured":false,"available":false}}}""")))
        assertEquals("gigs module not available on the bridge (refused)",
            NdlbModules.notReadyText(parse("""{"modules":{"gigs":{"configured":true,"available":false,"detail":"refused"}}}""")))

        assertEquals("not asked yet", NdlbModules.stateText(null))
        assertEquals("not configured on the bridge",
            NdlbModules.stateText(parse("""{"modules":{"gigs":{"configured":false,"available":false}}}""")))
        assertEquals("configured, not available (timeout)",
            NdlbModules.stateText(parse("""{"modules":{"gigs":{"configured":true,"available":false,"detail":"timeout"}}}""")))
        assertEquals("configured and available on the bridge", NdlbModules.stateText(parse(liveEnvelope)))
    }
}
