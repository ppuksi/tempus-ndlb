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
 * (`ndlb_base_url`, `ndlb_token`, `ndlb_mix_source`) so the screens that read them need no extra
 * code for the editing side. The exceptions are deliberate:
 *  - there is no gigs address to edit: the bridge serves `/gigs` and `/modules` (plan 1A M3), so
 *    the Gigs category carries a note showing the module state `GET /modules` last answered;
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

        findPreference<Preference>("ndlb_gigs_locations")?.apply {
            setOnPreferenceClickListener {
                openGigsLocations()
                true
            }
        }

        findPreference<Preference>("ndlb_shows_follow")?.apply {
            setOnPreferenceClickListener {
                openWeeklyShows()
                true
            }
        }

        findPreference<Preference>("ndlb_clear_fetched")?.apply {
            setOnPreferenceClickListener {
                confirmClearFetched()
                true
            }
        }
    }

    /**
     * The local fetched-markers set (`ndlb_fetched` prefs) is what makes a row read Play when the
     * bridge has not caught up yet. It is the one piece of state this phone owns and nothing else
     * clears it, so a file removed by hand kept its row reading Play. Show how many, offer a wipe.
     */
    private fun confirmClearFetched() {
        val ctx = context ?: return
        val n = NdlbFetched.count(ctx)
        if (n == 0) {
            toast(getString(R.string.ndlb_clear_fetched_summary_none))
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.ndlb_clear_fetched_confirm, n))
            .setMessage(R.string.ndlb_clear_fetched_body)
            .setPositiveButton(R.string.ndlb_clear_fetched_title) { _, _ ->
                val app = ctx.applicationContext
                val dropped = NdlbFetched.clear(app)
                toast(getString(R.string.ndlb_clear_fetched_done, dropped))
                bindSummaries()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(msg: String) {
        val ctx = context ?: return
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    /* ---------- gigs locations: GET/POST/DELETE <gigs>/gigs/locations ---------- */

    private fun openGigsLocations() {
        val app = (context ?: return).applicationContext
        io.execute {
            val out = NdlbApi.gigsLocations(app)
            main.post { if (isAdded) showGigsLocations(out) }
        }
    }

    private fun showGigsLocations(out: NdlbOutcome<NdlbGigsLocations>) {
        val ctx = context ?: return
        val payload = (out as? NdlbOutcome.Ok<NdlbGigsLocations>)?.value
        if (payload == null) {
            toast(getString(R.string.ndlb_gigs_loc_unavailable, NdlbUi.describe(out, "gigs service")))
            return
        }
        val locs = payload.locations.orEmpty()
        val labels = ArrayList<String>()
        val ids = ArrayList<String>()
        val home = payload.home?.label.orEmpty()
        labels.add(if (home.isBlank()) getString(R.string.ndlb_gigs_loc_home_plain)
                   else getString(R.string.ndlb_gigs_loc_home, home))
        ids.add("")                       // "" = the service's home
        for (l in locs) {
            labels.add(l.label ?: "")
            ids.add(l.id?.toString() ?: "")
        }
        val cur = NdlbSettings.gigsLoc(ctx) ?: ""
        val checked = ids.indexOf(cur).let { if (it < 0) 0 else it }
        val builder = AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_gigs_loc_dialog)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                NdlbSettings.setGigsLoc(ctx, ids[which], labels[which])
                d.dismiss()
                bindSummaries()
            }
            .setNeutralButton(R.string.ndlb_gigs_loc_add) { _, _ -> openCityPicker() }
            .setPositiveButton(android.R.string.ok, null)
        if (locs.isNotEmpty()) {
            builder.setNegativeButton(R.string.ndlb_gigs_loc_remove) { _, _ -> openRemoveLocation(locs) }
        }
        builder.show()
    }

    /**
     * Custom location: type any place name (owner, 2026-12-21: "I would prefer simple custom
     * field" over the service's hardcoded city list). The name is geocoded to lat/lon - first
     * against the service's own /gigs/cities list (instant, exact/prefix match), then Android's
     * Geocoder for anything else - and POSTed as a normal saved location.
     */
    private fun openCityPicker() {
        val ctx = context ?: return
        val input = android.widget.EditText(ctx)
        input.hint = getString(R.string.ndlb_gigs_loc_custom_hint)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setSingleLine(true)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val wrap = android.widget.FrameLayout(ctx)
        wrap.setPadding(pad, pad / 2, pad, 0)
        wrap.addView(input)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_gigs_loc_add)
            .setView(wrap)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val app = ctx.applicationContext
                io.execute {
                    val coords = resolvePlace(app, name)
                    main.post {
                        if (!isAdded) return@post
                        if (coords == null) {
                            toast(getString(R.string.ndlb_gigs_loc_not_found, name))
                        } else {
                            addLocation(name, coords.first, coords.second)
                        }
                    }
                }
            }
            .show()
    }

    /** Place name -> (lat, lon): the service's city list first, then Android's Geocoder. */
    @Suppress("DEPRECATION")
    private fun resolvePlace(app: android.content.Context, name: String): Pair<Double, Double>? {
        val cities = (NdlbApi.gigsCities(app) as? NdlbOutcome.Ok<NdlbGigsCities>)?.value
            ?.cities.orEmpty()
        val hit = cities.firstOrNull { it.name?.equals(name, ignoreCase = true) == true }
            ?: cities.firstOrNull { it.name?.startsWith(name, ignoreCase = true) == true }
        if (hit?.lat != null && hit.lon != null) return hit.lat to hit.lon
        return try {
            val found = android.location.Geocoder(app, java.util.Locale.getDefault())
                .getFromLocationName(name, 1)
            val g = found?.firstOrNull()
            if (g != null) g.latitude to g.longitude else null
        } catch (e: Exception) {
            null
        }
    }

    private fun showCityPicker(out: NdlbOutcome<NdlbGigsCities>) {
        val ctx = context ?: return
        val cities = (out as? NdlbOutcome.Ok<NdlbGigsCities>)?.value?.cities.orEmpty()
            .filter { !it.name.isNullOrBlank() }
        if (cities.isEmpty()) {
            toast(getString(R.string.ndlb_gigs_loc_unavailable, NdlbUi.describe(out, "gigs service")))
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_gigs_loc_pick_city)
            .setItems(cities.map { it.name ?: "" }.toTypedArray()) { _, which ->
                val c = cities[which]
                addLocation(c.name ?: "", c.lat ?: 0.0, c.lon ?: 0.0)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addLocation(label: String, lat: Double, lon: Double) {
        val app = (context ?: return).applicationContext
        io.execute {
            val out = NdlbApi.gigsLocationAdd(app, label, lat, lon)
            main.post {
                if (!isAdded) return@post
                val res = (out as? NdlbOutcome.Ok<NdlbGigsLocationAdd>)?.value
                val added = res?.added
                if (added == null) {
                    toast(getString(R.string.ndlb_gigs_loc_failed, NdlbUi.describe(out, "gigs service")))
                    return@post
                }
                // pick the new location right away: that is what the user added it for
                NdlbSettings.setGigsLoc(app, added.id?.toString(), added.label)
                bindSummaries()
                openGigsLocations()
            }
        }
    }

    private fun openRemoveLocation(locs: List<NdlbGigLocation>) {
        val ctx = context ?: return
        if (locs.isEmpty()) return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_gigs_loc_remove_title)
            .setItems(locs.map { it.label ?: "" }.toTypedArray()) { _, which ->
                val l = locs[which]
                val id = l.id ?: return@setItems
                val app = ctx.applicationContext
                io.execute {
                    val out = NdlbApi.gigsLocationDelete(app, id)
                    main.post {
                        if (!isAdded) return@post
                        if (out !is NdlbOutcome.Ok) {
                            toast(getString(R.string.ndlb_gigs_loc_failed,
                                NdlbUi.describe(out, "gigs service")))
                            return@post
                        }
                        if (NdlbSettings.gigsLoc(app) == id.toString()) {
                            NdlbSettings.setGigsLoc(app, null, null)
                        }
                        toast(getString(R.string.ndlb_gigs_loc_deleted, l.label ?: ""))
                        bindSummaries()
                        openGigsLocations()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /* ---------- weekly shows: GET /shows + POST /follow (add or drop) ---------- */

    private fun openWeeklyShows() {
        val app = (context ?: return).applicationContext
        io.execute {
            val out = NdlbApi.shows(app, false)
            main.post { if (isAdded) showWeeklyShows(out) }
        }
    }

    private fun showWeeklyShows(out: NdlbOutcome<NdlbShows>) {
        val ctx = context ?: return
        val shows = (out as? NdlbOutcome.Ok<NdlbShows>)?.value
        val items = shows?.items.orEmpty()
        val hidden = shows?.hidden.orEmpty()
        val labels = ArrayList<String>()
        for (s in items) labels.add(s.label ?: "")
        for (h in hidden) labels.add("$h  (dropped — tap to follow again)")
        val builder = AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_shows_dialog)
            .setNeutralButton(R.string.ndlb_shows_add) { _, _ -> promptAddShow() }
            .setPositiveButton(android.R.string.ok, null)
        if (labels.isEmpty()) {
            builder.setMessage(
                if (shows?.pending == true) R.string.ndlb_shows_pending
                else R.string.ndlb_shows_none
            )
        } else {
            builder.setItems(labels.toTypedArray()) { _, which ->
                if (which < items.size) {
                    val label = items[which].label ?: ""
                    if (label.isNotBlank()) confirmDropShow(label)
                } else {
                    // a dropped show: tapping it follows it again (POST /follow {label})
                    val label = hidden[which - items.size]
                    if (label.isNotBlank()) confirmFollowShow(label)
                }
            }
        }
        builder.show()
    }

    private fun confirmDropShow(label: String) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.ndlb_shows_drop, label))
            .setPositiveButton(android.R.string.ok) { _, _ -> followPost(label, remove = true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmFollowShow(label: String) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.ndlb_shows_follow_again, label))
            .setPositiveButton(android.R.string.ok) { _, _ -> followPost(label, remove = false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun promptAddShow() {
        val ctx = context ?: return
        val input = android.widget.EditText(ctx)
        input.hint = getString(R.string.ndlb_shows_add_hint)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ndlb_shows_add)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val label = input.text?.toString()?.trim().orEmpty()
                if (label.isNotEmpty()) followPost(label, remove = false)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun followPost(label: String, remove: Boolean) {
        val app = (context ?: return).applicationContext
        io.execute {
            val out = if (remove) NdlbApi.unfollowShow(app, label) else NdlbApi.followShow(app, label)
            main.post {
                if (!isAdded) return@post
                val res = (out as? NdlbOutcome.Ok<NdlbFollowResult>)?.value
                if (res?.ok != true) {
                    toast(getString(R.string.ndlb_shows_failed, NdlbUi.describe(out, "bridge")))
                    return@post
                }
                bindSummaries()
                openWeeklyShows()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bindSummaries()
        // Entry refresh of the module gate (plan 1A M3): the gigs note shows the state GET /modules
        // answers now, and a gigs address left by an older build is dropped (never read as a URL).
        val app = context?.applicationContext ?: return
        NdlbSettings.dropStaleGigsUrl(app)
        NdlbModules.refresh(app) { if (isAdded) bindSummaries() }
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
        findPreference<Preference>("ndlb_gigs_bridge_note")?.summary =
            getString(R.string.ndlb_settings_gigs_bridge_summary) + "\n" +
                getString(R.string.ndlb_settings_gigs_module_state, NdlbModules.gigsStateText())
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
        findPreference<Preference>("ndlb_gigs_locations")?.summary =
            NdlbSettings.gigsLocLabel(app) ?: getString(R.string.ndlb_gigs_loc_summary)
        findPreference<Preference>("ndlb_version")?.summary = BuildConfig.VERSION_NAME
        findPreference<Preference>("ndlb_clear_fetched")?.summary = NdlbFetched.count(app).let { n ->
            if (n <= 0) getString(R.string.ndlb_clear_fetched_summary_none)
            else getString(R.string.ndlb_clear_fetched_summary, n)
        }
    }

    override fun onDestroy() {
        // onDestroy, not onDestroyView: a PreferenceFragmentCompat instance can get its view
        // recreated (back stack) and a shut-down executor would break the next Test connection (M3).
        io.shutdownNow()
        super.onDestroy()
    }
}
