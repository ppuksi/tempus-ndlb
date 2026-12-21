package com.eddyizm.tempus.ndlb

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import androidx.appcompat.app.AlertDialog
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.eddyizm.tempus.BuildConfig
import com.eddyizm.tempus.R
import java.util.concurrent.Executors

/**
 * The fork's settings page: everything the bridge client needs, in one place.
 *
 * Keys are the exact strings NdlbSettings reads from the DEFAULT SharedPreferences
 * (`ndlb_base_url`, `ndlb_token`, `ndlb_gigs_url`, `ndlb_mix_source`) so the screens that read them
 * need no extra code for the editing side. The two exceptions are deliberate:
 *  - `ndlb_mix_persource` is stored as an INT (NdlbSettings.mixPerSource), so it is a plain
 *    Preference + a single-choice dialog, not a ListPreference (which would write a String to the
 *    same key and make getInt() throw);
 *  - the mixed-bag engines are a CSV string ticked on the DJ Sets page; this page shows the current
 *    pick instead of duplicating that editor.
 */
class NdlbSettingsFragment : PreferenceFragmentCompat() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.ndlb_preferences, rootKey)

        findPreference<EditTextPreference>(NdlbSettings.KEY_BASE_URL)?.apply {
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            setOnPreferenceChangeListener { p, _ -> p.context?.let { main.post { bindSummaries() } }; true }
        }
        findPreference<EditTextPreference>(NdlbSettings.KEY_TOKEN)?.apply {
            setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            setOnPreferenceChangeListener { p, _ -> p.context?.let { main.post { bindSummaries() } }; true }
        }
        findPreference<EditTextPreference>(NdlbSettings.KEY_GIGS_URL)?.apply {
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            setOnPreferenceChangeListener { p, _ -> p.context?.let { main.post { bindSummaries() } }; true }
        }
        findPreference<ListPreference>(NdlbSettings.KEY_MIX_SOURCE)?.apply {
            setOnPreferenceChangeListener { p, _ -> main.post { bindSummaries() }; true }
        }

        findPreference<Preference>("ndlb_test_connection")?.apply {
            setOnPreferenceClickListener {
                val app = requireContext().applicationContext
                summary = getString(R.string.ndlb_settings_test_running)
                isEnabled = false
                io.execute {
                    val out = NdlbApi.status(app)
                    main.post {
                        if (!isAdded) return@post
                        isEnabled = true
                        val ok = (out as? NdlbOutcome.Ok<NdlbStatus>)?.value
                        summary = when {
                            ok == null -> NdlbUi.describe(out).ifBlank { getString(R.string.ndlb_discover_no_hits) }
                            ok.healthy == false -> getString(R.string.ndlb_settings_test_unhealthy)
                            ok.artists != null -> getString(R.string.ndlb_settings_test_ok, ok.artists ?: 0)
                            else -> getString(R.string.ndlb_settings_test_ok_plain)
                        }
                    }
                }
                true
            }
        }

        findPreference<Preference>("ndlb_mix_persource")?.apply {
            setOnPreferenceClickListener {
                val ctx = requireContext()
                val values = arrayOf(0, 2, 4, 6, 8)
                val labels = arrayOf(
                    getString(R.string.ndlb_settings_persource_default), "2", "4", "6", "8"
                )
                val cur = NdlbSettings.mixPerSource(ctx)
                val checked = values.indexOf(cur).let { if (it < 0) 0 else it }
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.ndlb_settings_persource_dialog)
                    .setSingleChoiceItems(labels, checked) { d, which ->
                        NdlbSettings.setMixPerSource(ctx, values[which])
                        d.dismiss()
                        bindSummaries()
                    }
                    .show()
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bindSummaries()
    }

    /** Current values into the summaries. The token is never printed — only whether it is set. */
    private fun bindSummaries() {
        val ctx = context ?: return
        val app = ctx.applicationContext
        findPreference<EditTextPreference>(NdlbSettings.KEY_BASE_URL)?.summary =
            NdlbSettings.baseUrl(app) ?: getString(R.string.ndlb_settings_not_set)
        findPreference<EditTextPreference>(NdlbSettings.KEY_TOKEN)?.summary =
            if (NdlbSettings.token(app) != null) getString(R.string.ndlb_settings_token_set)
            else getString(R.string.ndlb_settings_not_set)
        findPreference<EditTextPreference>(NdlbSettings.KEY_GIGS_URL)?.summary =
            NdlbSettings.gigsUrl(app) ?: getString(R.string.ndlb_settings_gigs_unset)
        findPreference<ListPreference>(NdlbSettings.KEY_MIX_SOURCE)?.let { p ->
            // Read-only summary: do NOT write the default into the pref from a render (audit M3) —
            // an unset pref means "bridge default" and stays that way until the user picks one.
            p.summary = p.entry ?: p.value
                ?: p.entries.firstOrNull()?.toString() ?: ""
        }
        findPreference<Preference>("ndlb_mix_persource")?.summary =
            NdlbSettings.mixPerSource(app).let { n ->
                if (n <= 0) getString(R.string.ndlb_settings_persource_default) else n.toString()
            }
        findPreference<Preference>("ndlb_mix_bag_info")?.summary =
            NdlbSettings.mixBag(app).ifBlank { getString(R.string.ndlb_settings_bag_default) }
        findPreference<Preference>("ndlb_version")?.summary = BuildConfig.VERSION_NAME
    }

    override fun onDestroy() {
        // onDestroy, not onDestroyView: a PreferenceFragmentCompat instance can get its view
        // recreated (back stack) and a shut-down executor would break the next Test connection (M3).
        io.shutdownNow()
        super.onDestroy()
    }
}
