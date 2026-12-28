package com.eddyizm.tempus.ndlb

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * The two settings the bridge feature needs: the bridge's base URL and its shared token.
 *
 * Both live in the app's DEFAULT SharedPreferences, so the ordinary settings screen
 * (global_preferences.xml, keys `ndlb_base_url` and `ndlb_token`) edits them with no extra code.
 *
 * The token is a bearer credential (`X-NDLB-Token`). It is never logged. Wrapping it in
 * EncryptedSharedPreferences is a phase 4 hardening item: extra dependency, its own keystore failure
 * modes on some OEMs, and this is a tailnet sidecar on a personal phone (ADR-12).
 */
object NdlbSettings {
    const val KEY_BASE_URL = "ndlb_base_url"
    const val KEY_TOKEN = "ndlb_token"
    /**
     * The gigs service address of builds before ndlb.76. The gigs service is a bridge module now
     * (`GET <bridge>/modules` → `modules.gigs`, every call `<bridge>/gigs/...`), so this pref is
     * never read as a URL; it is kept only so [dropStaleGigsUrl] can remove it from a device.
     */
    const val KEY_GIGS_URL = "ndlb_gigs_url"
    const val KEY_GIGS_LOC = "ndlb_gigs_loc"
    const val KEY_GIGS_LOC_LABEL = "ndlb_gigs_loc_label"
    const val KEY_MIX_SOURCE = "ndlb_mix_source"
    const val KEY_MIX_BAG = "ndlb_mix_bag"
    const val KEY_MIX_PER_SOURCE = "ndlb_mix_persource"

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    /** Normalised base URL: trimmed, no trailing slash. Null when unset or blank. */
    fun baseUrl(context: Context): String? =
        prefs(context).getString(KEY_BASE_URL, null)?.trim().orEmpty().trimEnd('/').ifBlank { null }

    /**
     * The gigs base IS the bridge base (plan 1A M3): the bridge fronts the gigs service as a module
     * (`GET <bridge>/modules` → `modules.gigs`), so every gigs call goes to `<bridge>/gigs/...`
     * and the app knows no separate gigs address. Null only when the bridge itself is unset.
     * A stale `ndlb_gigs_url` pref from an older build is IGNORED here — see [dropStaleGigsUrl].
     */
    fun gigsUrl(context: Context): String? = baseUrl(context)

    /** Remove the pre-ndlb.76 gigs-URL pref; a no-op when the device never had one. */
    fun dropStaleGigsUrl(context: Context) {
        val p = prefs(context)
        if (p.contains(KEY_GIGS_URL)) p.edit { remove(KEY_GIGS_URL) }
    }

    /**
     * Saved gigs search location id (`GET /gigs/locations` → locations[].id); null/blank = the
     * gigs service's configured home. The id is a service-side row, so switching device keeps it.
     */
    fun gigsLoc(context: Context): String? =
        prefs(context).getString(KEY_GIGS_LOC, null)?.trim()?.ifBlank { null }

    /** The label of the chosen location, for the settings summary (never a network call). */
    fun gigsLocLabel(context: Context): String? =
        prefs(context).getString(KEY_GIGS_LOC_LABEL, null)?.trim()?.ifBlank { null }

    fun setGigsLoc(context: Context, value: String?, label: String? = null) {
        prefs(context).edit {
            putString(KEY_GIGS_LOC, value?.trim().orEmpty())
            putString(KEY_GIGS_LOC_LABEL, label?.trim().orEmpty())
        }
    }

    fun token(context: Context): String? =
        prefs(context).getString(KEY_TOKEN, null)?.trim()?.ifBlank { null }

    fun setBaseUrl(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_BASE_URL, value?.trim().orEmpty()) }
        // Another bridge means another library: the process-wide caches of the landing and the
        // artist page must not survive the switch (audit F3, 2026-12-22), and the next track
        // observation has to arm the warm-up again. The chart table belongs to the bridge that
        // served it too (ndlb.78: the Top Lists picker reads GET /chart-catalog).
        NdlbLandingCache.clear()
        NdlbArtistCache.clear()
        NdlbSection.clearCache()
        NdlbPrefetch.reset()
        NdlbCharts.clear()
    }

    fun setToken(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_TOKEN, value?.trim().orEmpty()) }
    }

    /** A base URL is the minimum for the feature to try anything; GET needs no token. */
    fun isConfigured(context: Context): Boolean = baseUrl(context) != null

    /** The mix source the DJ-set search / the artist page asks (null = bridge default youtube). */
    fun mixSource(context: Context): String? =
        prefs(context).getString(KEY_MIX_SOURCE, null)?.trim()?.ifBlank { null }

    fun setMixSource(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_MIX_SOURCE, value?.trim().orEmpty()) }
    }

    /** CSV of engines ticked for the mixed bag; empty = every engine (the bridge default). */
    fun mixBag(context: Context): String =
        prefs(context).getString(KEY_MIX_BAG, null)?.trim().orEmpty()

    fun setMixBag(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_MIX_BAG, value?.trim().orEmpty()) }
    }

    /** Top-N rows per engine the mixed bag asks; 0 = the bridge default (4). */
    fun mixPerSource(context: Context): Int = prefs(context).getInt(KEY_MIX_PER_SOURCE, 0)

    fun setMixPerSource(context: Context, value: Int) {
        prefs(context).edit { putInt(KEY_MIX_PER_SOURCE, value) }
    }

    /** POST needs the token; the UI should not offer Request until both are present. */
    fun canPost(context: Context): Boolean = baseUrl(context) != null && token(context) != null
}
