package com.eddyizm.tempus.ndlb

import java.text.Normalizer

/**
 * Pure text helpers shared by the artist page, the Discover tab and the Remix dialog.
 *
 * They used to be private copies in each class (three `baseTitle`s, two name matchers), and the
 * copies drifted every time one of them was corrected. One place now.
 */
object NdlbText {
    private val MARKS = Regex("\\p{M}")

    /** Lowercase, accent-folded, trimmed: "Cosmic Gate" == "cosmic gate", "Beyoncé" == "beyonce". */
    @JvmStatic
    fun norm(s: String?): String {
        if (s == null) return ""
        val t = Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD)
        return t.replace(MARKS, "")
    }

    /** "Title (Mix)" -> "title": the part before the first bracket, lowercased. */
    @JvmStatic
    fun baseTitle(raw: String?): String {
        if (raw == null) return ""
        var t = raw.trim().lowercase()
        val p = t.indexOf('(')
        if (p > 0) t = t.substring(0, p).trim()
        val b = t.indexOf('[')
        if (b > 0) t = t.substring(0, b).trim()
        return t
    }

    /**
     * The key a landed Fetch is remembered under in the prefs set, shared by the artist section
     * and the Discover tab (the two used to compute it differently: `"a | t"` vs `"a|t"` when a
     * credit had padding, so a track fetched on one screen showed Fetch on the other).
     */
    @JvmStatic
    fun fetchKey(artist: String?, title: String?): String =
        (artist ?: "").trim().lowercase() + "|" + (title ?: "").trim().lowercase()

    /**
     * The artist hit whose name is EXACTLY this name (case/accent folded), or null.
     *
     * Never "the top hit": MusicBrainz answers near-hits first, and a wrong artist here means a
     * whole wrong discography (Armin's own tag once pointed at the Various Artists entity).
     */
    @JvmStatic
    fun exactArtist(artists: List<NdlbArtistHit>?, name: String?): NdlbArtistHit? {
        val want = norm(name)
        if (want.isEmpty() || artists == null) return null
        for (h in artists) {
            if (norm(h.name) == want && !h.mbid.isNullOrEmpty()) return h
        }
        return null
    }
}
