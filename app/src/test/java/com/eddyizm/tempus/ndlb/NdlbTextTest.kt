package com.eddyizm.tempus.ndlb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared text helpers and the failure shape (ndlb.26 review round).
 *
 * These are the rules that kept regressing when each screen carried its own copy: an artist name
 * resolved to a near-hit, a bracketed remix collapsed onto its base title, and a transport error
 * displayed verbatim as the result text.
 */
class NdlbTextTest {

    @Test
    fun baseTitleDropsBracketsButKeepsTheVariantWords() {
        assertEquals("everlasting", NdlbText.baseTitle("Everlasting (Rising Star Remix)"))
        assertEquals("for an angel", NdlbText.baseTitle("For An Angel [Original Mix]"))
        assertEquals("exploration of space", NdlbText.baseTitle("  Exploration Of Space (Mixed) "))
        assertEquals("", NdlbText.baseTitle(null))
    }

    @Test
    fun normFoldsCaseAndAccents() {
        assertEquals("cosmic gate", NdlbText.norm("  Cosmic GATE "))
        assertEquals("beyonce", NdlbText.norm("Beyoncé"))
        assertEquals("", NdlbText.norm(null))
    }

    @Test
    fun exactArtistTakesTheExactNameAndNeverANearHit() {
        val hits = listOf(
            NdlbArtistHit(name = "Armin", mbid = "aaaa"),
            NdlbArtistHit(name = "Armin van Buuren", mbid = "477b8c0c"),
            NdlbArtistHit(name = "Armin van Buuren", mbid = null),
        )
        assertEquals("477b8c0c", NdlbText.exactArtist(hits, "armin VAN buuren")?.mbid)
        // a near-hit is a different artist: no mbid beats a wrong discography
        assertNull(NdlbText.exactArtist(hits, "Armin van Buren"))
        // only hits that actually carry an id qualify
        assertNull(NdlbText.exactArtist(listOf(NdlbArtistHit(name = "X", mbid = null)), "X"))
        assertNull(NdlbText.exactArtist(null, "X"))
        assertNull(NdlbText.exactArtist(hits, "  "))
    }

    @Test
    fun baseTitleLeavesALeadingBracketAlone() {
        // Documented rule (cassandra, 2026-12-20): only a bracket AFTER the first character is a
        // remix qualifier. A title that starts with one keeps its text, so the base is never "" —
        // and an empty base would match every remix title.
        assertEquals("(intro) foo", NdlbText.baseTitle("(Intro) Foo"))
        assertEquals("fire wire", NdlbText.baseTitle("Fire Wire (Club Mix)"))
        assertEquals("fire wire", NdlbText.baseTitle("Fire Wire [Extended]"))
    }

    @Test
    fun fetchKeyIgnoresPaddingAndCaseOnBothScreens() {
        assertEquals(NdlbText.fetchKey("Cosmic Gate", "Fire Wire"), NdlbText.fetchKey(" cosmic gate ", "FIRE WIRE"))
        assertEquals("cosmic gate|fire wire", NdlbText.fetchKey("Cosmic Gate", "Fire Wire"))
        assertEquals("|", NdlbText.fetchKey(null, null))
    }

    @Test
    fun describeKeepsLocalConfigFailuresLocal() {
        // A missing setting never left the app: it is not "bridge not answering" (cassandra D6).
        assertEquals("bridge not configured", NdlbUi.describe(NdlbOutcome.local("bridge not configured")))
        assertEquals("bridge token not set", NdlbUi.describe(NdlbOutcome.local("bridge token not set")))
        assertEquals("bridge not configured", NdlbUi.describe(NdlbOutcome.Failed("", NdlbOutcome.LOCAL)))
        assertEquals("bridge not answering", NdlbUi.describe(NdlbOutcome.Failed("SocketTimeoutException")))
    }

    @Test
    fun describeNeverShowsATransportClassOrABare5xx() {
        assertEquals("", NdlbUi.describe(NdlbOutcome.Ok("x")))
        assertEquals("bridge not answering", NdlbUi.describe(NdlbOutcome.Failed("SocketTimeoutException", 0)))
        assertEquals("bridge error 502", NdlbUi.describe(NdlbOutcome.Failed("HTTP 502", 502)))
        assertEquals("MusicBrainz HTTPError", NdlbUi.describe(NdlbOutcome.Failed("MusicBrainz HTTPError", 502)))
        assertEquals("HTTP 400", NdlbUi.describe(NdlbOutcome.Failed("HTTP 400", 400)))
    }

    @Test
    fun isNotFoundNeedsTheHttpCodeNotAWordInTheMessage() {
        assertTrue(NdlbOutcome.isNotFound(NdlbOutcome.Failed("no such job", 404)))
        assertTrue(NdlbOutcome.isNotFound(NdlbOutcome.Failed("HTTP 404", 404)))
        // a message that merely mentions 404 is not a 404
        assertFalse(NdlbOutcome.isNotFound(NdlbOutcome.Failed("HTTP 500", 500)))
        assertFalse(NdlbOutcome.isNotFound(NdlbOutcome.Failed("404-like timeout", 0)))
        assertFalse(NdlbOutcome.isNotFound(NdlbOutcome.Ok("x")))
    }

    @Test
    fun primaryCreditDropsTheSemicolonJoinedFeaturedArtists() {
        // Navidrome credit lines: the whole string answers 0 remixes, the primary credit answers rows
        assertEquals("Armin van Buuren", NdlbText.primaryCredit("Armin van Buuren; Avalan"))
        assertEquals("Armin van Buuren",
            NdlbText.primaryCredit("Armin van Buuren; Avian Grays; Jordan Shaw"))
        // '&' and 'feat.' are part of the credited act and still search fine
        assertEquals("Armin van Buuren & The Stickmen Project",
            NdlbText.primaryCredit("Armin van Buuren & The Stickmen Project"))
        assertEquals("Tame Impala", NdlbText.primaryCredit("Tame Impala"))
        assertEquals("", NdlbText.primaryCredit(null))
        assertEquals("", NdlbText.primaryCredit("   "))
    }

    @Test
    fun remixAdmissionTakesTheSameBaseTitleWhateverTheRemixer() {
        assertTrue(NdlbText.remixMatches("Armin van Buuren; Avalan", "Sucker For Love",
            "Sucker For Love (No Class Remix)", "Armin van Buuren"))
        assertTrue(NdlbText.remixMatches("Armin van Buuren", "No Fun",
            "No Fun (Öwnboss Extended Remix)", "Armin van Buuren & The Stickmen Project"))
    }

    @Test
    fun remixAdmissionRejectsOtherSongsThatMerelyShareTheWords() {
        assertFalse(NdlbText.remixMatches("Above & Beyond", "Sun & Moon",
            "Dream for an Angel with Buddha Love", "Atlas Archer"))
        assertFalse(NdlbText.remixMatches("Armin van Buuren; Avalan", "Sucker For Love",
            "Some Other Song", "Armin van Buuren"))
        assertFalse(NdlbText.remixMatches("Armin van Buuren", "No Fun",
            "No Fun 2", "Someone Else"))
    }

    /**
     * The audit M1 case: the SEARCH runs on the primary credit, the admission rule on the FULL
     * credit line. A "base plus something" title by the primary artist alone must NOT pass when the
     * track's full credit names a featured artist.
     */
    @Test
    fun remixAdmissionForBasePlusSomethingNeedsTheFullCredit() {
        assertTrue(NdlbText.remixMatches("Paul van Dyk", "For An Angel",
            "For An Angel 2009 (PvD Remix Edit)", "Paul van Dyk"))
        assertFalse(NdlbText.remixMatches("Armin van Buuren; Avalan", "Sucker For Love",
            "Sucker For Love 2000", "Armin van Buuren"))
    }

    @Test
    fun remixAdmissionNeedsATitleOnBothSides() {
        assertFalse(NdlbText.remixMatches("Armin van Buuren", "", "No Fun (Remix)", "Armin van Buuren"))
        assertFalse(NdlbText.remixMatches("Armin van Buuren", "No Fun", null, "Armin van Buuren"))
        // base+something with no artist at all cannot pass (the artist-free rule needs an exact base)
        assertFalse(NdlbText.remixMatches(null, "No Fun", "No Fun 2", null))
    }

    /**
     * Audit N7: a single-credit artist still admits "base + something" titles (that is the point —
     * "For An Angel 2009" is a real variant), but the remainder must be a SEPARATE word. A glued
     * title ("No Fun2") is a different song and is rejected.
     */
    @Test
    fun remixAdmissionWantsAWordBoundaryAfterTheBaseTitle() {
        assertFalse(NdlbText.remixMatches("Armin van Buuren", "No Fun", "No Fun2 (Live)", "Armin van Buuren"))
        assertTrue(NdlbText.remixMatches("Armin van Buuren", "No Fun", "No Fun 2", "Armin van Buuren"))
    }

    /**
     * The track menu's "DJ sets" / "Gigs" rows search for the FIRST artist only: the credit line
     * can be a whole list, joined by ";" or Navidrome's " • " separator.
     */
    @Test
    fun firstArtistKeepsOnlyTheFirstCredit() {
        assertEquals("Dash Berlin", NdlbText.firstArtist("Dash Berlin; Cerf; Mitiska; Jaren"))
        assertEquals("Dash Berlin", NdlbText.firstArtist("Dash Berlin • Cerf • Mitiska • Jaren"))
        assertEquals("Dash Berlin", NdlbText.firstArtist("Dash Berlin feat. Jaren"))
        assertEquals("Dash Berlin", NdlbText.firstArtist("Dash Berlin with Cerf, Mitiska & Jaren"))
        assertEquals("Armin van Buuren", NdlbText.firstArtist("Armin van Buuren • Avalan"))
        // "," and "&" are part of a name, never a separator (Simon & Garfunkel is one artist)
        assertEquals("Simon & Garfunkel", NdlbText.firstArtist("Simon & Garfunkel"))
        assertEquals("Tame Impala", NdlbText.firstArtist("Tame Impala"))
        assertEquals("", NdlbText.firstArtist("   "))
        assertEquals("", NdlbText.firstArtist(null))
    }
}
