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
    const val KEY_GIGS_URL = "ndlb_gigs_url"
    const val KEY_MIX_SOURCE = "ndlb_mix_source"
    const val KEY_MIX_BAG = "ndlb_mix_bag"
    const val KEY_MIX_PER_SOURCE = "ndlb_mix_persource"

    /** The gigs service (CT 130) lives on its own port; the bridge has no /gigs route. */
    const val DEFAULT_GIGS_URL = "http://192.168.1.40:8692"

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    /** Normalised base URL: trimmed, no trailing slash. Null when unset or blank. */
    fun baseUrl(context: Context): String? =
        prefs(context).getString(KEY_BASE_URL, null)?.trim().orEmpty().trimEnd('/').ifBlank { null }

    /** The gigs service base: the pref when set, else the CT 130 default (a LAN sidecar). */
    fun gigsUrl(context: Context): String? =
        prefs(context).getString(KEY_GIGS_URL, null)?.trim().orEmpty().trimEnd('/')
            .ifBlank { DEFAULT_GIGS_URL }

    fun setGigsUrl(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_GIGS_URL, value?.trim().orEmpty()) }
    }

    fun token(context: Context): String? =
        prefs(context).getString(KEY_TOKEN, null)?.trim()?.ifBlank { null }

    fun setBaseUrl(context: Context, value: String?) {
        prefs(context).edit { putString(KEY_BASE_URL, value?.trim().orEmpty()) }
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
