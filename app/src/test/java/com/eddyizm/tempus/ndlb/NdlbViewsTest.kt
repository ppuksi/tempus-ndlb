package com.eddyizm.tempus.ndlb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Discover tab's view registry (ndlb.77): one table that adds a page. The table is the only
 * place a page's id, label, gate and render hook live, so the tab strip, the page dispatch and
 * the Back / chrome rules all read the same row.
 */
class NdlbViewsTest {
    @Test
    fun tableIsWellFormedAndInStripOrder() {
        assertEquals(listOf("discover", "toplists", "djsets", "gigs"), NdlbViews.ids())
        assertEquals(NdlbViews.ALL.size, NdlbViews.ids().toSet().size)

        // every row carries a real string resource and the labels do not collide
        val labels = NdlbViews.ALL.map { it.labelRes }
        assertTrue(labels.all { it != 0 })
        assertEquals(labels.size, labels.toSet().size)

        // exactly one landing page, and it is the first row (the strip's first tab)
        assertEquals(1, NdlbViews.ALL.count { it.landing })
        assertTrue(NdlbViews.ALL.first().landing)
        assertEquals(NdlbViews.ALL.first().id, NdlbViews.landingId())
        assertTrue(NdlbViews.isLanding(NdlbViews.landingId()))
        assertFalse(NdlbViews.isLanding("toplists"))
        assertFalse(NdlbViews.isLanding(null))
        assertFalse(NdlbViews.isLanding("no-such-view"))
    }

    @Test
    fun theGigsTabIsTheOnlyGatedViewAndItNeedsTheBridgeModule() {
        // the process-wide module answer is unknown on the JVM (no bridge asked), so the gigs gate
        // is shut exactly like on a cold start before GET /modules lands
        assertFalse(NdlbModules.gigsReady())
        assertFalse(NdlbViews.byId("gigs")!!.ready())
        assertEquals(listOf("discover", "toplists", "djsets"), NdlbViews.visible().map { it.id })

        // the other three views are never gated
        assertTrue(NdlbViews.byId("discover")!!.ready())
        assertTrue(NdlbViews.byId("toplists")!!.ready())
        assertTrue(NdlbViews.byId("djsets")!!.ready())
    }

    @Test
    fun anUnknownIdIsNotAView() {
        assertNull(NdlbViews.byId("nope"))
        assertNull(NdlbViews.byId(null))
        assertNull(NdlbViews.byId(""))
        // the ids the deep link and the saved state use are the registry's own
        assertNotNull(NdlbViews.byId(NdlbDeepLink.PAGE_DJSETS))
        assertNotNull(NdlbViews.byId(NdlbDeepLink.PAGE_GIGS))
        assertEquals(NdlbViews.DJ_SETS, NdlbDeepLink.PAGE_DJSETS)
        assertEquals(NdlbViews.GIGS, NdlbDeepLink.PAGE_GIGS)
    }
}
