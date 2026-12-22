package com.eddyizm.tempus.ndlb

import android.content.Context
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

    /**
     * "Armin van Buuren; Avalan" -> "Armin van Buuren": the primary credit of a Navidrome line.
     *
     * Navidrome joins a track's artists with "; ". Sent whole to a text search (`/remixes`) that
     * string matches NOTHING — live 2026-12-21: "Sucker For Love" + "Armin van Buuren; Avalan"
     * answered 0 items while the same title + "Armin van Buuren" answered the remixes. Keep '&'
     * and 'feat.' intact: those still search fine and are part of the credited act.
     */
    @JvmStatic
    fun primaryCredit(artist: String?): String {
        val a = artist?.trim() ?: return ""
        val cut = a.indexOf(';')
        return if (cut > 0) a.substring(0, cut).trim() else a
    }

    /**
     * The FIRST artist of a credit line, for a plain search query (the track menu's "DJ sets" /
     * "Gigs" rows and the remix search). Navidrome joins several artists with " • " and credits
     * with ";", so "Dash Berlin; Cerf" and "Dash Berlin • Cerf" both give "Dash Berlin". "," and
     * "&" are NOT separators here: "Simon & Garfunkel" is one artist, not a query for "Simon".
     */
    @JvmStatic
    fun firstArtist(artistFull: String?): String {
        var a = artistFull?.trim() ?: return ""
        if (a.isEmpty()) return ""
        for (sep in arrayOf(";", "•", " feat.", " featuring", " with ")) {
            val i = a.indexOf(sep)
            if (i > 0) a = a.substring(0, i)
        }
        return a.trim()
    }

    /**
     * Does a `/remixes` row belong to this track? Kept as ONE pure function so the admission rule
     * is unit-tested (audit M1, 2026-12-21: the search artist and the filter artist are not the
     * same string — the search gets [primaryCredit], the admission check gets the FULL credit line,
     * otherwise any title that merely starts with the base title by the primary artist slipped in).
     *
     * A row passes when its base title equals ours (any remixer), or when its base title is ours
     * plus something (e.g. "For An Angel 2009 …") AND the row's artist credits the searched artist.
     */
    @JvmStatic
    fun remixMatches(artistFull: String?, title: String?, candTitle: String?, candArtist: String?): Boolean {
        val wantedBase = baseTitle(title)
        if (wantedBase.isEmpty()) return false
        val b = baseTitle(candTitle)
        if (b.isEmpty()) return false
        if (b == wantedBase) return true
        if (!b.startsWith(wantedBase)) return false
        // "No Fun2" (glued) is a different word, not "our title plus something": the remainder
        // must start with a space or punctuation ("For An Angel 2009", "No Fun 2") — audit N7
        val next = b.getOrNull(wantedBase.length)
        if (next != null && next.isLetterOrDigit()) return false
        val src = norm(artistFull)
        return src.isNotEmpty() && norm(candArtist).contains(src)
    }
}

/**
 * The local "a fetch landed here" set (`ndlb_fetched` prefs file, keys from [NdlbText.fetchKey]).
 *
 * OR it with the bridge's `owned` flag at render time: a payload the sidecar caches can flip the
 * derived flag back, and the row would offer Fetch again for a track that just landed. Shared by
 * the Discover tab, the artist page and the Remixes dialog — one reader/writer, not three copies.
 */
object NdlbFetched {
    private const val PREFS = "ndlb_fetched"
    private const val KEY = "keys"

    @JvmStatic
    fun isFetched(context: Context, artist: String?, title: String?): Boolean {
        if (title.isNullOrEmpty()) return false
        val set = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, null)
        return set != null && set.contains(NdlbText.fetchKey(artist, title))
    }

    @JvmStatic
    fun mark(context: Context, artist: String?, title: String?) {
        if (title.isNullOrEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = HashSet(prefs.getStringSet(KEY, HashSet()) ?: HashSet())
        set.add(NdlbText.fetchKey(artist, title))
        // copy: SharedPreferences must never be handed a mutated set instance
        prefs.edit().putStringSet(KEY, HashSet(set)).apply()
    }

    /** How many tracks this phone is remembering as fetched (the settings page shows it). */
    @JvmStatic
    fun count(context: Context): Int {
        val set = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, null)
        return set?.size ?: 0
    }

    /**
     * Forget every local marker and return how many were dropped. The bridge's `owned` flag is
     * the truth; the markers only cover what it cannot see yet, and a file deleted by hand would
     * otherwise leave a row reading Play forever.
     */
    @JvmStatic
    fun clear(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY, null)
        val n = set?.size ?: 0
        prefs.edit().remove(KEY).apply()
        return n
    }
}
