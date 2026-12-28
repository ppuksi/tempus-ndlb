package com.eddyizm.tempus.ndlb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ndlb.78: the Top Lists picker draws its table from `GET <bridge>/chart-catalog` instead of the
 * static `TL_*` arrays. The picker rules are pure, so they are pinned here without a Context.
 *
 * The fixture below is the bridge's answer as it came over the LAN on 2026-12-28 (the groups and
 * labels verbatim; the Beatport/Deezer lists trimmed to their first rows to keep the file small,
 * the count assertions say what was trimmed). It is deliberately the AWKWARD shape: a `tracking`
 * group whose only item is the `__movers__` pseudo key (not a chart, `/charts?genre=__movers__`
 * answers 400) and eight charts of `charts[]` that sit in no group at all.
 */
class NdlbChartsTest {
    private val gson = Gson()

    private fun parse(json: String): NdlbOutcome<NdlbChartCatalog> =
        NdlbOutcome.Ok(gson.fromJson(json, NdlbChartCatalog::class.java))

    /** The live shape, trimmed as described above. */
    private val live = parse(
        """
        {
          "charts": [
            {"key": "all", "label": "Global Top", "kind": "chart"},
            {"key": "pop", "label": "Pop", "kind": "chart"},
            {"key": "jazz", "label": "Jazz", "kind": "chart"},
            {"key": "metal", "label": "Metal", "kind": "chart"},
            {"key": "hardstyle", "label": "Hardstyle", "kind": "chart"},
            {"key": "trance", "label": "Trance", "kind": "chart"},
            {"key": "hardstyle-com", "label": "Hardstyle.com Top 100", "kind": "hardstyle-com"},
            {"key": "beatport-top", "label": "Beatport Top 100", "kind": "beatport"},
            {"key": "beatport-hype", "label": "Beatport Hype Top 100", "kind": "beatport"},
            {"key": "traxsource-top", "label": "Traxsource Top 100", "kind": "traxsource"},
            {"key": "spotify-global", "label": "Spotify Global", "kind": "playlist"}
          ],
          "default": "all",
          "groups": [
            {"key": "tracking", "label": "New & Rising", "items": [{"key": "__movers__", "label": "New & Rising"}]},
            {"key": "deezer", "label": "Deezer", "items": [
              {"key": "all", "label": "Global Top"}, {"key": "pop", "label": "Pop"}]},
            {"key": "edm", "label": "EDM Top 100", "items": [
              {"key": "hardstyle", "label": "Hardstyle"}, {"key": "trance", "label": "Trance"}]},
            {"key": "hardstyle", "label": "Hardstyle.com", "items": [
              {"key": "hardstyle-com", "label": "Hardstyle Top 100"}]},
            {"key": "beatport", "label": "Beatport", "items": [
              {"key": "beatport-top", "label": "Beatport Top 100"},
              {"key": "beatport-hype", "label": "Beatport Hype Top 100"}]},
            {"key": "traxsource", "label": "Traxsource", "items": [
              {"key": "traxsource-top", "label": "Traxsource Top 100"}]},
            {"key": "spotify", "label": "Spotify", "items": [
              {"key": "spotify-global", "label": "Spotify Global"}]}
          ],
          "tag_aliases": {"trance": "beatport-trance"},
          "tag_lanes": {"house": {"genre": "beatport-house", "label": "House"}}
        }
        """.trimIndent()
    )

    @Test
    fun theLiveShapeParsesAndTheTrackingGroupIsDropped() {
        val groups = NdlbCharts.groupsOf(live)
        assertEquals(listOf("deezer", "edm", "hardstyle", "beatport", "traxsource", "spotify", "bridge"),
            groups.map { it.key })
        assertEquals(listOf("Deezer", "EDM Top 100", "Hardstyle.com", "Beatport", "Traxsource", "Spotify", "Bridge"),
            groups.map { it.label })
        // the __movers__ group is gone: its only item is not a chart this bridge serves
        assertTrue(groups.none { g -> g.keys.contains("__movers__") })
        assertTrue(groups.none { it.key == "tracking" })
        // deezer keeps the bridge's two items, and NOT the eight ungrouped genres
        assertEquals(listOf("all", "pop"), groups[0].keys.toList())
        assertFalse(groups[0].has("jazz"))
        // the ungrouped charts of charts[] land in the trailing Bridge group, in charts[] order
        assertEquals(listOf("jazz", "metal"), groups[6].keys.toList())
        assertEquals(listOf("Jazz", "Metal"), groups[6].labels.toList())
        // the picker is the catalog now, not the built-in table
        assertFalse(NdlbCharts.builtin(live))
        assertEquals(groups.map { it.key }, NdlbCharts.picker(live).map { it.key })
    }

    @Test
    fun labelsComeFromTheBridge() {
        val groups = NdlbCharts.groupsOf(live)
        // the bridge's wording wins for a chart label (it is not the old TL_LABELS row)
        assertEquals("Beatport Hype Top 100", NdlbCharts.labelOf(groups, "beatport-hype"))
        assertEquals("Hardstyle Top 100", NdlbCharts.labelOf(groups, "hardstyle-com"))
        assertEquals("Jazz", NdlbCharts.labelOf(groups, "jazz"))
        // a key the table does not know reads as itself
        assertEquals("nope", NdlbCharts.labelOf(groups, "nope"))
        assertEquals("", NdlbCharts.labelOf(groups, null))
    }

    @Test
    fun resolveKeepsAKnownChartAndLandsItsGroup() {
        val groups = NdlbCharts.groupsOf(live)
        // a stored chart that the table knows: it keeps itself, and its group follows the chart
        // (a Bridge-group chart with a stale group key still resolves to the Bridge group)
        val jazz = NdlbCharts.resolve(groups, "deezer", "jazz")
        assertEquals("bridge", jazz.group)
        assertEquals("jazz", jazz.chart)
        // a known chart asked for from the wrong group still lands in its own group
        val hype = NdlbCharts.resolve(groups, "spotify", "beatport-hype")
        assertEquals("beatport", hype.group)
        assertEquals("beatport-hype", hype.chart)
        // a known group with an unknown chart: that group's first chart
        val first = NdlbCharts.resolve(groups, "edm", "gone-in-2030")
        assertEquals("edm", first.group)
        assertEquals("hardstyle", first.chart)
        // an unknown group with an unknown chart: the first group's first chart
        val alldefault = NdlbCharts.resolve(groups, "no-such-group", "")
        assertEquals("deezer", alldefault.group)
        assertEquals("all", alldefault.chart)
        // the landing's "See all" for a chart it just drew: base "deezer" is ignored for "trance"
        val trance = NdlbCharts.resolve(groups, "deezer", "trance")
        assertEquals("edm", trance.group)
        assertEquals("trance", trance.chart)
    }

    @Test
    fun theAbsentShapeFallsBackToTheBuiltInTable() {
        // the bridge answered nothing usable: no groups, or no answer at all
        assertEquals(emptyList<NdlbCharts.Group>(), NdlbCharts.groupsOf(parse("{}")))
        assertEquals(emptyList<NdlbCharts.Group>(), NdlbCharts.groupsOf(null))
        assertEquals(emptyList<NdlbCharts.Group>(), NdlbCharts.groupsOf(NdlbOutcome.Failed("HTTP 502", 502)))
        assertTrue(NdlbCharts.builtin(parse("{}")))
        assertEquals(NdlbCharts.FALLBACK.map { it.key }, NdlbCharts.picker(parse("{}")).map { it.key })
        // groups only (a bridge that sends no charts[]): the groups are trusted as they are,
        // the movers key included, and no Bridge group is invented
        val groupsOnly = NdlbCharts.groupsOf(parse(
            """{"groups":[{"key":"tracking","label":"New & Rising","items":[{"key":"__movers__","label":"New & Rising"}]},
                {"key":"deezer","label":"Deezer","items":[{"key":"all","label":"Global Top"}]}]}"""))
        assertEquals(listOf("tracking", "deezer"), groupsOnly.map { it.key })
        assertEquals("__movers__", groupsOnly[0].keys[0])
        // a group whose only item is not a chart goes, and a real chart that sat in no group is
        // then the Bridge group (the chart list is never emptied by the filter)
        val allMovers = parse(
            """{"charts":[{"key":"all"}],"groups":[{"key":"tracking","items":[{"key":"__movers__"}]}]}""")
        assertEquals(listOf("bridge"), NdlbCharts.groupsOf(allMovers).map { it.key })
        assertEquals(listOf("all"), NdlbCharts.groupsOf(allMovers)[0].keys.toList())
        // groups whose items carry no key at all leave nothing to draw -> built-in
        val noKeys = parse("""{"groups":[{"key":"deezer","items":[{},{}]}]}""")
        assertEquals(emptyList<NdlbCharts.Group>(), NdlbCharts.groupsOf(noKeys))
        assertTrue(NdlbCharts.builtin(noKeys))
        // a group with no key, and an item with no key, are dropped, not drawn as empty chips
        val broken = NdlbCharts.groupsOf(parse(
            """{"charts":[{"key":"all"}],"groups":[{"label":"No key","items":[{"key":"all"}]},
                {"key":"deezer","label":"Deezer","items":[{},{"key":"all","label":"Global Top"}]}]}"""))
        assertEquals(listOf("deezer"), broken.map { it.key })
        assertEquals(listOf("all"), broken[0].keys.toList())
        // an item with a key but no label reads as its key
        val bare = NdlbCharts.groupsOf(parse(
            """{"charts":[{"key":"all"}],"groups":[{"key":"deezer","items":[{"key":"all"}]}]}"""))
        assertEquals(listOf("all"), bare[0].labels.toList())
    }

    @Test
    fun oneChartIsOneChip() {
        // the same chart listed in two groups is drawn once, in the first group that names it
        val dup = NdlbCharts.groupsOf(parse(
            """{"charts":[{"key":"all","label":"Global Top"},{"key":"pop","label":"Pop"}],
                "groups":[{"key":"deezer","label":"Deezer","items":[{"key":"all","label":"Global Top"}]},
                {"key":"other","label":"Other","items":[{"key":"all","label":"Global Top"},
                    {"key":"pop","label":"Pop"}]}]}"""))
        assertEquals(listOf("deezer", "other"), dup.map { it.key })
        assertEquals(listOf("all"), dup[0].keys.toList())
        assertEquals(listOf("pop"), dup[1].keys.toList())
        // and a chart listed twice in charts[] becomes one Bridge chip
        val dupExtra = NdlbCharts.groupsOf(parse(
            """{"charts":[{"key":"all","label":"Global Top"},{"key":"jazz","label":"Jazz"},
                {"key":"jazz","label":"Jazz again"}],
                "groups":[{"key":"deezer","label":"Deezer","items":[{"key":"all","label":"Global Top"}]}]}"""))
        assertEquals(listOf("deezer", "bridge"), dupExtra.map { it.key })
        assertEquals(listOf("jazz"), dupExtra[1].keys.toList())
        assertEquals(listOf("Jazz"), dupExtra[1].labels.toList())
    }

    @Test
    fun theBuiltInTableIsStillTheOneTheScreenHad() {
        // six groups, the same order and wording the static TL_* arrays had
        assertEquals(listOf("deezer", "edm", "hardstyle", "beatport", "traxsource", "spotify"),
            NdlbCharts.FALLBACK.map { it.key })
        assertEquals(listOf("Deezer", "EDM Top 100", "Hardstyle.com", "Beatport", "Traxsource", "Spotify"),
            NdlbCharts.FALLBACK.map { it.label })
        // Deezer carries all 16 of its charts here (the bridge's own grouping splits the 8 other
        // genres out into the Bridge group)
        assertEquals(16, NdlbCharts.FALLBACK[0].keys.size)
        assertEquals(8, NdlbCharts.FALLBACK[1].keys.size)
        assertEquals(2, NdlbCharts.FALLBACK[2].keys.size)
        assertEquals(13, NdlbCharts.FALLBACK[3].keys.size)
        assertEquals(2, NdlbCharts.FALLBACK[4].keys.size)
        assertEquals(4, NdlbCharts.FALLBACK[5].keys.size)
        // every group has one label per key, and no chart key is in two groups
        val seen = HashSet<String>()
        for (g in NdlbCharts.FALLBACK) {
            assertEquals("group ${g.key}: keys/labels length", g.keys.size, g.labels.size)
            for (k in g.keys) assertTrue("duplicate fallback key $k", seen.add(k))
        }
        assertEquals(45, seen.size)
        // the landing's "See all" paths still resolve on the built-in table
        val trance = NdlbCharts.resolve(NdlbCharts.FALLBACK, "deezer", "trance")
        assertEquals("edm", trance.group)
        assertEquals("trance", trance.chart)
        val all = NdlbCharts.resolve(NdlbCharts.FALLBACK, "beatport", "all")
        assertEquals("deezer", all.group)
        assertEquals("all", all.chart)
        assertEquals("Global Top", NdlbCharts.labelOf(NdlbCharts.FALLBACK, "all"))
    }

    @Test
    fun aColdOpenLandsOnTheCatalogsDefaultChart() {
        val groups = NdlbCharts.groupsOf(live)
        // the live catalog names its default ("all") and the picker lands on the group that owns it
        assertEquals("all", NdlbCharts.defaultOf(live))
        val cold = NdlbCharts.resolve(groups, null, null, NdlbCharts.defaultOf(live))
        assertEquals("deezer", cold.group)
        assertEquals("all", cold.chart)
        // a bridge that names another default: that chart wins and its group follows it, even
        // though it is not the first group's first chart
        val moved = parse(
            """{"charts":[{"key":"all"},{"key":"beatport-top"}],"default":"beatport-top",
               "groups":[{"key":"deezer","items":[{"key":"all"}]},
                   {"key":"beatport","items":[{"key":"beatport-top"},{"key":"beatport-hype"}]}]}""")
        val picked = NdlbCharts.resolve(NdlbCharts.groupsOf(moved), null, null, NdlbCharts.defaultOf(moved))
        assertEquals("beatport", picked.group)
        assertEquals("beatport-top", picked.chart)
        // a position the page already carries (stored chart) wins over the default
        val kept = NdlbCharts.resolve(groups, null, "spotify-global", "all")
        assertEquals("spotify", kept.group)
        assertEquals("spotify-global", kept.chart)
        // no catalog answer / no field / a blank default: the old rule (first group, first chart)
        assertEquals(null, NdlbCharts.defaultOf(NdlbOutcome.Failed("HTTP 502", 502)))
        assertEquals(null, NdlbCharts.defaultOf(parse("{}")))
        assertEquals(null, NdlbCharts.defaultOf(parse("""{"default":"   "}""")))
        // a default the table does not know is ignored, not drawn as an empty chip
        val unknown = NdlbCharts.resolve(groups, null, null, "gone-in-2030")
        assertEquals("deezer", unknown.group)
        assertEquals("all", unknown.chart)
        // the built-in table carries no default: the cold open is what it always was
        val fallbackCold = NdlbCharts.resolve(NdlbCharts.FALLBACK, null, null, null)
        assertEquals("deezer", fallbackCold.group)
        assertEquals("all", fallbackCold.chart)
    }
}
