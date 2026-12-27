package com.eddyizm.tempus.ndlb

import com.eddyizm.tempus.R

/**
 * The Discover tab's view registry — the one table that adds a page.
 *
 * A view is one row in [NdlbViews.ALL]: its id (the key `page` carries and `onSaveInstanceState`
 * saves), its tab label, whether it is the landing page, the gate that says whether the page can
 * be opened right now, and the fragment method that resets the page's own state and draws it.
 *
 * Adding a page = one `pageXxx()` method on [NdlbDiscoverFragment] (package-private, in this
 * package) and one row here. The tab strip ([NdlbDiscoverFragment.fillTabBar]), the page
 * dispatch in `openPage` and on view creation, the search row / Back chrome and the gate retry
 * all read this table, so there is nothing else to edit: the strip shows the gate's answer, the
 * page opens through [NdlbView.open], and a gated view whose gate is shut is refused (the module
 * map is asked once more and the page opens when the bridge says the module is back).
 */
class NdlbView(
    /** Stable key: the value `page` carries and `onSaveInstanceState` stores. */
    val id: String,
    /** The tab label. */
    val labelRes: Int,
    /** The landing page owns the search row and is the page Back falls back to. */
    val landing: Boolean,
    /** True while the page may be opened — a bridge-module gate lives here. */
    private val gate: () -> Boolean,
    /** Resets the page's own state and draws it (the fragment's own page method). */
    private val render: (NdlbDiscoverFragment) -> Unit,
) {
    /** Java-side name for [gate] — the tab strip and `openPage` read it. */
    fun ready(): Boolean = gate.invoke()

    /** Draw the page in [fragment]. */
    fun open(fragment: NdlbDiscoverFragment) = render.invoke(fragment)
}

object NdlbViews {
    const val DISCOVER = "discover"
    const val TOP_LISTS = "toplists"
    const val DJ_SETS = "djsets"
    const val GIGS = "gigs"

    /** The table. Order = the tab strip's order; the first row is the landing page. */
    @JvmField
    val ALL: List<NdlbView> = listOf(
        NdlbView(
            id = DISCOVER,
            labelRes = R.string.ndlb_tab_discover,
            landing = true,
            gate = { true },
            render = { f -> f.pageDiscover() },
        ),
        NdlbView(
            id = TOP_LISTS,
            labelRes = R.string.ndlb_tab_toplists,
            landing = false,
            gate = { true },
            render = { f -> f.pageTopLists() },
        ),
        NdlbView(
            id = DJ_SETS,
            labelRes = R.string.ndlb_tab_djsets,
            landing = false,
            gate = { true },
            render = { f -> f.pageDjSets() },
        ),
        // Gigs & Festivals is a bridge module surface (plan 1A M3): the tab exists only while
        // `GET <bridge>/modules` says `modules.gigs` is configured and available.
        NdlbView(
            id = GIGS,
            labelRes = R.string.ndlb_tab_gigs,
            landing = false,
            gate = { NdlbModules.gigsReady() },
            render = { f -> f.pageGigs() },
        ),
    )

    /** The view with this id, or null when the id is unknown. */
    @JvmStatic
    fun byId(id: String?): NdlbView? = ALL.firstOrNull { it.id == id }

    /** The views the tab strip shows right now: the table filtered by each gate. */
    @JvmStatic
    fun visible(): List<NdlbView> = ALL.filter { it.ready() }

    /** All ids in strip order. */
    @JvmStatic
    fun ids(): List<String> = ALL.map { it.id }

    /** The landing page's id: what `page` starts at and what Back returns to. */
    @JvmStatic
    fun landingId(): String = ALL.firstOrNull { it.landing }?.id ?: DISCOVER

    /** True when `page` is the landing page (it owns the search row). */
    @JvmStatic
    fun isLanding(page: String?): Boolean = byId(page)?.landing == true
}
