package com.eddyizm.tempus.ndlb

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.eddyizm.tempus.R
import com.eddyizm.tempus.helper.ThemeHelper
import com.eddyizm.tempus.navigation.setUpEdgeToEdge
import com.google.android.material.appbar.MaterialToolbar

/**
 * Hosts the fork's own settings page (bridge URL + token, gigs service, DJ-set defaults) using the
 * same toolbar/rows as the app's Settings screen. Reached from Settings -> "Music requests &
 * Discover". The three raw EditText rows used to sit in the middle of the upstream settings list;
 * the owner (2026-12-21) asked for a proper page on the Tempus side.
 */
class NdlbSettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.enableThemeSwitch(this)
        setUpEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.fragment_settings)

        findViewById<MaterialToolbar>(R.id.settings_toolbar).apply {
            setTitle(R.string.ndlb_settings_title)
            setNavigationOnClickListener { finish() }
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_container, NdlbSettingsFragment())
                .commit()
        }
    }
}
