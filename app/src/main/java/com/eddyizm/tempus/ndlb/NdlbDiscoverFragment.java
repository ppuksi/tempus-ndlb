package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.bumptech.glide.Glide;
import com.eddyizm.tempus.R;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Discover tab (phase 6.5b): the phone's half of the bridge's Discover endpoints.
 *
 * Three things, in the order they were asked for:
 *  - a name search (`GET /search?q=`) that resolves a MusicBrainz artist, then shows that artist's
 *    discography (Request per album, "Request all") and Deezer top songs (Fetch -> tracklane);
 *  - genre charts / top lists (`GET /charts?genre=`) with a Fetch per row;
 *  - full DJ sets (`GET /mixes?q=`, the host mixlane's yt-dlp search) — browse only until the
 *    mixlane gets a fetch route.
 *
 * Everything is built in code (ADR-13), the whole screen stays silent on read failures (ADR-7) and
 * the only lines it ever shows are the Discover notices the contract allows.
 */
public final class NdlbDiscoverFragment extends Fragment {
    private static final String TAG = "NdlbSection";
    /**
     * A small pool, not one thread: an artist open queues discography + top songs + library mixes +
     * a yt-dlp mix search with a 200 s callTimeout, and on a single queue the next tap waits behind
     * the slowest call (the comment "each block renders as it answers" was only true while nothing
     * was stuck in front of it).
     */
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Bumped by every page change; a reply that belongs to an older page must not draw on it. */
    private volatile int pageGen;

    /**
     * A main-thread continuation that only runs while the page it was started for is still the
     * current one. Without it a slow reply (a yt-dlp mix search, a MusicBrainz album) appended its
     * rows to whatever page the user had moved on to — on the emulator the Trance chart ended up
     * with the Blueprint album tracklist glued under row 50.
     */
    private void onPage(final int gen, final Runnable r) {
        MAIN.post(() -> {
            if (destroyed || gen != pageGen) return;
            r.run();
        });
    }

    private Context ctx;
    private LinearLayout content;
    private EditText query;
    private volatile boolean destroyed;
    private Runnable typeSearch;
    /** The 30 s preview player (shared class: the artist page's top songs use the same one). */
    private NdlbPreviewer previewer;
    private NdlbArtistHit lastArtist;

    /** The DJ Sets search box's text (a track-menu deep link prefills it, renderDjSets shows it). */
    private String mixQuery = "";

    /**
     * The track menu's "DJ sets" / "Gigs" rows land here (NdlbDeepLink): the query is this
     * track's first artist name and the page that owns the search box applies it.
     */
    private final NdlbDeepLink.Sink deepLinkSink = (which, query) -> applyDeepLink(which, query);

    private void applyDeepLink(String which, String query) {
        if (destroyed) return;
        String q = query == null ? "" : query.trim();
        if (NdlbDeepLink.PAGE_DJSETS.equals(which)) {
            mixQuery = q;
            openPage(NdlbViews.DJ_SETS);
            if (!q.isEmpty()) djSetSearch(q);
        } else if (NdlbDeepLink.PAGE_GIGS.equals(which)) {
            gigsQuery = q;
            openPage(NdlbViews.GIGS);
        }
    }

    /**
     * Where NdlbFetches sends the landed / failed / slow lines while this screen is alive: one
     * process-wide registry drives every row, and the notice is the screen's own (tappable) toast.
     */
    private final NdlbFetches.Notice fetchNotice = new NdlbFetches.Notice() {
        @Override
        public void landed(NdlbTrackJob job, String artist, String title) {
            toastPlayable(getString(R.string.ndlb_fetched_as, landedName(job, title)),
                    () -> playSong(artist, title));
        }

        @Override
        public void failed(String reason) {
            toast(getString(R.string.ndlb_request_failed, reason));
        }

        @Override
        public void slow() {
            toast(getString(R.string.ndlb_fetch_slow));
        }
    };

    /* ---------- page chrome + Gigs page state (the gigs service has its own base URL) ---------- */

    /** Which screen of the Discover tab is showing: one of the ids in {@link NdlbViews#ALL}. */
    private String page = NdlbViews.landingId();
    /**
     * A drill-down page (an artist page or an album page) is open inside the Discover tab. System
     * Back must then return to the landing instead of popping the nav stack into whatever tab was
     * open before (owner, 2026-12-22: "if press back on bottom goes to back to downloads page").
     */
    private boolean discoverDeep;
    private ScrollView scrollView;
    private View searchRowView;
    private LinearLayout tabBar;
    private androidx.activity.OnBackPressedCallback backCb;

    /**
     * Top Lists page: the group chip and the chart inside it — the state the page remembers.
     * Both are null on a cold open, so the picker lands on the bridge's own `default` chart
     * (`chart-catalog.default`, resolved by [NdlbCharts.resolve]); they are filled the moment the
     * page resolves a position, and a saved instance state restores them verbatim.
     */
    private String toplistsGroup;
    private String toplistsChart;
    /** Scroll of the two chip rows: a chip tap redraws the page, and the rows must stay put. */
    private int tlGroupScroll;
    private int tlChartScroll;
    private LinearLayout tlBody;

    private static final String[] GIG_WHEN = {"week", "month", "3m", "all"};
    private static final String[] GIG_WHERE = {"nearby", "fi", "nordics", "travel"};
    private static final String[] GIG_SORT = {"date", "distance", "match"};
    /** Page size: the gigs API caps `limit` at 200 (asked 400 on 2026-12-20, got 200). */
    private static final int GIGS_PAGE = 150;

    private String gigsWhen = "3m";
    private String gigsWhere = "travel";
    private String gigsSort = "date";
    private boolean gigsMatchOnly;
    /** Saved search locations from the gigs service (GET /gigs/locations); null = not fetched yet. */
    private NdlbGigsLocations gigsLocs;
    private boolean gigsLocsTried;
    private final java.util.List<NdlbGigEvent> gigsEvents = new java.util.ArrayList<>();
    private int gigsTotal;
    private int gigsFestivals;
    private LinearLayout gigsBody;
    private TextView gigsStats;
    /** Custom search in the gigs view (artist / keyword) - sent as `q=` to /gigs/events. */
    private String gigsQuery = "";
    /** "list" or "calendar": the gigs view can be browsed either way (owner, 2026-12-21). */
    private String gigsMode = "list";
    /** True while a single event's detail is on screen: Back must return to the gigs list. */
    private boolean gigDetailOpen;
    /** Month shown in the gigs calendar view (yyyy-MM, null = the first event's month). */
    private String gigMonth = null;
    /** Day picked in the calendar (yyyy-MM-dd), null = every day of the month. */
    private String gigDayPick = null;
    /** Pending debounce runnable for the gigs search field. */
    private Runnable gigsSearchRun;
    /** Months whose events are being fetched right now, keyed `yyyy-MM@<pageGen>` (calendar nav/swipe). */
    private final java.util.Set<String> gigsMonthBusy = new java.util.HashSet<>();
    /** Months whose fetch FAILED: never cached as an empty month, the grid offers a retry. */
    private final java.util.Set<String> gigsMonthFail = new java.util.HashSet<>();
    /** Month calendar data: yyyy-MM -> that month's complete event list (own paged fetch). */
    private final java.util.Map<String, java.util.List<NdlbGigEvent>> gigsCalendar = new java.util.HashMap<>();
    /**
     * True once a list reply for the CURRENT filters has landed. The gigs view redraws from the
     * loaded rows while this is true (coming back from an opened event, toggling List | Calendar),
     * instead of re-fetching and dumping the user at the top of a fresh page.
     */
    private boolean gigsLoaded;
    /** Where the opened event left the scroll position (put back when the detail closes). */
    private int gigsReturnScroll;
    /** Scroll target for the next gigs page draw; -1 = keep the current position. */
    private int gigsScrollTarget = -1;
    /** Scroll offset still to be applied once the rows are on screen (0 = none). */
    private int gigsPendingScroll;

    private interface OnChip {
        void pick(String key);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull android.view.LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        ctx = requireContext();
        destroyed = false;   // the fragment can come back after onDestroyView (back stack)
        previewer = new NdlbPreviewer(ctx);
        if (savedInstanceState != null) {
            page = savedInstanceState.getString("ndlb_page", NdlbViews.landingId());
            gigsWhen = savedInstanceState.getString("ndlb_gigs_when", "3m");
            gigsWhere = savedInstanceState.getString("ndlb_gigs_where", "travel");
            gigsSort = savedInstanceState.getString("ndlb_gigs_sort", "date");
            gigsMatchOnly = savedInstanceState.getBoolean("ndlb_gigs_match", false);
            // The view the user was in (List|Calendar), the month/day he was reading and his
            // search text. The bottom-nav switch saves this fragment's state (NavigationUI
            // saveState/restoreState), so without them a glance at another tab dropped the
            // calendar back to List on the first month.
            gigsMode = savedInstanceState.getString("ndlb_gigs_mode", gigsMode);
            gigMonth = savedInstanceState.getString("ndlb_gigs_month", null);
            gigDayPick = savedInstanceState.getString("ndlb_gigs_day", null);
            gigsQuery = savedInstanceState.getString("ndlb_gigs_q", "");
            toplistsGroup = savedInstanceState.getString("ndlb_tl_group", null);
            toplistsChart = savedInstanceState.getString("ndlb_tl_chart", null);
            mixSource = savedInstanceState.getString("ndlb_mix_source", mixSource);
        }
        String prefMix = NdlbSettings.INSTANCE.mixSource(ctx);
        if (!TextUtils.isEmpty(prefMix)) mixSource = prefMix;
        ScrollView scroll = new ScrollView(ctx);
        scrollView = scroll;
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        // The peek player bar and the bottom nav overlay the bottom of this fragment: with only a
        // 16dp bottom pad the last row of any list sits behind them and cannot be scrolled into
        // view — on the device the "Show more mixes" link was literally unreachable. The shared
        // reserve (peek + bottom nav + system bars) is what keeps every screen clear of both
        // overlays (owner, 2026-12-22: "the menus and active song eats the bottom tracks").
        int reserve = pad + NdlbUi.bottomReserve(ctx);
        root.setPadding(pad, pad, pad, reserve);
        scroll.setClipToPadding(false);
        scroll.addView(root);

        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        query = new EditText(ctx);
        query.setHint(getString(R.string.ndlb_discover_hint));
        query.setSingleLine(true);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchRow.addView(query);
        TextView go = actionText(getString(R.string.ndlb_discover_search));
        go.setOnClickListener(v -> runSearch());
        query.setOnEditorActionListener((v, id, e) -> {
            runSearch();
            return true;
        });
        searchRow.addView(go);
        root.addView(buildTabBar());
        root.addView(searchRow);
        searchRowView = searchRow;
        // The box answers while you type (owner: "shitty search on discover" — it only ran on
        // submit, so the page sat empty with a keyboard open). 400 ms debounce, min 3 chars.
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                final String q = e == null ? "" : e.toString().trim();
                if (typeSearch != null) MAIN.removeCallbacks(typeSearch);
                if (q.length() < 3) return;
                pendingTypeFetch = q;
                typeSearch = () -> {
                    if (!destroyed && isAdded()) runSearch(q, true);
                };
                MAIN.postDelayed(typeSearch, 400);
            }
        });

        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content);
        // The page comes from the view registry (NdlbViews): `page` is restored from the saved
        // state or is the landing, and the view's own render hook draws it.
        NdlbView startView = NdlbViews.byId(page);
        if (startView == null) {
            page = NdlbViews.landingId();
            startView = NdlbViews.byId(page);
        }
        startView.open(this);
        return scroll;
    }

    /**
     * The tab bar of the Discover tab: Discover | Top Lists | DJ Sets | Gigs & Festivals.
     * The genre chips row and the in-page "‹ Discover" back links were what made the old layout
     * crowded; each screen now has one fixed way in and the tabs are the way back.
     */
    private HorizontalScrollView buildTabBar() {
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        fillTabBar(row);
        hs.addView(row);
        tabBar = row;
        styleTabs();
        return hs;
    }

    /**
     * The tabs that exist right now, in registry order (NdlbViews.ALL). A view whose gate is
     * shut is not drawn — Gigs & Festivals is a bridge module surface (plan 1A M3), so the tab is
     * built only while `GET <bridge>/modules` says `modules.gigs` is configured and available
     * (the process-wide answer NdlbModules keeps) and no `/gigs/` request fires while it is shut.
     */
    private void fillTabBar(LinearLayout row) {
        row.removeAllViews();
        for (NdlbView view : NdlbViews.visible()) {
            final String key = view.getId();
            TextView t = new TextView(ctx);
            t.setText(getString(view.getLabelRes()));
            t.setTextSize(15f);
            t.setPadding(dp(12), dp(8), dp(12), dp(8));
            t.setTag(key);
            t.setTextColor(accent());
            t.setOnClickListener(v -> {
                if (!key.equals(page)) openPage(key);
            });
            row.addView(t);
        }
    }

    /** The module answer landed: re-read the gate and redraw the strip in place. */
    private void refreshTabBar() {
        if (tabBar == null || destroyed) return;
        fillTabBar(tabBar);
        styleTabs();
    }

    private void styleTabs() {
        if (tabBar == null) return;
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            View v = tabBar.getChildAt(i);
            if (v instanceof TextView) {
                boolean on = page.equals(v.getTag());
                TextView tv = (TextView) v;
                tv.setTypeface(tv.getTypeface(), on ? Typeface.BOLD : Typeface.NORMAL);
                tv.setAlpha(on ? 1f : 0.65f);
            }
        }
    }

    /**
     * The page (and its facet state) survives an Activity recreation — the Discover tab is not a
     * nav destination per page, so without this the DJ-sets search lost the page the moment the
     * keyboard opened (cassandra check 2 / D9, 2026-12-20).
     */
    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("ndlb_page", page);
        outState.putString("ndlb_gigs_when", gigsWhen);
        outState.putString("ndlb_gigs_where", gigsWhere);
        outState.putString("ndlb_gigs_sort", gigsSort);
        outState.putBoolean("ndlb_gigs_match", gigsMatchOnly);
        outState.putString("ndlb_gigs_mode", gigsMode);
        outState.putString("ndlb_gigs_month", gigMonth);
        outState.putString("ndlb_gigs_day", gigDayPick);
        outState.putString("ndlb_gigs_q", gigsQuery);
        outState.putString("ndlb_tl_group", toplistsGroup);
        outState.putString("ndlb_tl_chart", toplistsChart);
        outState.putString("ndlb_mix_source", mixSource);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // The gigs page is a screen inside the Discover tab: system Back returns to the landing
        // page instead of leaving the tab (it is not a nav destination of its own).
        backCb = new androidx.activity.OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                // The big player screen is the activity's bottom sheet. Back there must do what
                // a swipe-down does: collapse the sheet and leave the tab you were reading alone.
                // (owner, 2026-12-21: "when track is on big screen clicking back it reverts to
                // discover main page instead of the open tab; swiping track down keeps the right
                // tab page" - this callback was eating that Back press.)
                android.app.Activity act = getActivity();
                if (act instanceof com.eddyizm.tempus.ui.activity.MainActivity
                        && ((com.eddyizm.tempus.ui.activity.MainActivity) act).isBottomSheetExpanded()) {
                    ((com.eddyizm.tempus.ui.activity.MainActivity) act).collapseBottomSheetDelayed();
                    return;
                }
                // Back inside the gigs tab walks back one level (detail -> gigs list) instead of
                // jumping to the Discover landing page (owner, 2026-12-21: "if I click back from
                // that opened view it reverts back to discover tab and not on the gig view").
                if (NdlbViews.GIGS.equals(page) && gigDetailOpen) {
                    closeGigDetail();
                    return;
                }
                // An opened artist or album page inside the Discover tab: Back returns to the
                // landing page, not out of the tab.
                if (NdlbViews.isLanding(page) && discoverDeep) {
                    backToLanding();
                    return;
                }
                openPage(NdlbViews.landingId());
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), backCb);
        NdlbFetches.setNotice(fetchNotice);
        NdlbDeepLink.attach(deepLinkSink);
        refreshChrome();
        // Entry refresh of the module gate (plan 1A M3): the tab strip was built from the cached
        // answer; when this read lands or changes it, the Gigs & Festivals tab follows it.
        NdlbModules.refresh(ctx, () -> {
            if (!destroyed && isAdded()) refreshTabBar();
        });
    }

    @Override
    public void onDestroyView() {
        destroyed = true;
        pageGen++;
        // The view (and with it the opened artist/album/event) is gone: a flag that outlives it
        // would leave backCb enabled on the rebuilt landing and eat the next Back (audit LOW 10).
        discoverDeep = false;
        gigDetailOpen = false;
        NdlbFetches.clearNotice(fetchNotice);
        NdlbDeepLink.detach(deepLinkSink);
        NdlbApi.cancelPageReads();
        stopPreview();
        if (previewer != null) previewer.release();
        super.onDestroyView();
    }

    /** Stop the preview; the player itself (and its one-at-a-time rules) lives in NdlbPreviewer. */
    private void stopPreview() {
        if (previewer != null) previewer.stop();
    }

    /**
     * A chart row's Preview: the `/charts` URL is a signed Deezer link that expires in ~15 min, so
     * NdlbPreviewer mints a fresh one (`GET /preview?deezerId=`) at play time and falls back to the
     * embedded URL. The button is the grey play/pause glyph (owner, 2026-12-21: "the preview text
     * should be simple gray play button").
     */
    private void previewChartItem(final NdlbChartItem it, final TextView action) {
        if (previewer != null) previewer.previewDeezer(ctx, it.getDeezerId(), it.getPreview(), action);
    }

    /** The grey preview toggle a track row shows beside its download / play action. */
    private TextView previewAction() {
        TextView t = actionText("");
        NdlbActions.previewPlay(ctx, t);
        return t;
    }

    /** A square thumbnail (Glide scales it; no extra library). */
    private ImageView thumb(String url, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        int px = dp(sizeDp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px, px);
        lp.rightMargin = dp(10);
        iv.setLayoutParams(lp);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!TextUtils.isEmpty(url)) {
            // Direct load: the content provider runs a nested Glide request inside openFile and
            // deadlocks Glide's source pool (owner, 2026-12-21: covers blank across the app).
            NdlbImages.load(ctx, iv, url);
        }
        return iv;
    }

    /* ---------- rendering helpers ---------- */

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private Integer accentColor;

    /** Cached; the TypedArray is recycled (cassandra: it leaked one per row). */
    private int accent() {
        if (accentColor == null) {
            android.content.res.TypedArray ta =
                    ctx.getTheme().obtainStyledAttributes(new int[]{androidx.appcompat.R.attr.colorAccent});
            try {
                accentColor = ta.getColor(0, 0xFF4FC3F7);
            } finally {
                ta.recycle();
            }
        }
        return accentColor;
    }

    private boolean canPost() {
        return NdlbSettings.INSTANCE.canPost(ctx);
    }

    private boolean isFetched(String artist, String title) {
        return NdlbFetched.isFetched(ctx, artist, title);
    }

    private void markFetched(String artist, String title) {
        NdlbFetched.mark(ctx, artist, title);
    }

    /** True when the query text and this artist name share the words (both directions, lenient). */
    private static boolean nameMatches(String nq, @Nullable String artist) {
        String a = NdlbText.norm(artist);
        if (nq.isEmpty() || a.isEmpty()) return false;
        return a.contains(nq) || nq.contains(a) || a.startsWith(nq) || nq.startsWith(a);
    }

    /** One Navidrome search for a library copy of (artist, title); null when nothing matches. */
    private com.eddyizm.tempus.subsonic.models.Child searchOwnSong(String artist, String title) {
        try {
            retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                    com.eddyizm.tempus.App.getSubsonicClientInstance(false).getSearchingClient()
                            .search3((artist + " " + NdlbText.baseTitle(title)).trim(), 10, 0, 0, 0, 0, 0).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null
                    && r.body().getSubsonicResponse().getSearchResult3() != null) {
                java.util.List<com.eddyizm.tempus.subsonic.models.Child> songs =
                        r.body().getSubsonicResponse().getSearchResult3().getSongs();
                if (songs != null) {
                    String wanted = title.trim().toLowerCase();
                    String wantedBase = NdlbText.baseTitle(title);
                    com.eddyizm.tempus.subsonic.models.Child partial = null;
                    for (com.eddyizm.tempus.subsonic.models.Child c : songs) {
                        if (c.getTitle() == null) continue;
                        String t = c.getTitle().trim().toLowerCase();
                        if (t.equals(wanted)) return c;
                        if (partial == null && NdlbText.baseTitle(c.getTitle()).equals(wantedBase)) partial = c;
                    }
                    return partial;
                }
            }
        } catch (Exception ignored) {
            // silent, like every other read path here
        }
        return null;
    }

    /** "Title (Mix)" -> "title": the part before the first bracket, lowercased. */
    /**
     * Play a landing/owned single through the app's own player.
     *
     * Same rule as NdlbSection (ndlb.9): exact title first, else the same BASE title (brackets
     * dropped, so a Deezer "(Mixed)" matches a library "(Original Mix)"), NO first-result fallback,
     * and a toast when nothing matches. The first copy of this helper regressed that fix
     * (cassandra HIGH, 2026-12-19) on the very page that lists bracket-heavy titles.
     */
    private void playSong(final String artist, final String title) {
        if (TextUtils.isEmpty(title)) return;
        stopPreview();   // one audio feed at a time, in both directions
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            com.eddyizm.tempus.subsonic.models.Child found = null;
            // A freshly fetched file takes a moment for Navidrome to index, so the first search
            // after "Added" can legitimately miss. Retry twice (~1.6 s apart) before giving up —
            // the owner hit a Play that "did nothing" because the scan had not landed yet.
            for (int attempt = 0; attempt < 3 && found == null; attempt++) {
                if (attempt > 0) {
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                found = searchOwnSong(artist, title);
            }
            final com.eddyizm.tempus.subsonic.models.Child song = found;
            onPage(gen, () -> {
                if (destroyed) return;
                if (song == null) {
                    toast(getString(R.string.ndlb_play_not_found, title));
                    return;
                }
                if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                    com.eddyizm.tempus.service.MediaManager.startQueue(
                            ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                                    .getMediaBrowserListenableFuture(), song);
                    if (ctx instanceof com.eddyizm.tempus.ui.activity.MainActivity) {
                        ((com.eddyizm.tempus.ui.activity.MainActivity) ctx).setBottomSheetInPeek(true);
                    }
                }
            });
        });
    }

    /* ---------- "More like <artist>" rail (GET /similar-songs, top of the landing) ---------- */

    private static final int SIMILAR_ROWS = 12;
    /** The rail box currently on the page (removed and rebuilt by its reload glyph). */
    @Nullable
    private View similarRail;

    /**
     * The fork's similar-songs rail at the TOP of the Discover landing (owner, 2026-12-22: the
     * Feishin discover page has it against the artist that is playing). The bridge walks the seed
     * artist's neighbours and answers their Deezer top tracks with the library-owned ones dropped,
     * so this is new material, not the shelves you already have.
     */
    private void loadSimilarRail(final int gen) {
        final String seedId = NdlbNowPlaying.artistId(ctx);
        if (TextUtils.isEmpty(seedId)) return;   // nothing has played yet: no rail
        // The +5 s prefetch (NdlbPrefetch) already warmed this seed: paint it now, no read.
        final NdlbOutcome<NdlbSimilarSongs> cached = NdlbLandingCache.similarFor(seedId);
        if (cached != null) {
            renderSimilarRail(cached, NdlbNowPlaying.artistName(ctx));
            return;
        }
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbSimilarSongs> out =
                    NdlbApi.INSTANCE.similarSongs(ctx, seedId, SIMILAR_ROWS, false);
            NdlbLandingCache.putSimilar(seedId, out);
            onPage(gen, () -> {
                if (destroyed || !NdlbViews.isLanding(page)) return;
                renderSimilarRail(out, NdlbNowPlaying.artistName(ctx));
            });
        });
    }

    /** The reload glyph on the rail: a fresh fan-out (`refresh=1`), with a line while it runs. */
    private void refreshSimilarRail() {
        final String seedId = NdlbNowPlaying.artistId(ctx);
        if (TextUtils.isEmpty(seedId)) return;
        final String name = NdlbNowPlaying.artistName(ctx);
        if (similarRail != null) {
            content.removeView(similarRail);
            similarRail = null;
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(similarHead(name));
        TextView wait = new TextView(ctx);
        wait.setText(getString(R.string.ndlb_discover_searching));
        wait.setAlpha(0.7f);
        wait.setTextSize(13f);
        box.addView(wait);
        content.addView(box, 0);
        similarRail = box;
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbSimilarSongs> out =
                    NdlbApi.INSTANCE.similarSongs(ctx, seedId, SIMILAR_ROWS, true);
            NdlbLandingCache.putSimilar(seedId, out);
            onPage(gen, () -> {
                if (destroyed || !NdlbViews.isLanding(page)) return;
                renderSimilarRail(out, name);
            });
        });
    }

    private LinearLayout similarHead(String seedName) {
        String label = TextUtils.isEmpty(seedName)
                ? getString(R.string.ndlb_similar_title_plain)
                : getString(R.string.ndlb_similar_title, seedName);
        LinearLayout head = row(label, "", "");
        TextView act = actionOf(head);
        if (act != null) {
            NdlbActions.reloadButton(ctx, act);
            act.setOnClickListener(v -> refreshSimilarRail());
        }
        return head;
    }

    private void renderSimilarRail(final NdlbOutcome<NdlbSimilarSongs> out, final String seedName) {
        final NdlbSimilarSongs sim = ok(out);
        if (sim == null) return;   // silent on a read failure: the landing stays quiet (ADR-7)
        if (similarRail != null) {
            content.removeView(similarRail);
            similarRail = null;
        }
        String name = seedName;
        if (TextUtils.isEmpty(name) && sim.getArtist() != null && sim.getArtist().getName() != null) {
            name = sim.getArtist().getName();
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(similarHead(name));
        List<NdlbSimilarItem> items = sim.getItems();
        if (items == null || items.isEmpty()) {
            if (Boolean.TRUE.equals(sim.getPending())) {
                // the bridge is still resolving the seed / its neighbours: same tap-to-retry note
                // the other pending sections use, never a bare "no hits"
                box.addView(pendingNote(this::refreshSimilarRail));
                content.addView(box, 0);
                similarRail = box;
            }
            return;
        }
        int shown = 0;
        for (NdlbSimilarItem it : items) {
            if (shown++ >= SIMILAR_ROWS) break;
            box.addView(similarRow(it));
        }
        content.addView(box, 0);
        similarRail = box;
    }

    /** One similar-songs row: cover, title, "neighbour · album", Preview, Fetch, golden Play. */
    private LinearLayout similarRow(final NdlbSimilarItem it) {
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        String sub = artist + (it.getAlbum() == null || it.getAlbum().isEmpty() ? "" : " · " + it.getAlbum());
        LinearLayout r = row(title, sub, null);
        r.addView(thumb(it.getCover(), 48), 0);
        if (!TextUtils.isEmpty(it.getPreview()) || !TextUtils.isEmpty(it.getDeezerId())) {
            TextView pv = previewAction();
            pv.setOnClickListener(v ->
                    previewer.previewDeezer(ctx, it.getDeezerId(), it.getPreview(), pv));
            r.addView(pv);
        }
        TextView act = dlAction();
        r.addView(act);
        final boolean inLib = Boolean.TRUE.equals(it.getOwned()) || isFetched(artist, title);
        final double wantSec = secsOf(it.getDurationMs());
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) {
            act.setVisibility(View.GONE);
        } else if (inLib) {
            bindPlayable(r, act, artist, title);
            r.addView(NdlbActions.menuButton(ctx, null, artist, title));
        } else if (attachFetch(artist, title, act, r, wantSec)) {
            // in flight: the row shows the lane's live status
        } else if (canPost()) {
            act.setOnClickListener(v -> fetchTrack(artist, title, act, r, wantSec));
        } else {
            act.setAlpha(0.4f);
            act.setEnabled(false);
        }
        java.util.List<TextView> texts = new java.util.ArrayList<>();
        collectText(r, texts);
        if (!texts.isEmpty()) {
            final TextView titleView = texts.get(0);
            titleView.setOnClickListener(v -> {
                if (inLib) playSong(artist, title);
                else if (canPost()) fetchTrack(artist, title, act, r, wantSec);
            });
        }
        if (texts.size() > 1 && !TextUtils.isEmpty(artist)) {
            final TextView subView = texts.get(1);
            subView.setOnClickListener(v -> openArtistByName(artist));
        }
        return r;
    }

    /**
     * The Discover landing page: the "More like <artist>" rail, top 5 of a couple of charts with a
     * "See all" that opens the full chart in Top Lists, then the rails (gigs, DJ sets, New & fresh).
     *
     * Second pass: the charts draw first and the rails are fetched in a second task. The gigs
     * service is another host; a missing one costs a full connectTimeout and made the whole
     * landing blank until it gave up (cassandra D2, 2026-12-20).
     */
    private void loadFrontPage() {
        if (TextUtils.isEmpty(NdlbSettings.INSTANCE.baseUrl(ctx))) return;
        lastArtist = null;   // the landing has no parent artist (audit ndlb.73 HIGH 2)
        final String[] genres = {"all", "trance"};
        final int gen = pageGen;
        // Instant path (owner, 2026-12-22: "can it load on background so that discover page is
        // instant?"): NdlbPrefetch keeps the landing's payloads warm in NdlbLandingCache, so when
        // both the charts and the rails are fresh the page paints from memory and no read is made.
        if (NdlbLandingCache.charts() != null && NdlbLandingCache.railsFresh()) {
            paintLandingFromCache();
            loadSimilarRail(gen);
            return;
        }
        loadSimilarRail(gen);   // top of the page; lands after the charts and inserts itself at 0
        EXECUTOR.execute(() -> {
            final java.util.LinkedHashMap<String, NdlbChart> loaded = new java.util.LinkedHashMap<>();
            final java.util.concurrent.atomic.AtomicReference<String> why =
                    new java.util.concurrent.atomic.AtomicReference<>("");
            for (String g : genres) {
                // A cancelled read (the page moved on, cancelPageReads) would otherwise be
                // followed by the next genre, each hanging until the timeout.
                if (gen != pageGen) return;
                NdlbOutcome<NdlbChart> out = NdlbApi.INSTANCE.charts(ctx, g, 10);
                NdlbChart c = ok(out);
                if (c != null && c.getItems() != null && !c.getItems().isEmpty()) {
                    loaded.put(g, c);
                } else if (why.get().isEmpty()) {
                    why.set(NdlbUi.describe(out));
                }
            }
            if (!loaded.isEmpty()) NdlbLandingCache.putCharts(loaded);
            onPage(gen, () -> {
                if (destroyed) return;
                if (loaded.isEmpty()) {
                    // Every chart call failed (bridge down, no route to it): say so with a
                    // tap-to-retry instead of leaving a page that looks like "there are no charts".
                    String reason = why.get();
                    TextView again = actionText(getString(R.string.ndlb_section_unavailable,
                            getString(R.string.ndlb_charts_title),
                            reason.isEmpty() ? getString(R.string.ndlb_discover_no_hits) : reason));
                    again.setTextSize(13f);
                    again.setOnClickListener(v -> {
                        clear();
                        loadFrontPage();
                    });
                    content.addView(again);
                }
                renderChartSections(loaded);
                EXECUTOR.execute(() -> {
                    if (gen != pageGen) return;
                    final NdlbOutcome<NdlbDjSets> setsOut = NdlbApi.INSTANCE.djSets(ctx, 12);
                    final NdlbOutcome<NdlbLatest> latestOut = NdlbApi.INSTANCE.latest(ctx, 18);
                    // Gigs & Festivals rail (owner, 2026-12-21): the next events near the location
                    // picked in Settings → Gigs locations (blank = the gigs service's home). The rail
                    // is a gigs-module surface: the module gate is refreshed (worker form) and no
                    // gigs read is made while the bridge says the module is not ready.
                    final NdlbOutcome<NdlbGigsResponse> gigsOut = NdlbModules.ensureGigsReady(ctx)
                            ? NdlbApi.INSTANCE.gigsEvents(ctx, isoDay(0), isoDay(120), "date",
                            null, null, null, false, 6, 0, NdlbSettings.INSTANCE.gigsLoc(ctx))
                            : null;
                    NdlbLandingCache.putRails(ctx, setsOut, latestOut, gigsOut);
                    onPage(gen, () -> {
                        if (destroyed) return;
                        renderRails(setsOut, latestOut, gigsOut);
                    });
                });
            });
        });
    }

    /** The chart top-5 blocks of the landing (shared by the fresh path and the cached paint). */
    private void renderChartSections(final java.util.LinkedHashMap<String, NdlbChart> loaded) {
        for (java.util.Map.Entry<String, NdlbChart> e : loaded.entrySet()) {
            final String genre = e.getKey();
            NdlbChart c = e.getValue();
            LinearLayout head = row(c.getLabel() == null ? genre : c.getLabel(), "",
                    getString(R.string.ndlb_see_all));
            TextView all = actionOf(head);
            if (all != null) all.setOnClickListener(v -> openTopChart(genre));
            content.addView(head);
            int rank = 0;
            for (NdlbChartItem it : c.getItems()) {
                rank++;
                content.addView(chartRow(rank, it));
            }
        }
    }

    /**
     * Paint the whole landing from NdlbLandingCache: charts, the DJ-set rail, New & fresh and the
     * gigs rail (the last one only when it was cached for the same saved location). No network.
     */
    private void paintLandingFromCache() {
        java.util.LinkedHashMap<String, NdlbChart> charts = NdlbLandingCache.charts();
        if (charts != null) renderChartSections(charts);
        renderRails(NdlbLandingCache.setsOut(), NdlbLandingCache.latestOut(),
                NdlbLandingCache.gigsOut(ctx));
    }

    /** The landing page rails, drawn after the charts (see loadFrontPage): DJ sets + New & fresh.
     *  Gigs have their own tab; "Just added to your library" moved to the Downloads tab front. */
    private void renderRails(final NdlbOutcome<NdlbDjSets> setsOut,
                             final NdlbOutcome<NdlbLatest> latestOut,
                             @Nullable final NdlbOutcome<NdlbGigsResponse> gigsOut) {
        // Gigs & Festivals rail: next events near the chosen location; "See all" opens the tab.
        if (gigsOut != null) {
            final NdlbGigsResponse gigs = ok(gigsOut);
            LinearLayout sh = row(getString(R.string.ndlb_gigs_rail_title), "",
                    getString(R.string.ndlb_see_all));
            TextView sa = actionOf(sh);
            if (sa != null) sa.setOnClickListener(v -> openPage(NdlbViews.GIGS));
            content.addView(sh);
            List<NdlbGigEvent> evs = gigs == null ? null : gigs.getEvents();
            if (evs == null || evs.isEmpty()) {
                TextView none = new TextView(ctx);
                String where = gigs != null && gigs.getHome() != null ? nz(gigs.getHome().getLabel()) : "";
                none.setText(getString(R.string.ndlb_gigs_rail_none, where.isEmpty() ? "home" : where));
                none.setTextSize(13f);
                none.setAlpha(0.7f);
                content.addView(none);
            } else {
                int shown = 0;
                for (NdlbGigEvent e : evs) {
                    if (shown++ >= 5) break;
                    content.addView(gigRow(e));
                }
            }
        }
        // DJ sets rail: the library sets (same list the DJ sets page shows in full).
        final NdlbDjSets sets = ok(setsOut);
        if (sets != null && sets.getItems() != null && !sets.getItems().isEmpty()) {
            LinearLayout sh = row(getString(R.string.ndlb_djsets_title), "",
                    getString(R.string.ndlb_see_all));
            TextView sa = actionOf(sh);
            if (sa != null) sa.setOnClickListener(v -> openPage(NdlbViews.DJ_SETS));
            content.addView(sh);
            int shown = 0;
            for (NdlbDjSet d : sets.getItems()) {
                if (shown++ >= 8) break;
                StringBuilder sub = new StringBuilder();
                if (!TextUtils.isEmpty(d.getArtist())) sub.append(d.getArtist());
                if (d.getYear() != null && d.getYear() > 0) {
                    sub.append(sub.length() > 0 ? " · " : "").append(d.getYear());
                }
                if (d.getDurationSec() != null && d.getDurationSec() > 0) {
                    long secs = d.getDurationSec();
                    sub.append(sub.length() > 0 ? " · " : "").append(secs / 3600).append("h")
                            .append(String.format(java.util.Locale.US, "%02d", (secs % 3600) / 60));
                }
                LinearLayout r = row(nz(d.getName()), sub.toString(), null);
                if (!TextUtils.isEmpty(d.getCover())) r.addView(thumb(d.getCover(), 48), 0);
                final String da = nz(d.getArtist());
                final String dn = nz(d.getName());
                r.setOnClickListener(v -> playSong(da, dn));
                content.addView(r);
            }
        }

        // New & fresh: the newest releases the store knows (album rows open the album page).
        final NdlbLatest latest = ok(latestOut);
        if (latest != null && latest.getAlbums() != null && !latest.getAlbums().isEmpty()) {
            // One container so a row removed for a 404 cover can take the whole rail with it when
            // nothing is left under the header (audit ndlb.73 MEDIUM 5).
            final LinearLayout rail = new LinearLayout(ctx);
            rail.setOrientation(LinearLayout.VERTICAL);
            rail.addView(row(getString(R.string.ndlb_latest_title), "", null));
            int rendered = 0;
            for (final NdlbLatestAlbum al : latest.getAlbums()) {
                final String atitle = nz(al.getTitle());
                final String ambid = nz(al.getMbid());
                // An album the store cannot identify (no title, or no real MusicBrainz id: the
                // Deezer-sourced rows carry "dz:…") has no album page to open — hide the row
                // (owner, 2026-12-22: "if album info is missing it shouldnt show"). The cap below
                // counts RENDERED rows: a filtered row used to eat a slot of the 15, so fifteen
                // junk rows at the top could empty the rail (audit ndlb.73 MEDIUM 4).
                if (atitle.isEmpty() || !isMbid(ambid)) continue;
                StringBuilder sub = new StringBuilder();
                if (!TextUtils.isEmpty(al.getArtist())) sub.append(al.getArtist());
                if (!TextUtils.isEmpty(al.getDate())) {
                    sub.append(sub.length() > 0 ? " · " : "").append(al.getDate());
                }
                final LinearLayout r = row(atitle, sub.toString(), null);
                final ImageView cover = thumb(null, 48);
                r.addView(cover, 0);
                // The dl button on the right (owner, 2026-12-22): ask the bridge to grab the album.
                // Only when this session can post at all: the action used to be a dead glyph that
                // silently did nothing without a bridge password (audit ndlb.73 MEDIUM 6).
                if (canPost()) {
                    final TextView act = actionText("");
                    NdlbActions.dlIcon(ctx, act);
                    act.setOnClickListener(v -> requestAlbumAction(ambid, act));
                    r.addView(act);
                }
                final String aartist = nz(al.getArtist());
                r.setOnClickListener(v -> showAlbum(ambid, atitle, aartist));
                // Attach FIRST, then load: the removal only works on an attached row, and an empty
                // cover answers onFail synchronously (audit ndlb.73 MEDIUM 5).
                rail.addView(r);
                NdlbImages.loadOrFail(ctx, cover, al.getCover(), () -> {
                    rail.removeView(r);
                    if (rail.getChildCount() <= 1 && content != null) content.removeView(rail);
                });
                if (++rendered >= 15) break;
            }
            if (rendered > 0) content.addView(rail);
        }

    }

    /** A real MusicBrainz id: the Deezer-sourced rows carry "dz:…" and have no album page. */
    private static boolean isMbid(@Nullable String s) {
        if (s == null) return false;
        String v = s.trim();
        if (v.length() < 32 || v.indexOf(':') >= 0) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (!(c == '-' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    /** The dl glyph on an album row: POST /request; on success the row reads "Requested". */
    private void requestAlbumAction(final String mbid, final TextView act) {
        if (TextUtils.isEmpty(mbid) || !canPost()) return;
        act.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRequestResult> out = NdlbApi.INSTANCE.requestAlbum(ctx, mbid);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbRequestResult r = ok(out);
                if (r != null) {
                    act.setText(getString(R.string.ndlb_requested));
                    act.setTextSize(12f);
                    act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
                    act.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    toast(getString(R.string.ndlb_request_sent,
                            r.getRequested() != null ? r.getRequested() : ""));
                } else {
                    act.setEnabled(true);
                    toast(getString(R.string.ndlb_request_failed, NdlbUi.describe(out)));
                }
            });
        });
    }

    /** The Artists section: name, type · country · disambiguation, face, tap opens the artist. */
    private boolean renderArtists(java.util.List<NdlbArtistHit> artists) {
        header(getString(R.string.ndlb_discover_artists));
        for (NdlbArtistHit a : artists) {
            StringBuilder sub = new StringBuilder();
            if (!TextUtils.isEmpty(a.getType())) sub.append(a.getType());
            if (!TextUtils.isEmpty(a.getCountry())) sub.append(sub.length() > 0 ? " · " : "").append(a.getCountry());
            if (!TextUtils.isEmpty(a.getDisambiguation())) sub.append(sub.length() > 0 ? " · " : "").append(a.getDisambiguation());
            LinearLayout r = row(a.getName(), sub.toString(), null);
            r.addView(thumb(NdlbApi.INSTANCE.artistImageUrl(ctx, a.getMbid() == null ? "" : a.getMbid()), 52), 0);
            r.setOnClickListener(v -> showArtist(a));
            content.addView(r);
        }
        return true;
    }

    /** Every non-action TextView under a row, at any depth.

     * The first version of the tap targets walked `row.getChildCount()`, but `row()` nests the title
     * and the subtitle inside a child LinearLayout, so `child instanceof TextView` was false for
     * every one of them and the listeners were never attached (cassandra, 2026-12-19: the artist
     * name was unreachable for a third time). Walk the tree instead.
     */
    private static void collectText(View v, java.util.List<TextView> out) {
        if (v instanceof TextView) {
            if (!"action".equals(v.getTag())) out.add((TextView) v);
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectText(g.getChildAt(i), out);
        }
    }

    /** A search-result track: title/artist/album, Preview, Fetch (or Play when it is in the library). */
    private LinearLayout trackRow(final NdlbChartItem it) {
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        String sub = artist + (it.getAlbum() == null || it.getAlbum().isEmpty() ? "" : " · " + it.getAlbum());
        LinearLayout r = row(title, sub, null);
        r.addView(thumb(it.getCover(), 48), 0);
        if (!TextUtils.isEmpty(it.getPreview()) || !TextUtils.isEmpty(it.getDeezerId())) {
            TextView pv = previewAction();  // grey play glyph beside the download / gold play
            pv.setOnClickListener(v -> previewChartItem(it, pv));
            r.addView(pv);
        }
        TextView act = dlAction();
        r.addView(act);
        boolean inLib = Boolean.TRUE.equals(it.getOwned()) || isFetched(artist, title);
        final double wantSec = secsOf(it.getDurationMs());
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) {
            act.setVisibility(View.GONE);
        } else if (inLib) {
            bindPlayable(r, act, artist, title);
            // the 3-dot track menu sits right of the golden play on every in-library row
            r.addView(NdlbActions.menuButton(ctx, it.getSongId(), artist, title));
        } else if (attachFetch(artist, title, act, r, wantSec)) {
            // a fetch for this track is already in flight: the row shows its live status
        } else if (canPost()) {
            act.setOnClickListener(v -> fetchTrack(artist, title, act, r, wantSec));
        } else {
            act.setAlpha(0.4f);
            act.setEnabled(false);
        }
        // The artist name on a hit row opens that artist (resolve by name: /search), the title
        // plays when it is in the library — "not clickable" was the oldest complaint.
        java.util.List<TextView> texts = new java.util.ArrayList<>();
        collectText(r, texts);
        for (final TextView tv : texts) {
            String label = tv.getText() == null ? "" : tv.getText().toString();
            if (label.equals(title)) {
                tv.setOnClickListener(v -> { if (inLib) playSong(artist, title); });
            } else if (!TextUtils.isEmpty(artist) && label.startsWith(artist)) {
                tv.setOnClickListener(v -> openArtistByName(artist));
            }
        }
        return r;
    }

    /** Look an artist up by name (MB artist search) and open the first real hit. */
    private void openArtistByName(final String artistName) {
        if (TextUtils.isEmpty(artistName)) return;
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbSearchResult> out = NdlbApi.INSTANCE.searchArtists(ctx, artistName, 5);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbSearchResult r = ok(out);
                if (r == null) {
                    // A failed lookup (MusicBrainz 503 through the bridge, live 2026-12-20 05:48) is
                    // not "no such artist": say what happened so the next tap is not a mystery.
                    toast(getString(R.string.ndlb_lookup_failed, NdlbUi.describe(out)));
                    return;
                }
                if (r.getArtists() == null || r.getArtists().isEmpty()) {
                    toast(getString(R.string.ndlb_discover_no_hits));
                    return;
                }
                // MusicBrainz returns near-hits first too, so take the artist whose name really is
                // the one tapped; the top hit stays as the fallback here because the row was one
                // track's credit string and the user asked to see that artist.
                NdlbArtistHit best = NdlbText.exactArtist(r.getArtists(), artistName);
                showArtist(best != null ? best : r.getArtists().get(0));
            });
        });
    }

    /** One chart row: rank + title + artist, cover thumb, Preview, Fetch. */
    private LinearLayout chartRow(int rank, final NdlbChartItem it) {
        String sub = (it.getArtist() == null ? "" : it.getArtist()) +
                (it.getAlbum() == null || it.getAlbum().isEmpty() ? "" : " · " + it.getAlbum());
        LinearLayout r = row(rank + ". " + (it.getTitle() == null ? "" : it.getTitle()), sub, null);
        r.addView(thumb(it.getCover(), 48), 0);
        if (!TextUtils.isEmpty(it.getPreview()) || !TextUtils.isEmpty(it.getDeezerId())) {
            TextView pv = previewAction();  // grey play glyph beside the download / gold play
            pv.setOnClickListener(v -> previewChartItem(it, pv));
            r.addView(pv);
        }
        TextView act = dlAction();
        r.addView(act);
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        // /charts stamps `owned` on every row (live: For An Angel (PvD's E-Werk Club Mix) owned=true,
        // songId set). Chart rows used to read only the local fetched-prefs, so a track already in
        // the library offered Fetch — and tapping it sent tracklane hunting for a song on the disk.
        final boolean inLib = Boolean.TRUE.equals(it.getOwned()) || isFetched(artist, title);
        final double wantSec = secsOf(it.getDurationMs());
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) {
            act.setVisibility(View.GONE);
        } else if (inLib) {
            bindPlayable(r, act, artist, title);
            // the 3-dot track menu sits right of the golden play on every in-library row
            r.addView(NdlbActions.menuButton(ctx, it.getSongId(), artist, title));
        } else if (attachFetch(artist, title, act, r, wantSec)) {
            // a fetch for this track is already in flight: the row shows its live status
        } else if (canPost()) {
            act.setOnClickListener(v -> fetchTrack(artist, title, act, r, wantSec));
        } else {
            act.setAlpha(0.4f);
            act.setEnabled(false);
        }
        // Position, not label text: chartRow prints the title as "N. Title", so the old
        // `label.equals(title)` match could never fire (cassandra, audit of ndlb.21).
        java.util.List<TextView> texts = new java.util.ArrayList<>();
        collectText(r, texts);
        if (!texts.isEmpty()) {
            final TextView titleView = texts.get(0);
            titleView.setOnClickListener(v -> {
                if (inLib) playSong(artist, title);
                else if (canPost()) fetchTrack(artist, title, act, r, wantSec);
            });
        }
        if (texts.size() > 1 && !TextUtils.isEmpty(artist)) {
            final TextView subView = texts.get(1);
            subView.setOnClickListener(v -> openArtistByName(artist));
        }
        return r;
    }

    /* ---------- search -> artist detail ---------- */

    private TextView actionText(String label) {
        TextView t = new TextView(ctx);
        t.setTag("action");
        t.setText(label);
        t.setTextSize(14f);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(accent());
        t.setPadding(dp(10), dp(6), dp(6), dp(6));
        return t;
    }

    private static final int NEUTRAL_INK = NdlbActions.NEUTRAL_INK;

    /** Round golden play button — the shared helper (Downloads and the Remixes dialog use it too). */
    private void paintGoldPlay(final TextView act) {
        NdlbActions.goldPlay(ctx, act);
    }

    /** The Fetch action as a small grey download icon instead of the word. */
    private TextView dlAction() {
        TextView t = actionText("");
        NdlbActions.dlIcon(ctx, t);
        return t;
    }

    /** Back to the download icon (fetch failed, timed out or the job vanished). */
    private void resetFetchAction(final TextView act) {
        NdlbActions.resetDl(ctx, act);
    }

    private TextView header(String text) {
        TextView h = new TextView(ctx);
        h.setText(text);
        h.setTextSize(16f);
        h.setTypeface(h.getTypeface(), Typeface.BOLD);
        h.setPadding(0, dp(14), 0, dp(4));
        content.addView(h);
        return h;
    }

    private void clear() {
        pageGen++;
        similarRail = null;   // the page wipe removes it; do not hold a detached box
        // Abort reads that were for this page (a hanging bridge GET would otherwise hold a pool
        // thread and queue the next page behind it); POSTs and job polls are not cancelled.
        NdlbApi.cancelPageReads();
        // A page wipe must also kill a preview that is still preparing/playing, or the prepare
        // completes into start() with no Stop control left on screen (cassandra N1, 2026-12-19).
        stopPreview();
        // ...and it must cancel a type-ahead search that is still debouncing: it fires 400 ms
        // later and its reply calls clear() + draws, wiping a chart or an album that was opened
        // in the meantime (showArtist did this by hand; the chip tap and the album page did not).
        if (typeSearch != null) {
            MAIN.removeCallbacks(typeSearch);
            typeSearch = null;
        }
        pendingTypeFetch = "";
        libSetBody = null;
        // The gigs search box debounce would otherwise fire into a page that is gone (inside an
        // opened event it changed gigsQuery and refetched the list behind the detail).
        if (gigsSearchRun != null && scrollView != null) scrollView.removeCallbacks(gigsSearchRun);
        content.removeAllViews();
    }

    private static double secsOf(@Nullable Integer ms) {
        return ms == null || ms <= 0 ? 0.0 : ms / 1000.0;
    }

    /** A landed-track notice that PLAYS the track when tapped (a Toast can't be tapped).

     * Owner, 2026-12-19: "The popup info on the bottom of screen is not clickable so it would
     * start playing the fetched media."
     */
    private void toastPlayable(String msg, final Runnable play) {
        try {
            View anchor = getView();
            if (anchor == null) { toast(msg); return; }
            com.google.android.material.snackbar.Snackbar sb =
                    com.google.android.material.snackbar.Snackbar.make(anchor, msg, 6000);
            sb.setAction(getString(R.string.ndlb_play), v -> { if (play != null) play.run(); });
            sb.show();
        } catch (Throwable t) {
            toast(msg);
        }
    }

    private void toast(String msg) {
        if (ctx != null) Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    private LinearLayout row(String title, String sub, @Nullable String right) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(ctx);
        t.setText(title == null ? "" : title);
        t.setTextSize(15f);
        t.setMaxLines(2);
        text.addView(t);
        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(ctx);
            s.setText(sub);
            s.setTextSize(12f);
            s.setAlpha(0.7f);
            text.addView(s);
        }
        r.addView(text);
        if (right != null) {
            TextView a = actionText(right);
            a.setTag("action");
            r.addView(a);
        }
        return r;
    }

    private TextView actionOf(LinearLayout row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (v instanceof TextView && "action".equals(v.getTag())) return (TextView) v;
        }
        return null;
    }

    private void runSearch() {
        runSearch(query.getText().toString().trim(), false);
    }

    private String pendingTypeFetch = "";

    private void runSearch(final String q, final boolean auto) {
        if (q.isEmpty()) return;
        if (!auto) {
            clear();
            header(getString(R.string.ndlb_discover_searching));
        }
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbSearchResult> out = NdlbApi.INSTANCE.searchArtists(ctx, q, 10);
            final NdlbOutcome<NdlbTrackSearch> tracks = NdlbApi.INSTANCE.searchTracks(ctx, q, 20);
            onPage(gen, () -> {
                if (destroyed) return;
                if (auto && !q.equals(pendingTypeFetch)) return; // a newer keystroke won
                clear();
                NdlbSearchResult res = ok(out);
                NdlbTrackSearch hits = ok(tracks);

                // Order matters: "cosmic gate" used to put 12 Deezer rows ("Cosmic Dancer" by T.
                // Rex, "Cosmic Dance" by Us3 …) on screen and push the artist the owner actually
                // typed below the fold. So: an ARTIST whose name the query matches goes first, and
                // the track list is sorted so rows whose artist matches the query come first
                // (owner, 2026-12-19: "it lists james franco first").
                boolean artistMatchesQuery = false;
                java.util.List<NdlbArtistHit> artists = new java.util.ArrayList<>();
                if (res != null && res.getArtists() != null) artists.addAll(res.getArtists());
                java.util.List<NdlbChartItem> items = new java.util.ArrayList<>();
                if (hits != null && hits.getItems() != null) items.addAll(hits.getItems());
                final String nq = NdlbText.norm(q);
                if (!artists.isEmpty() && NdlbText.norm(artists.get(0).getName()).contains(nq)) artistMatchesQuery = true;
                java.util.Collections.sort(items, (a, b) -> Boolean.compare(
                        !nameMatches(nq, a.getArtist()), !nameMatches(nq, b.getArtist())));

                boolean any = false;
                if (!artists.isEmpty() && artistMatchesQuery) {
                    any = renderArtists(artists);
                }
                if (!items.isEmpty()) {
                    header(getString(R.string.ndlb_discover_tracks));
                    int n = 0;
                    for (NdlbChartItem it : items) {
                        n++;
                        content.addView(trackRow(it));
                        if (n >= 20) break;
                    }
                    any = true;
                }
                if (!artists.isEmpty() && !artistMatchesQuery) {
                    any = renderArtists(artists);
                }
                if (!any) {
                    // MusicBrainz answers 502 when it is rate-limiting. Say so in words, with a
                    // tap-to-retry, instead of printing "HTTP 502" (owner, 2026-12-19).
                    if (res == null && !NdlbUi.describe(out).isEmpty()) {
                        TextView again = actionText(getString(R.string.ndlb_search_unavailable));
                        again.setTextSize(13f);
                        again.setOnClickListener(v -> runSearch(q, false));
                        content.addView(again);
                    } else {
                        header(getString(R.string.ndlb_discover_no_hits));
                    }
                }
            });
        });
    }

    /** Set by the partial/unavailable notice taps only: forces the next /artist past the cache. */
    private boolean forceArtistRefresh;

    private void showArtist(NdlbArtistHit hit) {
        // A keystroke that is still debouncing would fire after this page opens and clear it.
        if (typeSearch != null) MAIN.removeCallbacks(typeSearch);
        pendingTypeFetch = "";
        final String mbid = hit.getMbid();
        final String name = hit.getName() == null ? "" : hit.getName();
        if (TextUtils.isEmpty(mbid)) return;
        lastArtist = hit;
        clear();
        discoverDeep = true;
        refreshChrome();
        header(name);
        // Each block renders the moment its own call answers: a slow or hung /mixes (yt-dlp) must
        // not hold the albums and top songs hostage for a 150 s read timeout (cassandra, 2026-12-19).
        final boolean refreshNow = forceArtistRefresh;
        forceArtistRefresh = false;
        final int gen = pageGen;
        // Cache-first for the artist page of the artist that is playing: NdlbPrefetch warmed the
        // discography and the top songs five seconds after the track settled (owner, 2026-12-22).
        // The refresh flag (a tap on the partial/unavailable notice) always goes to the bridge.
        final NdlbOutcome<NdlbArtistInfo> cachedArt = refreshNow ? null : NdlbArtistCache.info(mbid);
        if (cachedArt != null) {
            renderAlbums(mbid, name, cachedArt);
        } else {
            EXECUTOR.execute(() -> {
                // Cache-first on a normal open (the bridge holds the discography for days); only a
                // tap on the partial/unavailable notice forces a refresh, because that cached
                // answer is exactly what we are trying to replace (cassandra, .21 and .22 audits).
                final NdlbOutcome<NdlbArtistInfo> artOut = NdlbApi.INSTANCE.artistInfo(ctx, mbid, refreshNow);
                if (artOut != null) NdlbArtistCache.putInfo(mbid, artOut);
                onPage(gen, () -> {
                    if (destroyed) return;
                    renderAlbums(mbid, name, artOut);
                });
            });
        }
        final NdlbOutcome<NdlbTopSongs> cachedTop = refreshNow ? null : NdlbArtistCache.topSongs(mbid, 20);
        if (cachedTop != null) {
            renderSongs(name, cachedTop);
        } else {
            EXECUTOR.execute(() -> {
                final NdlbOutcome<NdlbTopSongs> topOut = NdlbApi.INSTANCE.topSongs(ctx, mbid, name, 20);
                NdlbArtistCache.putTopSongs(mbid, 20, topOut);
                onPage(gen, () -> {
                    if (destroyed) return;
                    if (ok(topOut) == null) {
                        android.util.Log.w(TAG, "top songs failed: " + NdlbUi.describe(topOut));
                    }
                    renderSongs(name, topOut);
                });
            });
        }
        EXECUTOR.execute(() -> {
            // Library mixes: the sets already tagged in Navidrome (vera, 2026-12-19 — a mix is an
            // album under the DJ once ALBUMARTIST is the DJ and the genre says DJ Mix).
            final NdlbOutcome<NdlbLibMixes> libOut = NdlbApi.INSTANCE.libMixes(ctx, name, 15);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbLibMixes lm = ok(libOut);
                if (lm != null && lm.getItems() != null && !lm.getItems().isEmpty()) {
                    renderLibMixes(name, lm.getItems());
                }
            });
        });
        loadArtistMixes(name);
    }

    /**
     * Artist page DJ sets: asks the global source pick (mixSource + the mixed-bag prefs) and
     * renders a compact source chip row above the list so the source can be changed right there.
     */
    private void loadArtistMixes(final String name) {
        final String src = mixSource;
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixes> mixOut = NdlbApi.INSTANCE.mixes(ctx, name, MIX_PAGE, src,
                    "mixed".equals(src) ? mixBagSourcesParam() : "", "mixed".equals(src) ? mixPerSource() : 0);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbMixes mixes = ok(mixOut);
                for (int i = content.getChildCount() - 1; i >= 0; i--) {
                    if (MIX_TAG.equals(content.getChildAt(i).getTag())) content.removeViewAt(i);
                }
                HorizontalScrollView chips = chipRow(mixSourceKeys(), mixSourceLabels(), src, k -> {
                    mixSource = k;
                    NdlbSettings.INSTANCE.setMixSource(ctx, k);
                    loadArtistMixes(name);
                });
                chips.setTag(MIX_TAG);
                content.addView(chips);
                if (mixes == null || mixes.getItems() == null || mixes.getItems().isEmpty()) {
                    String why = NdlbUi.describe(mixOut);
                    TextView t = new TextView(ctx);
                    t.setText(why.isEmpty() ? getString(R.string.ndlb_discover_no_hits)
                            : getString(R.string.ndlb_section_unavailable,
                                    getString(R.string.ndlb_mixes), why));
                    t.setTextSize(13f);
                    t.setAlpha(0.8f);
                    t.setTag(MIX_TAG);
                    content.addView(t);
                    return;
                }
                renderMixes(name, mixes.getItems(), MIX_PAGE, mixes.getTotal(), src);
            });
        });
    }

    private void renderAlbums(final String mbid, final String name, NdlbOutcome<NdlbArtistInfo> artOut) {
        NdlbArtistInfo info = ok(artOut);
        if (info != null && Boolean.TRUE.equals(info.getDiscographyError())) {
            // 200 + partial discography is NOT "no albums" (the rule a prior audit forced into
            // NdlbSection; the new screen had dropped it).
            TextView partial = actionText(getString(R.string.ndlb_discover_partial));
            partial.setOnClickListener(v -> {
                forceArtistRefresh = true;
                showArtist(new NdlbArtistHit(name, mbid, null, null, null, null, null));
            });
            content.addView(partial);
        }
        if (info == null) {
            // Retryable, per the contract: a 502 from /artist is MusicBrainz, not "no albums".
            TextView note = actionText(NdlbUi.describe(artOut).isEmpty()
                    ? getString(R.string.ndlb_discover_partial)
                    : getString(R.string.ndlb_discover_unavailable));
            note.setOnClickListener(v -> {
                forceArtistRefresh = true;
                showArtist(new NdlbArtistHit(name, mbid, null, null, null, null, null));
            });
            content.addView(note);
        } else if (info.getDiscography() != null) {
            final List<NdlbDiscoAlbum> albums = info.getDiscography();
            if (albums.isEmpty()) {
                content.addView(actionText(getString(R.string.ndlb_discover_no_hits)));
                header("");
            }
            LinearLayout head = canPost()
                    ? row(getString(R.string.ndlb_discover_albums), "", getString(R.string.ndlb_request_all))
                    : row(getString(R.string.ndlb_discover_albums), "", null);
            TextView all = actionOf(head);
            if (all != null && canPost()) all.setOnClickListener(v -> requestAll(mbid, all));
            content.addView(head);
            if (info.getDiscographySource() != null && !"musicbrainz".equalsIgnoreCase(info.getDiscographySource())) {
                TextView src = actionText(getString(R.string.ndlb_discography_from, info.getDiscographySource()));
                src.setTextSize(11f);
                src.setAlpha(0.6f);
                src.setClickable(false);
                content.addView(src);
            }
            int shown = 0;
            for (NdlbDiscoAlbum a : albums) {
                // Rows from the Deezer fallback carry no MusicBrainz release-group id, so they
                // cannot be Requested. Show them anyway (a read-only album list beats an empty
                // page) and say where the list came from.
                boolean requestable = !TextUtils.isEmpty(a.getMbid());
                boolean owned = Boolean.TRUE.equals(a.getOwned());
                LinearLayout r = row(a.getTitle(), a.getYear() == null ? "" : a.getYear(),
                        owned ? getString(R.string.ndlb_in_library)
                              : (requestable ? getString(R.string.ndlb_request) : null));
                TextView act = actionOf(r);
                if (act != null && !owned && requestable && canPost()) {
                    act.setOnClickListener(v -> requestAlbum(a.getMbid(), act));
                } else if (act != null && !owned) {
                    act.setAlpha(0.4f);
                    act.setEnabled(false);
                } else if (owned && act != null) {
                    act.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    act.setEnabled(false);
                }
                r.addView(thumb(a.getCover(), 48), 0);
                if (requestable) {
                    // A Deezer-fallback row has no release-group id: nothing to open, so it is not a
                    // tap target at all (a dead tap reads as a broken app).
                    r.setOnClickListener(v -> showAlbum(a.getMbid(), a.getTitle(), name));
                }
                content.addView(r);
                shown++;
            }
            if (shown == 0) {
                TextView n = new TextView(ctx);
                n.setText(getString(R.string.ndlb_discover_all_owned));
                n.setAlpha(0.7f);
                n.setPadding(0, dp(6), 0, dp(6));
                content.addView(n);
            }
        }

    }

    private void renderSongs(final String name, NdlbOutcome<NdlbTopSongs> topOut) {
        NdlbTopSongs top = ok(topOut);
        if (top == null) {
            // Say it instead of rendering nothing — and make it tap-to-retry: a dead bridge (or
            // MusicBrainz) is not the same answer as "this artist has no top songs", and the raw
            // transport text ("HTTP 502", "SocketTimeoutException") never goes on screen.
            String why = NdlbUi.describe(topOut);
            TextView note = actionText(getString(R.string.ndlb_section_unavailable,
                    getString(R.string.ndlb_top_songs),
                    why.isEmpty() ? getString(R.string.ndlb_discover_no_hits) : why));
            note.setTextSize(13f);
            note.setOnClickListener(v -> { if (lastArtist != null) showArtist(lastArtist); });
            content.addView(note);
            return;
        }
        if (top.getSongs() != null && !top.getSongs().isEmpty()) {
            header(getString(R.string.ndlb_top_songs));
            for (final NdlbTopSong s : top.getSongs()) {
                final String st = s.getTitle() == null ? "" : s.getTitle();
                LinearLayout r = row(st, s.getAlbum(), null);
                if (!TextUtils.isEmpty(s.getPreview()) || !TextUtils.isEmpty(s.getDeezerId())) {
                    // /top-songs carries deezerId + the signed preview: the same grey play glyph as
                    // the charts and search rows (owner, 2026-12-21: preview must actually show).
                    TextView pv = previewAction();
                    pv.setOnClickListener(v ->
                            previewer.previewDeezer(ctx, s.getDeezerId(), s.getPreview(), pv));
                    r.addView(pv);
                }
                TextView act = dlAction();
                r.addView(act);
                final boolean owned = Boolean.TRUE.equals(s.getOwned()) || isFetched(name, st);
                final double wantSec = secsOf(s.getDurationMs());
                if (owned) {
                    bindPlayable(r, act, name, st);
                    r.addView(NdlbActions.menuButton(ctx, s.getSongId(), name, st));
                } else if (attachFetch(name, st, act, r, wantSec)) {
                    // in flight: the row shows the lane's live status
                } else if (canPost()) {
                    act.setOnClickListener(v -> fetchTrack(name, st, act, r, wantSec));
                } else {
                    act.setAlpha(0.4f);
                    act.setEnabled(false);
                }
                // The song NAME and the ALBUM are tap targets too (owner, twice).
                java.util.List<TextView> texts = new java.util.ArrayList<>();
                collectText(r, texts);
                if (!texts.isEmpty()) {
                    final TextView titleView = texts.get(0);
                    titleView.setOnClickListener(v -> {
                        if (isFetched(name, st) || Boolean.TRUE.equals(s.getOwned())) playSong(name, st);
                        else if (canPost()) fetchTrack(name, st, act, r, wantSec);
                    });
                }
                if (texts.size() > 1) {
                    final TextView albumView = texts.get(1);
                    albumView.setOnClickListener(v -> { if (lastArtist != null) showArtist(lastArtist); });
                }
                content.addView(r);
            }
        }
    }

    private void requestAlbum(final String albumMbid, final TextView action) {
        action.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRequestResult> out = NdlbApi.INSTANCE.requestAlbum(ctx, albumMbid);
            onPage(gen, () -> {
                if (destroyed) return;
                if (out instanceof NdlbOutcome.Ok) {
                    action.setText(getString(R.string.ndlb_requested));
                    action.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    NdlbRequestResult r = ok(out);
                    toast(getString(R.string.ndlb_request_sent,
                            r != null && r.getRequested() != null ? r.getRequested() : ""));
                } else {
                    action.setEnabled(true);
                    toast(getString(R.string.ndlb_request_failed, NdlbUi.describe(out)));
                }
            });
        });
    }

    private void requestAll(final String mbid, final TextView action) {
        action.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbArtistRequestResult> out = NdlbApi.INSTANCE.requestArtist(ctx, mbid);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbArtistRequestResult r = ok(out);
                if (r != null) {
                    int n = r.getCount() != null ? r.getCount()
                            : (r.getRequested() == null ? 0 : r.getRequested().size());
                    int failed = r.getFailed() == null ? 0 : r.getFailed().size();
                    toast(failed > 0 ? getString(R.string.ndlb_grab_all_partial, n, failed)
                            : getString(R.string.ndlb_grab_all_done, n));
                    action.setText(failed > 0 ? getString(R.string.ndlb_grab_all_partial, n, failed)
                            : getString(R.string.ndlb_requested));
                    action.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                } else {
                    action.setEnabled(true);
                    toast(getString(R.string.ndlb_request_failed, NdlbUi.describe(out)));
                }
            });
        });
    }

    /* ---------- charts ---------- */

    /** 6.5: album detail from `GET /release-group?mbid=` — cover, facts, Request, per-track Fetch. */
    private void showAlbum(final String albMbid, @Nullable final String title, final String artistName) {
        showAlbum(albMbid, title, artistName, 0);
    }

    private void showAlbum(final String albMbid, @Nullable final String title, final String artistName,
                           final int attempt) {
        if (TextUtils.isEmpty(albMbid)) return;
        stopPreview();
        clear();
        discoverDeep = true;
        refreshChrome();
        TextView back = actionText(getString(R.string.ndlb_back));
        // Back always works: to the artist page when this album was opened from one, otherwise to
        // the Discover landing. It had NO listener when lastArtist was null (an album opened from
        // the landing's New & fresh rail), so the button did nothing at all (owner, 2026-12-22:
        // "back button doesnt work on up pic3").
        back.setOnClickListener(v -> {
            if (lastArtist != null) showArtist(lastArtist);
            else backToLanding();
        });
        content.addView(back);
        header(title == null ? "" : title);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbReleaseGroup> out = NdlbApi.INSTANCE.releaseGroup(ctx, albMbid);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbReleaseGroup rg = ok(out);
                if (rg == null || rg.getAlbum() == null) {
                    String why = NdlbUi.describe(out);
                    TextView note = actionText(getString(R.string.ndlb_section_unavailable,
                            title == null || title.isEmpty() ? getString(R.string.ndlb_tracklist) : title,
                            why.isEmpty() ? getString(R.string.ndlb_discover_no_hits) : why));
                    note.setOnClickListener(v -> showAlbum(albMbid, title, artistName));
                    content.addView(note);
                    return;
                }
                NdlbRGAlbum a = rg.getAlbum();
                // A COLD MusicBrainz answer is not an album with nothing in it: the bridge answers
                // {partial:true, pending:true} while it warms the release group, and drawing that
                // as the album page produced the owner's "Album · 0 tracks" picture (2026-12-22).
                // `pending` is the signal — a warm but trackless release group (partial only) is a
                // real answer and must draw as one, or the page would sit on "still fetching".
                if (Boolean.TRUE.equals(rg.getPending())) {
                    TextView wait = actionText(getString(R.string.ndlb_pending));
                    wait.setTextSize(13f);
                    wait.setOnClickListener(v -> showAlbum(albMbid, title, artistName, attempt + 1));
                    content.addView(wait);
                    final int pendingGen = pageGen;
                    if (attempt < 4) {
                        MAIN.postDelayed(() -> {
                            // the page may have moved on (Back to the landing) in the meantime
                            if (!destroyed && pendingGen == pageGen) {
                                showAlbum(albMbid, title, artistName, attempt + 1);
                            }
                        }, 1200L * (attempt + 1));
                    }
                    return;
                }
                // A release group MusicBrainz really knows nothing about (no title, no year, no
                // label, no tracks): no empty album page with a Request button for an album we
                // know nothing about (owner, 2026-12-22: "if album info is missing it shouldnt show").
                boolean noInfo = TextUtils.isEmpty(nz(a.getTitle()))
                        && TextUtils.isEmpty(nz(a.getYear()))
                        && TextUtils.isEmpty(nz(a.getLabel()))
                        && (a.getTracks() == null || a.getTracks().isEmpty())
                        && (a.getTrackCount() == null || a.getTrackCount() == 0);
                if (noInfo) {
                    TextView note = new TextView(ctx);
                    note.setText(getString(R.string.ndlb_album_no_info,
                            TextUtils.isEmpty(nz(title)) ? albMbid : title));
                    note.setTextSize(13f);
                    note.setAlpha(0.75f);
                    note.setPadding(0, dp(8), 0, dp(8));
                    content.addView(note);
                    return;
                }
                content.addView(thumb(a.getCover(), 120));
                StringBuilder meta = new StringBuilder();
                if (!TextUtils.isEmpty(a.getYear())) meta.append(a.getYear());
                if (!TextUtils.isEmpty(a.getType())) meta.append(meta.length() > 0 ? " · " : "").append(a.getType());
                if (!TextUtils.isEmpty(a.getLabel())) meta.append(meta.length() > 0 ? " · " : "").append(a.getLabel());
                if (a.getTrackCount() != null) {
                    meta.append(meta.length() > 0 ? " · " : "").append(a.getTrackCount()).append(" tracks");
                }
                TextView m = new TextView(ctx);
                m.setText(meta.toString());
                m.setTextSize(13f);
                m.setAlpha(0.75f);
                m.setPadding(0, dp(4), 0, dp(4));
                content.addView(m);

                boolean owned = Boolean.TRUE.equals(rg.getOwned()) || Boolean.TRUE.equals(a.getOwned());
                LinearLayout req = row("", "", owned ? getString(R.string.ndlb_in_library)
                                                     : getString(R.string.ndlb_request));
                TextView reqAct = actionOf(req);
                if (reqAct != null && !owned && canPost()) {
                    reqAct.setOnClickListener(v -> requestAlbum(albMbid, reqAct));
                } else if (reqAct != null) {
                    reqAct.setEnabled(false);
                    reqAct.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                }
                content.addView(req);

                if (a.getTracks() != null && !a.getTracks().isEmpty()) {
                    header(getString(R.string.ndlb_tracklist));
                    for (NdlbRGTrack t : a.getTracks()) {
                        String num = t.getPosition() == null ? "" : t.getPosition() + ". ";
                        String len = t.getLengthMs() == null ? ""
                                : String.format("%d:%02d", t.getLengthMs() / 60000, (t.getLengthMs() / 1000) % 60);
                        LinearLayout r = row(num + (t.getTitle() == null ? "" : t.getTitle()), len, null);
                        final String tt = t.getTitle() == null ? "" : t.getTitle();
                        TextView act = dlAction();
                        r.addView(act);
                        final double wantSec = secsOf(t.getLengthMs());
                        if (Boolean.TRUE.equals(t.getOwned()) || isFetched(artistName, tt)) {
                            paintGoldPlay(act);
                            act.setOnClickListener(v -> playSong(artistName, tt));
                            r.addView(NdlbActions.menuButton(ctx, t.getSongId(), artistName, tt));
                        } else if (attachFetch(artistName, tt, act, r, wantSec)) {
                            // in flight: the row shows the lane's live status
                        } else if (canPost()) {
                            act.setOnClickListener(v -> fetchTrack(artistName, tt, act, r, wantSec));
                        } else {
                            act.setAlpha(0.4f);
                            act.setEnabled(false);
                        }
                        if (Boolean.TRUE.equals(t.getOwned()) || isFetched(artistName, tt)) {
                            r.setOnClickListener(v -> playSong(artistName, tt));
                        }
                        content.addView(r);
                    }
                }
            });
        });
    }

    /* ---------- mixes (browse only: the mixlane has search, no fetch route yet) ---------- */

    private static final int MIX_PAGE = 12;  // first page
    private static final int MIX_MORE = 25;  // mixlane caps at 25
    /** Tag on every view of the mixes section, so "Show more" can replace just that section. */
    private static final String MIX_TAG = "ndlb_mixes";
    /**
     * Mix sources: the bridge's own engine list (GET /mix-engines) + the client-side "mixed" bag
     * (top N per engine, fused). The list is fetched once per run; MIX_ENGINES_FALLBACK mirrors
     * the contract so the chips work before that call answers. The pick and the mixed-bag
     * settings are persisted (NdlbSettings ndlb_mix_source / ndlb_mix_bag / ndlb_mix_persource).
     */
    private static final String[] MIX_ENGINES_FALLBACK = {"youtube", "mixcloud", "soundcloud",
            "podcast", "itunes", "hearthis", "nts", "house-mixes"};
    private static final String[] MIX_LABEL_IDS = {"youtube", "mixcloud", "soundcloud", "podcast",
            "itunes", "hearthis", "nts", "house-mixes", "mixed"};
    private static final String[] MIX_LABEL_TEXT = {"YouTube", "Mixcloud", "SoundCloud",
            "Podcast RSS", "Apple Podcasts", "hearthis.at", "NTS Radio", "House-Mixes", "Mixed bag"};
    private static final String[] MIX_BAG_TOPS = {"2", "4", "6", "8"};
    /** null until /mix-engines answered (then the bridge's list; fallback after a failure). */
    private static volatile String[] mixEngineIds;
    private static String mixSource = "youtube";

    private static String mixSourceLabel(String id) {
        if (id == null) return "";
        for (int i = 0; i < MIX_LABEL_IDS.length; i++) {
            if (MIX_LABEL_IDS[i].equals(id)) return MIX_LABEL_TEXT[i];
        }
        return id;
    }

    private static String[] currentMixEngines() {
        String[] ids = mixEngineIds;
        return ids != null && ids.length > 0 ? ids : MIX_ENGINES_FALLBACK;
    }

    /** Chip keys: the bridge's engines + "mixed". */
    private static String[] mixSourceKeys() {
        String[] eng = currentMixEngines();
        String[] out = new String[eng.length + 1];
        System.arraycopy(eng, 0, out, 0, eng.length);
        out[eng.length] = "mixed";
        return out;
    }

    private static String[] mixSourceLabels() {
        String[] keys = mixSourceKeys();
        String[] out = new String[keys.length];
        for (int i = 0; i < keys.length; i++) out[i] = mixSourceLabel(keys[i]);
        return out;
    }

    /** Engines ticked for the mixed bag; an empty pref means every engine (bridge default). */
    private java.util.List<String> mixBagList() {
        java.util.List<String> all = new java.util.ArrayList<>();
        for (String id : currentMixEngines()) all.add(id);
        String csv = NdlbSettings.INSTANCE.mixBag(ctx);
        if (TextUtils.isEmpty(csv)) return all;
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String part : csv.split(",")) {
            String id = part.trim();
            if (!TextUtils.isEmpty(id) && all.contains(id)) out.add(id);
        }
        return out.isEmpty() ? all : out;
    }

    /** `sources=` for the bridge: the ticked engines, or "" (all) when nothing is stored. */
    private String mixBagSourcesParam() {
        String csv = NdlbSettings.INSTANCE.mixBag(ctx);
        return csv == null ? "" : csv;
    }

    private int mixPerSource() {
        return NdlbSettings.INSTANCE.mixPerSource(ctx);
    }

    /** Small chip restyle shared by the live chip rows (multi-select bag + top-N). */
    private static void stylePick(TextView chip, boolean on) {
        chip.setAlpha(on ? 1f : 0.5f);
        chip.setTypeface(chip.getTypeface(), on ? Typeface.BOLD : Typeface.NORMAL);
    }

    /** One chip row that restyles itself in place on pick (no page re-render). */
    private HorizontalScrollView liveChipRow(final String[] keys, final String[] labels,
                                             final String selected, final OnChip onPick) {
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final java.util.List<TextView> chips = new java.util.ArrayList<>();
        for (int i = 0; i < keys.length; i++) {
            final String key = keys[i];
            final TextView chip = new TextView(ctx);
            chip.setText(labels[i]);
            chip.setTextSize(13f);
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setTextColor(accent());
            stylePick(chip, key.equals(selected));
            chips.add(chip);
            chip.setOnClickListener(v -> {
                for (int j = 0; j < chips.size(); j++) stylePick(chips.get(j), keys[j].equals(key));
                onPick.pick(key);
            });
            row.addView(chip);
        }
        hs.addView(row);
        return hs;
    }

    /** Mixed-bag settings: which engines to tick, and how many rows per engine to ask for. */
    private LinearLayout mixBagPanel() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView lbl = new TextView(ctx);
        lbl.setText(getString(R.string.ndlb_mix_bag_engines));
        lbl.setTextSize(12f);
        lbl.setAlpha(0.7f);
        box.addView(lbl);
        final java.util.List<String> bag = mixBagList();
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (final String id : currentMixEngines()) {
            final TextView chip = new TextView(ctx);
            chip.setText(mixSourceLabel(id));
            chip.setTextSize(13f);
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setTextColor(accent());
            stylePick(chip, bag.contains(id));
            chip.setOnClickListener(v -> {
                if (bag.contains(id)) {
                    if (bag.size() <= 1) {
                        toast(getString(R.string.ndlb_mix_bag_last));
                        return;
                    }
                    bag.remove(id);
                } else {
                    bag.add(id);
                }
                stylePick(chip, bag.contains(id));
                NdlbSettings.INSTANCE.setMixBag(ctx, TextUtils.join(",", bag));
            });
            row.addView(chip);
        }
        hs.addView(row);
        box.addView(hs);
        TextView lbl2 = new TextView(ctx);
        lbl2.setText(getString(R.string.ndlb_mix_bag_top));
        lbl2.setTextSize(12f);
        lbl2.setAlpha(0.7f);
        lbl2.setPadding(0, dp(6), 0, 0);
        box.addView(lbl2);
        int cur = mixPerSource();
        box.addView(liveChipRow(MIX_BAG_TOPS, MIX_BAG_TOPS, String.valueOf(cur > 0 ? cur : 4),
                k -> NdlbSettings.INSTANCE.setMixPerSource(ctx, Integer.parseInt(k))));
        return box;
    }

    private void renderMixes(final String artistName, final List<NdlbMixItem> items, final int requested,
                             @Nullable final Integer total, final String source) {
        String title = getString(R.string.ndlb_mixes)
                + (TextUtils.isEmpty(source) || "youtube".equals(source) ? ""
                : " · " + mixSourceLabel(source));
        TextView h = header(title);
        h.setTag(MIX_TAG);
        // Popular first: the mixlane answers in YouTube relevance order; views are the honest
        // proxy for "best / most popular set" (owner ask, 2026-12-19). Stable sort -> rows without
        // a view count (hearthis/NTS) keep the engine's own relevance order.
        List<NdlbMixItem> sorted = new java.util.ArrayList<>(items);
        java.util.Collections.sort(sorted, (x, y) -> Long.compare(
                y.getViews() == null ? 0L : y.getViews(), x.getViews() == null ? 0L : x.getViews()));
        for (NdlbMixItem m : sorted) {
            StringBuilder sub = new StringBuilder();
            String dateLbl = mixRowDate(m);
            if (!TextUtils.isEmpty(dateLbl)) {
                sub.append(dateLbl);
            }
            if (!TextUtils.isEmpty(m.getChannel())) {
                sub.append(sub.length() > 0 ? " · " : "").append(m.getChannel());
            }
            if (m.getDurationSec() != null && m.getDurationSec() > 0) {
                sub.append(sub.length() > 0 ? " · " : "").append(m.getDurationSec() / 3600).append("h")
                        .append(String.format("%02d", (m.getDurationSec() % 3600) / 60));
            }
            if (m.getViews() != null) {
                sub.append(sub.length() > 0 ? " · " : "").append(compactViews(m.getViews())).append(" views");
            }
            if (!TextUtils.isEmpty(m.getSource()) && !"youtube".equals(m.getSource())) {
                sub.append(sub.length() > 0 ? " · " : "").append(mixSourceLabel(m.getSource()));
            }
            final LinearLayout r = row(m.getTitle(), sub.toString(), null);
            r.setTag(MIX_TAG);
            r.addView(thumb(m.getThumbnail(), 48), 0);
            final String vid = m.getId() == null ? "" : m.getId();
            if (!TextUtils.isEmpty(vid)) {
                // Tap = expand: real upload DATE, views, channel, description + Download. The
                // list payload has no date at all (yt-dlp flat search), so it is fetched per mix.
                r.setOnClickListener(v -> toggleMix(r, vid, m));
            }
            content.addView(r);
        }
        // "Show more" only while the lane can still answer more: the expanded page asks for the
        // lane's cap (25), so the link must not reappear there. A `total` from the bridge (mixed
        // answers, and youtube answers via the musicdb pool) beats the length heuristic.
        boolean hasMore = total != null ? total > items.size() : items.size() >= requested;
        if (hasMore && requested < MIX_MORE) {
            TextView more = actionText(getString(R.string.ndlb_show_more_mixes));
            more.setTextSize(13f);
            more.setTag(MIX_TAG);
            more.setOnClickListener(v -> loadMoreMixes(artistName, more));
            content.addView(more);
        }
    }

    /** DJ sets already in the library: name, year, length; a tap plays the set. */
    private void renderLibMixes(final String artistName, List<NdlbLibMix> items) {
        header(getString(R.string.ndlb_lib_mixes));
        for (final NdlbLibMix m : items) {
            StringBuilder sub = new StringBuilder();
            if (m.getYear() != null && m.getYear() > 0) sub.append(m.getYear());
            if (m.getDurationSec() != null && m.getDurationSec() > 0) {
                long secs = m.getDurationSec();
                sub.append(sub.length() > 0 ? " · " : "").append(secs / 3600).append("h")
                        .append(String.format("%02d", (secs % 3600) / 60));
            }
            sub.append(sub.length() > 0 ? " · " : "").append(getString(R.string.ndlb_in_library));
            final String nm = m.getName() == null ? "" : m.getName();
            LinearLayout r = row(nm, sub.toString(), null);
            r.setOnClickListener(v -> playSong(artistName, nm));
            content.addView(r);
        }
    }

    private void loadMoreMixes(final String artistName, final TextView more) {
        more.setEnabled(false);
        more.setText(getString(R.string.ndlb_discover_searching));
        final int gen = pageGen;
        final String src = mixSource;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixes> out = NdlbApi.INSTANCE.mixes(ctx, artistName, MIX_MORE, src,
                    "mixed".equals(src) ? mixBagSourcesParam() : "", "mixed".equals(src) ? mixPerSource() : 0);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbMixes mixes = ok(out);
                if (mixes == null || mixes.getItems() == null || mixes.getItems().isEmpty()) {
                    String why = NdlbUi.describe(out);
                    more.setText(why.isEmpty()
                            ? getString(R.string.ndlb_discover_no_hits)
                            : getString(R.string.ndlb_section_unavailable,
                                    getString(R.string.ndlb_mixes), why));
                    more.setEnabled(true);
                    return;
                }
                // Replace ONLY the mixes section. `content.removeAllViews()` here wiped the whole
                // artist page (discography, top songs, library mixes) and left a mixes-only screen
                // behind every tap on "Show more mixes".
                for (int i = content.getChildCount() - 1; i >= 0; i--) {
                    if (MIX_TAG.equals(content.getChildAt(i).getTag())) content.removeViewAt(i);
                }
                renderMixes(artistName, mixes.getItems(), MIX_MORE, mixes.getTotal(), src);
            });
        });
    }

    /** Expand or collapse the detail block under a mix row (meta fetched once, then cached). */
    private void toggleMix(final LinearLayout r, final String vid, final NdlbMixItem m) {
        Object tag = r.getTag(R.id.ndlb_player_remixes);
        if (tag instanceof View && ((View) tag).getParent() != null) {
            content.removeView((View) tag);
            r.setTag(R.id.ndlb_player_remixes, null);
            return;
        }
        final LinearLayout box = new LinearLayout(ctx);
        box.setTag(MIX_TAG);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(4), dp(16), dp(10));
        TextView line = actionText(getString(R.string.ndlb_discover_searching));
        line.setTextSize(12f);
        box.addView(line);
        r.setTag(R.id.ndlb_player_remixes, box);
        content.addView(box, content.indexOfChild(r) + 1);
        // hearthis.at / NTS / House-Mixes / podcast rows carry their own date, views and links in
        // the /mixes row, and /mix-meta only knows mixlane ids — no meta call for those.
        if (mixRowSelfDescribing(m)) {
            fillMix(box, line, vid, null, m);
            return;
        }
        NdlbMixMeta cached = MIX_META.get(vid);
        if (cached != null) {
            fillMix(box, line, vid, cached, m);
            return;
        }
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixMeta> out = NdlbApi.INSTANCE.mixMeta(ctx, vid);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbMixMeta meta = ok(out);
                if (meta == null) {
                    line.setText(getString(R.string.ndlb_mix_meta_unavailable));
                    line.setOnClickListener(v -> {
                        // Drop the failed box from the page: emptying it left an empty gap and the
                        // retry inserted a second box under the row (cassandra D5).
                        ViewGroup parent = box.getParent() instanceof ViewGroup ? (ViewGroup) box.getParent() : null;
                        if (parent != null) parent.removeView(box);
                        r.setTag(R.id.ndlb_player_remixes, null);
                        toggleMix(r, vid, m);
                    });
                    return;
                }
                MIX_META.put(vid, meta);
                fillMix(box, line, vid, meta, m);
            });
        });
    }

    private static final java.util.Map<String, NdlbMixMeta> MIX_META = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Rows from the keyless engines already carry what /mix-meta would fetch (uploadDate, views,
     * channel) or a direct audio link; a YouTube row has neither and needs the meta call.
     */
    private static boolean mixRowSelfDescribing(NdlbMixItem m) {
        return m != null && (!TextUtils.isEmpty(m.getUploadDate()) || !TextUtils.isEmpty(m.getCreated())
                || !TextUtils.isEmpty(m.getAudioUrl()));
    }

    /** d.M.yyyy from a row's date fields; '' if none.
     *  `uploadDate` is ISO on the keyless engines and an RFC-822 pubDate on podcast RSS rows;
     *  Mixcloud rows carry epoch seconds in `created` instead. */
    private static String mixRowDate(@Nullable NdlbMixItem m) {
        if (m == null) return "";
        final java.text.SimpleDateFormat out = new java.text.SimpleDateFormat("d.M.yyyy", java.util.Locale.US);
        String raw = m.getUploadDate();
        if (!TextUtils.isEmpty(raw)) {
            if (raw.length() >= 10 && raw.charAt(4) == '-' && raw.charAt(7) == '-') {
                String iso = prettyDate(raw);
                if (!TextUtils.isEmpty(iso) && iso.contains(".")) return iso;
            }
            for (String fmt : new String[]{"EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yy HH:mm:ss Z"}) {
                try {
                    java.util.Date dt = new java.text.SimpleDateFormat(fmt, java.util.Locale.US).parse(raw);
                    if (dt != null) return out.format(dt);
                } catch (Exception ignored) {
                    // try the next format
                }
            }
        }
        String c = m.getCreated();
        if (TextUtils.isEmpty(c)) return "";
        try {
            long secs = Long.parseLong(c.trim());
            return out.format(new java.util.Date(secs * 1000L));
        } catch (Exception e) {
            return "";
        }
    }

    /** Date, views, channel, description, and the Download / Listen actions.
     *  `meta` is null for rows that carry their own detail (see mixRowSelfDescribing). */
    private void fillMix(final LinearLayout box, final TextView line, final String vid,
                         @Nullable final NdlbMixMeta meta, final NdlbMixItem m) {
        String date = meta != null ? prettyDate(meta.getUploadDate()) : mixRowDate(m);
        Long views = meta != null ? meta.getViews() : m.getViews();
        String channel = meta != null ? meta.getChannel() : m.getChannel();
        StringBuilder head = new StringBuilder();
        if (!TextUtils.isEmpty(date)) head.append(date);
        if (views != null && views > 0) {
            head.append(head.length() > 0 ? " · " : "").append(compactViews(views)).append(" views");
        }
        if (!TextUtils.isEmpty(channel)) {
            head.append(head.length() > 0 ? " · " : "").append(channel);
        }
        line.setText(head.toString());
        line.setTextSize(13f);
        line.setOnClickListener(null);
        if (meta != null && !TextUtils.isEmpty(meta.getDescription())) {
            TextView desc = actionText(meta.getDescription());
            desc.setTextSize(11f);
            desc.setClickable(false);
            box.addView(desc);
        }
        // Listen: a direct audio URL (podcast RSS, Apple Podcasts, the NTS SoundCloud mirror)
        if (!TextUtils.isEmpty(m.getAudioUrl())) {
            final TextView listen = actionText(getString(R.string.ndlb_mix_listen));
            listen.setTextSize(13f);
            listen.setOnClickListener(v -> openUrl(m.getAudioUrl()));
            box.addView(listen);
        }
        // Download via mixlane: podcast / Apple rows use `pod:` ids that mixlane cannot fetch, so
        // they only get Listen. Everything else sends its page/stream URL + title (the new engines
        // have no YouTube id for mixlane to resolve).
        String src = m.getSource() == null ? "" : m.getSource();
        if (!"podcast".equals(src) && !"itunes".equals(src)) {
            final TextView dl = actionText(getString(R.string.ndlb_mix_download));
            dl.setTextSize(13f);
            final String dlUrl = !TextUtils.isEmpty(m.getDownloadUrl()) ? m.getDownloadUrl()
                    : (m.getUrl() == null ? "" : m.getUrl());
            dl.setOnClickListener(v -> fetchMix(vid, dlUrl, m.getTitle(), m.getChannel(), dl));
            box.addView(dl);
        }
    }

    private static String prettyDate(@Nullable String iso) {
        if (iso == null || iso.length() < 10) return "";
        // ISO yyyy-MM-dd -> d.M.yyyy, the order the mixes folder already uses
        try {
            String[] p = iso.substring(0, 10).split("-");
            return Integer.parseInt(p[2]) + "." + Integer.parseInt(p[1]) + "." + p[0];
        } catch (Exception e) {
            return iso;
        }
    }

    /** POST /mix-fetch then poll /mix-job until it lands (or fails).
     *  `url` + `title` are the row's own source URL and title: the bridge hands them to mixlane
     *  (needed for hearthis.at / NTS / House-Mixes ids; harmless for a YouTube row). */
    private void fetchMix(final String vid, final String url, final String title,
                          final String artist, final TextView button) {
        button.setEnabled(false);
        button.setText(getString(R.string.ndlb_mix_downloading));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixJob> out = NdlbApi.INSTANCE.mixFetch(ctx, vid, artist, url, title);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbMixJob job = ok(out);
                if (job == null) {
                    button.setEnabled(true);
                    button.setText(getString(R.string.ndlb_mix_download));
                    toast(getString(R.string.ndlb_mix_failed, NdlbUi.describe(out)));
                    return;
                }
                if ("done".equals(job.getStatus())) {
                    button.setText(getString(R.string.ndlb_mix_in_library));
                    toast(getString(R.string.ndlb_mix_landed));
                    return;
                }
                if ("error".equals(job.getStatus())) {
                    button.setEnabled(true);
                    button.setText(getString(R.string.ndlb_mix_download));
                    toast(job.getError() == null ? getString(R.string.ndlb_mix_failed, getString(R.string.ndlb_discover_no_hits)) : job.getError());
                    return;
                }
                pollMix(vid, button, 0);
            });
        });
    }

    private void pollMix(final String vid, final TextView button, final int attempt) {
        if (attempt >= 100) {   // 100 x 3 s: a 2 h set can take minutes
            button.setEnabled(true);
            button.setText(getString(R.string.ndlb_mix_download));
            // Do not leave it silent: the job is usually still running server-side and the set
            // lands in the library on its own.
            toast(getString(R.string.ndlb_mix_slow));
            return;
        }
        // Not onPage: a poll belongs to a job, not to a page generation. A re-render (a Request
        // while the download runs) must not forget the job (cassandra D3).
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixJob> out = NdlbApi.INSTANCE.mixJob(ctx, vid);
            MAIN.post(() -> {
                if (destroyed) return;
                NdlbMixJob job = ok(out);
                if (job != null && "done".equals(job.getStatus())) {
                    button.setText(getString(R.string.ndlb_mix_in_library));
                    toast(getString(R.string.ndlb_mix_landed));
                } else if (job != null && "error".equals(job.getStatus())) {
                    button.setEnabled(true);
                    button.setText(getString(R.string.ndlb_mix_download));
                    toast(job.getError() == null ? getString(R.string.ndlb_mix_failed, job.getStatus()) : job.getError());
                } else {
                    pollMix(vid, button, attempt + 1);
                }
            });
        }), 3000);
    }

    /** Basename of what the lane actually landed (a wrong variant must be visible, not silent). */
    private static String landedName(@Nullable NdlbTrackJob job, String fallback) {
        boolean hasPath = job != null && !TextUtils.isEmpty(job.getPath());
        if (!hasPath) return fallback;
        String p = job.getPath();
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    private static String compactViews(long v) {
        if (v >= 1000000L) return String.format("%.1fM", v / 1000000.0);
        if (v >= 1000L) return (v / 1000) + "k";
        return String.valueOf(v);
    }

    /* ---------- single-track Fetch (POST /track -> poll) ---------- */

    /** Make a row + its action Play: the action, the title and the row itself all play it. */
    private void bindPlayable(final LinearLayout r, final TextView act, final String artist, final String title) {
        paintGoldPlay(act);  // golden ▶ in place of the download icon
        act.setEnabled(true);
        act.setOnClickListener(v -> playSong(artist, title));
        r.setOnClickListener(v -> playSong(artist, title));
    }

    private void fetchTrack(final String artist, final String title, final TextView action) {
        fetchTrack(artist, title, action, null, 0.0);
    }

    private void fetchTrack(final String artist, final String title, final TextView action,
                            @Nullable final LinearLayout row) {
        fetchTrack(artist, title, action, row, 0.0);
    }

    /**
     * Paint a row's action with the LIVE in-flight state of (artist,title) and subscribe the row
     * to it (NdlbFetches owns the POST and the poll). Returns false when nothing is in flight, so
     * the caller draws its normal download icon.
     *
     * This is what makes the state survive a re-render: the row is rebuilt from the registry's
     * status word ("Queued…" / "Searching…" / "Downloading…") instead of a fresh dl icon, and when
     * the track lands the row flips to the golden Play button (owner, 2026-12-22).
     */
    private boolean attachFetch(final String artist, final String title, final TextView act,
                               @Nullable final LinearLayout row, final double wantSec) {
        NdlbFetches.RowWatch w = new NdlbFetches.RowWatch() {
            @Override
            public void status(@Nullable String status) {
                NdlbActions.fetching(ctx, act, status);
            }

            @Override
            public void landed(NdlbTrackJob job) {
                markFetched(artist, title);
                applyPlayable(row, act, artist, title);
            }

            @Override
            public void failed(@Nullable String reason) {
                resetFetchAction(act);
                act.setOnClickListener(v -> fetchTrack(artist, title, act, row, wantSec));
            }
        };
        return NdlbFetches.attach(ctx, act, artist, title, w);
    }

    /** A landed row: the golden Play button, with or without a row container to make clickable. */
    private void applyPlayable(@Nullable final LinearLayout row, final TextView act,
                               final String artist, final String title) {
        if (row != null) {
            bindPlayable(row, act, artist, title);
            // a row that just landed gets its 3-dot menu too (it is a library row now)
            row.addView(NdlbActions.menuButton(ctx, null, artist, title));
            return;
        }
        paintGoldPlay(act);
        act.setEnabled(true);
        act.setOnClickListener(v -> playSong(artist, title));
    }

    private void fetchTrack(final String artist, final String title, final TextView action,
                            @Nullable final LinearLayout row, final double wantSec) {
        // The registry dedupes: a second tap on a track that is already in flight joins the
        // running job instead of POSTing again.
        NdlbFetches.start(ctx, artist, title, wantSec, artist, title);
        attachFetch(artist, title, action, row, wantSec);
    }

    /* ---------- DJ sets page (library sets + weekly shows + search via /mixes) ---------- */

    private void renderDjSets() {
        stopPreview();
        clear();
        page = NdlbViews.DJ_SETS;
        refreshChrome();
        content.addView(row(getString(R.string.ndlb_djsets_title), "", null));
        // Source chips: the bridge's mix engines (GET /mix-engines) + the mixed bag.
        content.addView(chipRow(mixSourceKeys(), mixSourceLabels(), mixSource, k -> {
            mixSource = k;
            NdlbSettings.INSTANCE.setMixSource(ctx, k);
            renderDjSets();
        }));
        if ("mixed".equals(mixSource)) {
            content.addView(mixBagPanel());
        }
        if (mixEngineIds == null) {
            final int engGen = pageGen;
            EXECUTOR.execute(() -> {
                final NdlbOutcome<NdlbMixEngines> out = NdlbApi.INSTANCE.mixEngines(ctx);
                NdlbMixEngines e = ok(out);
                if (e != null && e.getEngines() != null && !e.getEngines().isEmpty()) {
                    mixEngineIds = e.getEngines().toArray(new String[0]);
                    android.util.Log.i(TAG, "mix engines: " + mixEngineIds.length + " from /mix-engines");
                    onPage(engGen, () -> {
                        if (!destroyed && NdlbViews.DJ_SETS.equals(page)) renderDjSets();
                    });
                } else {
                    // no retry loop this run: the fallback list mirrors the contract
                    android.util.Log.w(TAG, "mix engines fallback: " + NdlbUi.describe(out));
                    mixEngineIds = MIX_ENGINES_FALLBACK.clone();
                }
            });
        }

        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText box = new EditText(ctx);
        box.setHint(getString(R.string.ndlb_djsets_hint));
        box.setSingleLine(true);
        if (!TextUtils.isEmpty(mixQuery)) {
            box.setText(mixQuery);
            box.setSelection(box.getText().length());
        }
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchRow.addView(box);
        TextView go = actionText(getString(R.string.ndlb_discover_search));
        go.setOnClickListener(v -> djSetSearch(box.getText().toString().trim()));
        box.setOnEditorActionListener((v, id, e) -> {
            djSetSearch(box.getText().toString().trim());
            return true;
        });
        searchRow.addView(go);
        content.addView(searchRow);

        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbShows> shOut = NdlbApi.INSTANCE.shows(ctx);
            final NdlbOutcome<NdlbDjSets> dsOut = NdlbApi.INSTANCE.djSets(ctx, 200);
            onPage(gen, () -> {
                if (destroyed) return;
                renderShowSection(ok(shOut), shOut);
                renderLibSetSection(ok(dsOut), dsOut);
            });
        });
    }

    private void renderShowSection(@Nullable NdlbShows shows, NdlbOutcome<NdlbShows> out) {
        header(getString(R.string.ndlb_djsets_shows));
        if (shows == null) {
            TextView t = actionText(getString(R.string.ndlb_section_unavailable,
                    getString(R.string.ndlb_djsets_shows), NdlbUi.describe(out)));
            t.setTextSize(13f);
            t.setOnClickListener(v -> renderDjSets());
            content.addView(t);
            return;
        }
        List<NdlbShow> items = shows.getItems();
        if (items == null || items.isEmpty()) {
            if (Boolean.TRUE.equals(shows.getPending())) {
                content.addView(pendingNote(() -> renderDjSets()));
                return;
            }
            TextView t = new TextView(ctx);
            t.setText(getString(R.string.ndlb_djsets_no_shows));
            t.setTextSize(13f);
            t.setAlpha(0.7f);
            content.addView(t);
            return;
        }
        for (NdlbShow s : items) {
            NdlbShowLatest l = s.getLatest();
            StringBuilder sub = new StringBuilder();
            if (l != null && l.getEpisode() != null) sub.append("Ep ").append(l.getEpisode());
            if (l != null && !TextUtils.isEmpty(l.getUploadDate())) {
                sub.append(sub.length() > 0 ? " · " : "").append(l.getUploadDate());
            }
            if (s.getBehind() != null) {
                sub.append(sub.length() > 0 ? " · " : "")
                        .append(s.getBehind() > 0 ? s.getBehind() + " behind" : getString(R.string.ndlb_djsets_uptodate));
            }
            final LinearLayout r = row(nz(s.getLabel()), sub.toString(), null);
            r.setTag(MIX_TAG);
            if (l != null && !TextUtils.isEmpty(l.getId())) {
                final NdlbMixItem mi = NdlbMixItem.of(nz(l.getTitle()), l.getId(), l.getUrl(),
                        l.getDurationSec() == null ? null : l.getDurationSec().intValue(),
                        l.getChannel(), null, l.getViews());
                final String vid = nz(l.getId());
                r.setOnClickListener(v -> toggleMix(r, vid, mi));
            }
            content.addView(r);
        }
    }

    /**
     * Library mixes section: a small search over /dj-sets (name or artist, live filter) and
     * LIB_SET_PAGE rows per page with a "Show more mixes" button. /dj-sets answers all the sets
     * the library holds (47 on 2026-12-20, ~16 KB for limit=200), so the filtering is local.
     */
    private static final int LIB_SET_PAGE = 15;
    private java.util.List<NdlbDjSet> libSetsAll;
    private String libSetQuery = "";
    private String libSetSort = "newest";
    private String libSetCat = "all";
    private int libSetPages = 1;
    private LinearLayout libSetBody;

    private static final String[] LIB_SORTS = {"newest", "long", "az", "artist"};
    private static final String[] LIB_CATS = {"all", "radio", "live", "other"};

    /** Category of a library set from its name/artist text (feishin's DJ-sets chips, simplified). */
    private static String libSetCategory(@Nullable NdlbDjSet d) {
        String hay = (nz(d == null ? null : d.getName()) + " " + nz(d == null ? null : d.getArtist()))
                .toLowerCase(java.util.Locale.US);
        if (hay.matches(".*(essential mix|a state of trance|asot|yearmix|group therapy|vonyc|"
                + "find your harmony|radio show|episode|ep\\.? ?\\d|bbc radio|diplo|above & beyond|"
                + "armin).*")) {
            return "radio";
        }
        if (hay.matches(".*(live at|live from|festival|creamfields|tomorrowland|ultra|edc|"
                + "awakenings|timetable|sunset set|slam|open air|mainstage).*")) {
            return "live";
        }
        return "other";
    }

    /** "Set of the day": the same pick for the whole day, stable across re-renders. */
    @Nullable
    private static NdlbDjSet pickOfDay(@Nullable List<NdlbDjSet> items) {
        if (items == null || items.isEmpty()) return null;
        java.util.Calendar c = java.util.Calendar.getInstance();
        int day = c.get(java.util.Calendar.DAY_OF_YEAR) + c.get(java.util.Calendar.YEAR);
        return items.get(day % items.size());
    }

    /** One library-set row: cover (real art, the app's cover provider serves "al-…" ids), name,
     *  "artist · year · 1h59 [· N tracks]", tap plays the set. */
    private LinearLayout libSetRow(final NdlbDjSet d) {
        StringBuilder sub = new StringBuilder();
        if (!TextUtils.isEmpty(d.getArtist())) sub.append(d.getArtist());
        if (d.getYear() != null && d.getYear() > 0) sub.append(sub.length() > 0 ? " · " : "").append(d.getYear());
        if (d.getDurationSec() != null && d.getDurationSec() > 0) {
            long secs = d.getDurationSec();
            sub.append(sub.length() > 0 ? " · " : "").append(secs / 3600).append("h")
                    .append(String.format(java.util.Locale.US, "%02d", (secs % 3600) / 60));
        }
        if (d.getSongCount() != null && d.getSongCount() > 1) {
            sub.append(sub.length() > 0 ? " · " : "").append(d.getSongCount()).append(" tracks");
        }
        LinearLayout r = row(nz(d.getName()), sub.toString(), null);
        if (!TextUtils.isEmpty(d.getCover())) r.addView(thumb(d.getCover(), 48), 0);
        final String artist = nz(d.getArtist());
        final String nm = nz(d.getName());
        r.setOnClickListener(v -> playSong(artist, nm));
        return r;
    }

    /** "46 sets · 132.4 hours · 31 artists" — the page should say what is in the library. */
    private TextView libSetStats(List<NdlbDjSet> items) {
        long secs = 0;
        java.util.HashSet<String> artists = new java.util.HashSet<>();
        for (NdlbDjSet d : items) {
            if (d.getDurationSec() != null) secs += d.getDurationSec();
            String a = nz(d.getArtist()).trim().toLowerCase(java.util.Locale.US);
            if (!a.isEmpty()) artists.add(a);
        }
        TextView t = new TextView(ctx);
        t.setText(getString(R.string.ndlb_djsets_stats, items.size(),
                String.format(java.util.Locale.US, "%.1f", secs / 3600.0), artists.size()));
        t.setTextSize(12f);
        t.setAlpha(0.7f);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private void renderLibSetSection(@Nullable NdlbDjSets sets, NdlbOutcome<NdlbDjSets> out) {
        header(getString(R.string.ndlb_djsets_library));
        if (sets == null) {
            TextView t = actionText(getString(R.string.ndlb_section_unavailable,
                    getString(R.string.ndlb_djsets_library), NdlbUi.describe(out)));
            t.setTextSize(13f);
            t.setOnClickListener(v -> renderDjSets());
            content.addView(t);
            return;
        }
        List<NdlbDjSet> items = sets.getItems();
        if (items == null || items.isEmpty()) {
            if (Boolean.TRUE.equals(sets.getPending())) {
                content.addView(pendingNote(() -> renderDjSets()));
                return;
            }
            TextView t = new TextView(ctx);
            t.setText(getString(R.string.ndlb_djsets_no_lib));
            t.setTextSize(13f);
            t.setAlpha(0.7f);
            content.addView(t);
            return;
        }
        libSetsAll = items;
        libSetQuery = "";
        libSetPages = 1;
        // Feishin parity (owner, 2026-12-21: "DJ sets discover could be expanded"): the page
        // states what the library holds, picks a set of the day, and offers sort + category
        // chips beside the filter box.
        content.addView(libSetStats(items));
        NdlbDjSet pick = pickOfDay(items);
        if (pick != null) {
            header(getString(R.string.ndlb_djsets_pick));
            content.addView(libSetRow(pick));
        }
        content.addView(chipRow(LIB_SORTS, new String[]{
                getString(R.string.ndlb_djsets_sort_year), getString(R.string.ndlb_djsets_sort_long),
                getString(R.string.ndlb_djsets_sort_name), getString(R.string.ndlb_djsets_sort_artist)},
                libSetSort, k -> {
            libSetSort = k;
            libSetPages = 1;
            fillLibSetBody();
        }));
        content.addView(chipRow(LIB_CATS, new String[]{
                getString(R.string.ndlb_djsets_cat_all), getString(R.string.ndlb_djsets_cat_radio),
                getString(R.string.ndlb_djsets_cat_live), getString(R.string.ndlb_djsets_cat_other)},
                libSetCat, k -> {
            libSetCat = k;
            libSetPages = 1;
            fillLibSetBody();
        }));
        LinearLayout srow = new LinearLayout(ctx);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        srow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText box = new EditText(ctx);
        box.setHint(getString(R.string.ndlb_libsets_hint));
        box.setSingleLine(true);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override public void afterTextChanged(Editable s) {
                libSetQuery = s == null ? "" : s.toString().trim();
                libSetPages = 1;
                fillLibSetBody();
            }
        });
        srow.addView(box);
        content.addView(srow);
        libSetBody = new LinearLayout(ctx);
        libSetBody.setOrientation(LinearLayout.VERTICAL);
        content.addView(libSetBody);
        fillLibSetBody();
    }

    /** Filter the library mixes by the search text; LIB_SET_PAGE rows per page + Show more. */
    private void fillLibSetBody() {
        if (libSetBody == null || libSetsAll == null) return;
        libSetBody.removeAllViews();
        java.util.List<NdlbDjSet> hits = new java.util.ArrayList<>();
        String[] tokens = libSetQuery.toLowerCase(java.util.Locale.US).split("\\s+");
        for (NdlbDjSet d : libSetsAll) {
            if (!"all".equals(libSetCat) && !libSetCat.equals(libSetCategory(d))) continue;
            String hay = (nz(d.getName()) + " " + nz(d.getArtist())).toLowerCase(java.util.Locale.US);
            boolean all = true;
            for (String tok : tokens) {
                if (!tok.isEmpty() && !hay.contains(tok)) {
                    all = false;
                    break;
                }
            }
            if (all) hits.add(d);
        }
        // Sort the filtered list: newest (year, then created), longest, A–Z, artist.
        java.util.Collections.sort(hits, (a, b) -> {
            switch (libSetSort) {
                case "long":
                    return Long.compare(b.getDurationSec() == null ? 0 : b.getDurationSec(),
                            a.getDurationSec() == null ? 0 : a.getDurationSec());
                case "az":
                    return nz(a.getName()).compareToIgnoreCase(nz(b.getName()));
                case "artist":
                    return nz(a.getArtist()).compareToIgnoreCase(nz(b.getArtist()));
                default: {
                    int ya = a.getYear() == null ? 0 : a.getYear();
                    int yb = b.getYear() == null ? 0 : b.getYear();
                    if (ya != yb) return Integer.compare(yb, ya);
                    return nz(b.getCreated()).compareToIgnoreCase(nz(a.getCreated()));
                }
            }
        });
        if (hits.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText(getString(R.string.ndlb_djsets_none_filter));
            t.setTextSize(13f);
            t.setAlpha(0.7f);
            libSetBody.addView(t);
            return;
        }
        int limit = Math.min(libSetPages * LIB_SET_PAGE, hits.size());
        for (int i = 0; i < limit; i++) {
            libSetBody.addView(libSetRow(hits.get(i)));
        }
        if (hits.size() > limit) {
            TextView more = actionText(getString(R.string.ndlb_show_more_mixes));
            more.setTextSize(14f);
            more.setOnClickListener(v -> {
                libSetPages++;
                fillLibSetBody();
            });
            libSetBody.addView(more);
        }
        TextView note = new TextView(ctx);
        note.setText(getString(R.string.ndlb_djsets_showing, limit, hits.size()));
        note.setTextSize(12f);
        note.setAlpha(0.6f);
        libSetBody.addView(note);
    }

    private void djSetSearch(final String q) {
        if (TextUtils.isEmpty(q)) return;
        mixQuery = q;   // the box remembers it; a track-menu deep link prefills from here
        stopPreview();
        clear();
        page = NdlbViews.DJ_SETS;
        refreshChrome();
        header(q);
        TextView searching = new TextView(ctx);
        searching.setText(getString(R.string.ndlb_discover_searching));
        searching.setAlpha(0.6f);
        content.addView(searching);
        final int gen = pageGen;
        // A pasted nts.live / ra.co link or an RA.<n> / EX.<n> number routes server-side ONLY
        // inside source=mixed, so the phone sends those through the mixed path whatever chip is on.
        final boolean routed = NdlbApi.isRoutedQuery(q);
        final String src = routed ? "mixed" : mixSource;
        final String bagCsv = "mixed".equals(src) ? mixBagSourcesParam() : "";
        final int per = "mixed".equals(src) ? mixPerSource() : 0;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixes> out = NdlbApi.INSTANCE.mixes(ctx, q, MIX_MORE, src, bagCsv, per);
            onPage(gen, () -> {
                if (destroyed) return;
                clear();
                String title = getString(R.string.ndlb_djsets_title) + " · " + q
                        + ("youtube".equals(src) ? "" : " · " + mixSourceLabel(src))
                        + (routed ? " · link" : "");
                LinearLayout head = row(title, "", getString(R.string.ndlb_back));
                TextView back = actionOf(head);
                if (back != null) back.setOnClickListener(v -> renderDjSets());
                content.addView(head);
                content.addView(chipRow(mixSourceKeys(), mixSourceLabels(), src, k -> {
                    mixSource = k;
                    NdlbSettings.INSTANCE.setMixSource(ctx, k);
                    djSetSearch(q);
                }));
                NdlbMixes mixes = ok(out);
                if (mixes != null && mixes.getEngines() != null && !mixes.getEngines().isEmpty()) {
                    // mixed bag: per-engine status (ok / empty / error) so a quiet engine is visible
                    StringBuilder st = new StringBuilder();
                    for (java.util.Map.Entry<String, String> en : mixes.getEngines().entrySet()) {
                        if (st.length() > 0) st.append(" · ");
                        st.append(mixSourceLabel(en.getKey())).append(" ").append(en.getValue());
                    }
                    TextView stv = new TextView(ctx);
                    stv.setText(st.toString());
                    stv.setTextSize(11f);
                    stv.setAlpha(0.6f);
                    content.addView(stv);
                }
                if (mixes == null || mixes.getItems() == null || mixes.getItems().isEmpty()) {
                    String why = NdlbUi.describe(out);
                    TextView t = new TextView(ctx);
                    t.setText(why.isEmpty() ? getString(R.string.ndlb_discover_no_hits)
                            : getString(R.string.ndlb_section_unavailable, getString(R.string.ndlb_djsets_title), why));
                    t.setTextSize(13f);
                    t.setAlpha(0.8f);
                    content.addView(t);
                    return;
                }
                renderMixes(q, mixes.getItems(), MIX_MORE, mixes.getTotal(), src);
            });
        });
    }

    /* ---------- Gigs & Festivals (gigs service) ---------- */

    /**
     * Switch the Discover tab between the views in [NdlbViews] and redraw.
     *
     * A view whose gate is shut is not opened: the bridge's module map is asked once more and the
     * page opens when the bridge says the module is back (gigs, plan 1A M3 — a deep link or a
     * stale tap must not open a page that can only fail).
     */
    private void openPage(final String which) {
        final NdlbView view = NdlbViews.byId(which);
        if (view == null) return;
        if (!view.ready()) {
            NdlbModules.refresh(ctx, () -> {
                if (!destroyed && isAdded() && view.ready()) openPage(which);
            });
            return;
        }
        page = view.getId();
        discoverDeep = false;   // every top-level page (and the landing) leaves a drill-down
        // A top-level page has no parent artist and no open event: `lastArtist` stayed set after
        // ANY artist visit, so an album opened later from the landing sent Back to that stale
        // artist instead of the landing (audit ndlb.73 HIGH 2), and a stale gigDetailOpen left
        // backCb enabled on the landing, eating the next Back (LOW 10).
        lastArtist = null;
        gigDetailOpen = false;
        refreshChrome();
        view.open(this);
    }

    /* ---------- the view registry's render hooks (NdlbViews.ALL calls these) ---------- */

    /** The landing page: the charts, the rails and the search row belong to it. */
    void pageDiscover() {
        clear();   // also stops a preview still preparing/playing (see clear())
        loadFrontPage();
    }

    /** The Top Lists page (its group / chart state lives on the fragment). */
    void pageTopLists() {
        renderTopLists();
    }

    /** The DJ Sets page (its search box and source chips live on the fragment). */
    void pageDjSets() {
        renderDjSets();
    }

    /**
     * A fresh entry into the Gigs page: the rows, the month cache, the picked day and the scroll
     * go. The month cache is keyed by month alone, so it belongs to the query and the saved
     * location that built it: a deep link (gigsQuery) or a location changed in Settings would
     * otherwise be answered from the previous filter's months.
     */
    void pageGigs() {
        gigsEvents.clear();
        gigsTotal = 0;
        gigsLoaded = false;
        gigsCalendar.clear();
        gigsMonthFail.clear();
        gigDayPick = null;
        gigsScrollTarget = 0;   // a fresh entry into the page lands at the top
        renderGigs();
    }

    /** The search field belongs to the landing page only; the tabs are always there. */
    private void refreshChrome() {
        int vis = NdlbViews.isLanding(page) ? View.VISIBLE : View.GONE;
        if (searchRowView != null) searchRowView.setVisibility(vis);
        styleTabs();
        if (backCb != null) backCb.setEnabled(!NdlbViews.isLanding(page) || discoverDeep || gigDetailOpen);
    }

    /** Leave an opened artist or album page for the Discover landing. */
    private void backToLanding() {
        discoverDeep = false;
        openPage(NdlbViews.landingId());
    }

    /* ---------- Top Lists page (every chart source the bridge carries) ---------- */

    /**
     * The "still fetching in the background" line with a tap to refresh. The bridge answers
     * `{pending:true, items:[]}` for a cold chart / shows / dj-sets request; drawing that as
     * "No hits" was wrong (cassandra D3, 2026-12-20).
     */
    private TextView pendingNote(final Runnable retry) {
        TextView t = actionText(getString(R.string.ndlb_pending));
        t.setTextSize(13f);
        t.setOnClickListener(v -> retry.run());
        return t;
    }

    /** Open the Top Lists page on a given chart (the landing page's "See all" lands here). */
    private void openTopChart(final String key) {
        NdlbCharts.Pick pick = NdlbCharts.resolve(NdlbCharts.picker(), toplistsGroup, key);
        toplistsGroup = pick.group;
        toplistsChart = pick.chart;
        openPage(NdlbViews.TOP_LISTS);
    }

    private void renderTopLists() {
        stopPreview();
        clear();
        page = NdlbViews.TOP_LISTS;
        refreshChrome();
        // The picker's table is the bridge's own (`GET /chart-catalog`, one answer per process in
        // NdlbCharts). Nothing cached yet, or the answer is older than its TTL: draw from what is
        // there (the built-in table when there is nothing) and let the answer redraw this page.
        // The stale case draws the catalog it already has and refreshes behind it; only a page
        // whose very first read FAILED says so (the line under the chips) and waits for a tap,
        // because a failed answer is fresh for the TTL and cannot loop back here.
        final NdlbOutcome<NdlbChartCatalog> cat = NdlbCharts.peek();
        final Runnable landed = () -> {
            if (destroyed || !NdlbViews.TOP_LISTS.equals(page)) return;
            renderTopLists();
        };
        if (cat == null || NdlbCharts.stale()) NdlbCharts.refresh(ctx, landed);
        final java.util.List<NdlbCharts.Group> groups = NdlbCharts.picker(cat);
        // The bridge's own pick for a cold open (`chart-catalog.default`, `all` today) comes from
        // the answer we hold right now; a position the page already carries wins over it.
        NdlbCharts.Pick pick = NdlbCharts.resolve(groups, toplistsGroup, toplistsChart,
                NdlbCharts.defaultOf(cat));
        toplistsGroup = pick.group;
        toplistsChart = pick.chart;
        final String[] gkeys = new String[groups.size()];
        final String[] glabels = new String[groups.size()];
        for (int i = 0; i < groups.size(); i++) {
            gkeys[i] = groups.get(i).key;
            glabels[i] = groups.get(i).label;
        }
        // rows[0] = the group chip row, rows[1] = the chart chip row. A chip tap redraws this whole
        // page, so each row records its own scroll first and is put back where it was: with the
        // bridge's table the groups run past the screen edge (Spotify, Bridge), and a redraw that
        // jumped back to the first chip hid the one just picked.
        final HorizontalScrollView[] rows = new HorizontalScrollView[2];
        rows[0] = chipRow(gkeys, glabels, toplistsGroup, k -> {
            for (NdlbCharts.Group g : groups) {
                if (g.key.equals(k)) {
                    toplistsGroup = k;
                    toplistsChart = g.keys.length > 0 ? g.keys[0] : "";
                    tlChartScroll = 0;   // another group is another chart row: it starts at its head
                    renderTopLists();
                    return;
                }
            }
        });
        content.addView(rows[0]);
        bindChipScroll(rows[0], true, tlGroupScroll);
        if (cat != null && !(cat instanceof NdlbOutcome.Ok)) {
            TextView note = actionText(getString(R.string.ndlb_chart_catalog_builtin,
                    NdlbUi.describe(cat)));
            note.setTextSize(13f);
            note.setAlpha(0.7f);
            note.setOnClickListener(v -> NdlbCharts.refresh(ctx, landed));
            content.addView(note);
        }
        NdlbCharts.Group active = groups.get(0);
        for (NdlbCharts.Group g : groups) if (g.key.equals(toplistsGroup)) active = g;
        rows[1] = chipRow(active.keys, active.labels, toplistsChart, k -> {
            toplistsChart = k;
            renderTopLists();
        });
        content.addView(rows[1]);
        bindChipScroll(rows[1], false, tlChartScroll);
        tlBody = new LinearLayout(ctx);
        tlBody.setOrientation(LinearLayout.VERTICAL);
        content.addView(tlBody);
        TextView loading = new TextView(ctx);
        loading.setText(getString(R.string.ndlb_charts_loading));
        loading.setAlpha(0.6f);
        loading.setTextSize(13f);
        tlBody.addView(loading);
        if (scrollView != null) scrollView.scrollTo(0, 0);
        final String genre = toplistsChart;
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbChart> out = NdlbApi.INSTANCE.charts(ctx, genre, 100);
            onPage(gen, () -> {
                if (destroyed || tlBody == null) return;
                tlBody.removeAllViews();
                NdlbChart chart = ok(out);
                if (chart == null || chart.getItems() == null || chart.getItems().isEmpty()) {
                    String why = NdlbUi.describe(out);
                    if (chart != null && Boolean.TRUE.equals(chart.getPending())) {
                        // Cold genre: the bridge answers {pending:true, items:[]} while it fetches
                        // the chart in the background. That is not "no hits" (cassandra D3).
                        tlBody.addView(pendingNote(() -> renderTopLists()));
                    } else if (chart == null && !why.isEmpty()) {
                        // A chart that failed for a reason is never printed as "no hits".
                        TextView again = actionText(getString(R.string.ndlb_section_unavailable,
                                NdlbCharts.labelOf(groups, genre), why));
                        again.setTextSize(13f);
                        again.setOnClickListener(v -> renderTopLists());
                        tlBody.addView(again);
                    } else {
                        TextView none = new TextView(ctx);
                        none.setText(getString(R.string.ndlb_discover_no_hits));
                        none.setAlpha(0.7f);
                        tlBody.addView(none);
                    }
                    return;
                }
                TextView h = new TextView(ctx);
                h.setText(chart.getLabel() == null ? genre : chart.getLabel());
                h.setTextSize(16f);
                h.setTypeface(h.getTypeface(), Typeface.BOLD);
                h.setPadding(0, dp(12), 0, dp(4));
                tlBody.addView(h);
                int rank = 0;
                for (NdlbChartItem it : chart.getItems()) {
                    rank++;
                    tlBody.addView(chartRow(rank, it));
                }
            });
        });
    }

    /**
     * Put a chip row back at [x] and keep recording where the user scrolls it. The offset is read
     * from the row itself (a scroll listener), not from the chip-tap handlers: a manual swipe is
     * then not lost when the catalog answer redraws the page (audit ndlb.78 L2). The restore is
     * posted (it needs layout) and only scrolls a row that is still attached, so a superseded row
     * is left alone (L3).
     */
    private void bindChipScroll(final HorizontalScrollView row, final boolean group, final int x) {
        row.setOnScrollChangeListener((v, sx, sy, osx, osy) -> {
            if (group) tlGroupScroll = sx;
            else tlChartScroll = sx;
        });
        if (x > 0) {
            row.post(() -> {
                if (row.isAttachedToWindow()) row.scrollTo(x, 0);
            });
        }
    }

    /** One horizontally scrolling chip row; the picked key is bold accent, the rest muted. */
    private HorizontalScrollView chipRow(final String[] keys, final String[] labels,
                                         final String selected, final OnChip onPick) {
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < keys.length; i++) {
            final String key = keys[i];
            boolean on = key.equals(selected);
            TextView chip = new TextView(ctx);
            chip.setText(labels[i]);
            chip.setTextSize(13f);
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setTextColor(accent());
            chip.setAlpha(on ? 1f : 0.55f);
            chip.setTypeface(chip.getTypeface(), on ? Typeface.BOLD : Typeface.NORMAL);
            chip.setOnClickListener(v -> onPick.pick(key));
            row.addView(chip);
        }
        hs.addView(row);
        return hs;
    }

    private void renderGigs() {
        stopPreview();
        // Where to land: an explicit target (filter change -> 0, detail closed -> where it was),
        // else keep whatever the user was looking at.
        final int explicitY = gigsScrollTarget;
        gigsScrollTarget = -1;
        final int keepY = explicitY >= 0 ? explicitY
                : (scrollView == null ? 0 : scrollView.getScrollY());
        // A fresh page or a filter change starts at the TOP: the old content is gone after
        // clear() and a stale ScrollView offset would otherwise ride along into the new page.
        if (scrollView != null && explicitY == 0) {
            gigsPendingScroll = 0;
            scrollView.scrollTo(0, 0);
        }
        clear();
        gigDetailOpen = false;
        // A page rebuild is NOT a reason to forget the view the user is reading: gigMonth,
        // gigDayPick, gigsCalendar and the loaded rows survive it (and an opened event's
        // Back rebuilds this page, so resetting them here reverted the calendar to month one
        // on every Back — the owner's "impossible to look information up" bug).
        page = NdlbViews.GIGS;
        refreshChrome();
        // The tab strip above is the way back now; the page keeps its title only.
        content.addView(row(getString(R.string.ndlb_gigs_title), "", null));
        // Custom search (artist or keyword) -> `q=` on /gigs/events. Debounced, and it reloads
        // only the list body so the keyboard and the caret stay where they are.
        final android.widget.EditText gigSearch = new android.widget.EditText(ctx);
        gigSearch.setSingleLine(true);
        gigSearch.setTextSize(15f);
        gigSearch.setHint(getString(R.string.ndlb_gigs_search_hint));
        gigSearch.setText(gigsQuery);
        gigSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        gigSearch.setPadding(dp(4), dp(6), dp(4), dp(6));
        gigSearch.setOnEditorActionListener((tv, actionId, ev) -> {
            if (scrollView != null) scrollView.removeCallbacks(gigsSearchRun);
            final String q = tv.getText().toString().trim();
            if (!q.equals(gigsQuery)) gigsSearchChanged(q);
            return true;
        });
        gigSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }

            @Override
            public void onTextChanged(CharSequence c, int a, int b, int d) { }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                final String q = e.toString().trim();
                if (scrollView == null) return;
                scrollView.removeCallbacks(gigsSearchRun);
                gigsSearchRun = () -> {
                    // An opened event is not the list: the debounce must not reload behind the
                    // detail view (or it changed gigsQuery while the event was on screen).
                    if (destroyed || !NdlbViews.GIGS.equals(page) || gigDetailOpen) return;
                    if (!q.equals(gigsQuery)) gigsSearchChanged(q);
                };
                scrollView.postDelayed(gigsSearchRun, 450);
            }
        });
        content.addView(gigSearch);
        // List | Calendar toggle (owner, 2026-12-21: "no calendar view or toggle between").
        content.addView(chipRow(new String[]{"list", "calendar"},
                new String[]{getString(R.string.ndlb_gigs_mode_list),
                        getString(R.string.ndlb_gigs_mode_calendar)}, gigsMode, k -> {
                    gigsMode = k;
                    gigDayPick = null;
                    gigsScrollTarget = 0;
                    // Toggling the view is not a filter change: the list rows and the month data
                    // already loaded stay valid, so the other view draws at once, no re-fetch.
                    renderGigs();
                }));
        content.addView(chipRow(GIG_WHEN, new String[]{
                getString(R.string.ndlb_gigs_when_week),
                getString(R.string.ndlb_gigs_when_month),
                getString(R.string.ndlb_gigs_when_3m),
                getString(R.string.ndlb_gigs_when_all)}, gigsWhen, k -> {
            gigsWhen = k;
            gigsFiltersChanged();
            renderGigs();
        }));
        content.addView(chipRow(GIG_WHERE, new String[]{
                getString(R.string.ndlb_gigs_where_nearby),
                getString(R.string.ndlb_gigs_where_fi),
                getString(R.string.ndlb_gigs_where_nordics),
                getString(R.string.ndlb_gigs_where_travel)}, gigsWhere, k -> {
            gigsWhere = k;
            gigsFiltersChanged();
            renderGigs();
        }));
        content.addView(chipRow(GIG_SORT, new String[]{
                getString(R.string.ndlb_gigs_sort_date),
                getString(R.string.ndlb_gigs_sort_distance),
                getString(R.string.ndlb_gigs_sort_match)}, gigsSort, k -> {
            gigsSort = k;
            gigsFiltersChanged();
            renderGigs();
        }));
        // Location chips: the service's home + the locations saved in Settings → Gigs locations.
        // The chosen id goes as `loc=` on every /gigs/events call, so distances and the "nearby"
        // filter follow the place the owner picked, not only the service's home.
        if (gigsLocs == null && !gigsLocsTried) {
            gigsLocsTried = true;
            final int locGen = pageGen;
            EXECUTOR.execute(() -> {
                final NdlbOutcome<NdlbGigsLocations> out = NdlbApi.INSTANCE.gigsLocations(ctx);
                final NdlbGigsLocations l = ok(out);
                onPage(locGen, () -> {
                    if (destroyed || l == null) return;
                    gigsLocs = l;
                    if (NdlbViews.GIGS.equals(page)) renderGigs();
                });
            });
        }
        if (gigsLocs != null) {
            java.util.List<NdlbGigLocation> saved = gigsLocs.getLocations() == null
                    ? java.util.Collections.<NdlbGigLocation>emptyList() : gigsLocs.getLocations();
            java.util.List<String> keys = new java.util.ArrayList<>();
            java.util.List<String> labels = new java.util.ArrayList<>();
            keys.add("");
            String homeLabel = gigsLocs.getHome() == null ? "" : nz(gigsLocs.getHome().getLabel());
            labels.add(homeLabel.isEmpty() ? getString(R.string.ndlb_gigs_loc_home_plain)
                    : getString(R.string.ndlb_gigs_loc_home, homeLabel));
            for (NdlbGigLocation loc : saved) {
                keys.add(loc.getId() == null ? "" : String.valueOf(loc.getId()));
                labels.add(nz(loc.getLabel()));
            }
            if (!saved.isEmpty()) {
                final String cur = NdlbSettings.INSTANCE.gigsLoc(ctx) == null ? ""
                        : NdlbSettings.INSTANCE.gigsLoc(ctx);
                content.addView(chipRow(keys.toArray(new String[0]),
                        labels.toArray(new String[0]), cur, k -> {
                    int idx = keys.indexOf(k);
                    NdlbSettings.INSTANCE.setGigsLoc(ctx, k, idx >= 0 ? labels.get(idx) : null);
                    gigsFiltersChanged();
                    renderGigs();
                }));
            }
        }
        TextView toggle = actionText((gigsMatchOnly ? "✓ " : "") + getString(R.string.ndlb_gigs_match_only));
        toggle.setTextSize(13f);
        toggle.setOnClickListener(v -> {
            gigsMatchOnly = !gigsMatchOnly;
            gigsFiltersChanged();
            renderGigs();
        });
        content.addView(toggle);
        gigsStats = new TextView(ctx);
        gigsStats.setTextSize(12f);
        gigsStats.setAlpha(0.7f);
        gigsStats.setPadding(0, dp(4), 0, dp(4));
        content.addView(gigsStats);
        gigsBody = new LinearLayout(ctx);
        gigsBody.setOrientation(LinearLayout.VERTICAL);
        content.addView(gigsBody);
        // The calendar draws from its OWN month fetch, so the grid is on screen at once (cached
        // month or the month's loading line) instead of waiting for the list window to answer.
        if ("calendar".equals(gigsMode)) renderGigsCalendar();
        if (gigsLoaded) {
            // Rows for these filters are already in memory (Back from an event, List|Calendar,
            // the location chips arriving): redraw them, no read, no jump to the top.
            paintGigsStats();
            if (!"calendar".equals(gigsMode)) drawGigsRows();
        } else {
            loadGigs(true);
        }
        if (keepY > 0) {
            gigsPendingScroll = keepY;
            scrollGigsTo(keepY);
        }
    }

    /**
     * A gigs FILTER changed (when / where / sort / location / match-only / search): the list
     * window and the calendar's month data are both stale now. The month the user is looking at
     * stays (gigMonth), only the data behind it is dropped. The page generation moves too, so a
     * reply that is still in flight for the OLD filter is dropped instead of merged
     * (cassandra 2026-12-22: two debounce fires merged both queries' rows into gigsEvents and
     * cached the first one's month under the second one's query).
     */
    private void gigsFiltersChanged() {
        gigDayPick = null;
        gigsCalendar.clear();
        gigsMonthFail.clear();
        gigsLoaded = false;
        gigsFestivals = 0;
        gigsScrollTarget = 0;
        pageGen++;
    }

    /** A search text change reloads only the body: the caret, the keyboard and the page stay. */
    private void gigsSearchChanged(final String q) {
        gigsQuery = q;
        gigsFiltersChanged();
        loadGigs(true);
        if ("calendar".equals(gigsMode)) renderGigsCalendar();
    }

    /**
     * Put the page back at a scroll offset once the rebuilt content has been laid out. The offset
     * is remembered in {@link #gigsPendingScroll} so a page that draws its rows only when a read
     * answers (Back from an event before the list reply landed) still lands at the right place;
     * the listener removes itself.
     */
    private void scrollGigsTo(final int y) {
        if (scrollView == null || y <= 0) return;
        scrollView.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (scrollView == null) return;
                        scrollView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        scrollView.scrollTo(0, y);
                        gigsPendingScroll = 0;
                    }
                });
    }

    private void loadGigs(final boolean reset) {
        final int gen = pageGen;
        if (reset) {
            gigsEvents.clear();
            gigsTotal = 0;
            gigsFestivals = 0;
            gigsLoaded = false;
        }
        // The calendar grid comes from its own month read: blanking the body for a list read
        // would flicker the whole view to "Loading" on every filter change.
        if (gigsBody != null && reset && !"calendar".equals(gigsMode)) {
            gigsBody.removeAllViews();
            TextView loading = new TextView(ctx);
            loading.setText(getString(R.string.ndlb_gigs_loading));
            loading.setAlpha(0.6f);
            loading.setTextSize(13f);
            gigsBody.addView(loading);
        }
        final String from = isoDay(0);
        final String to = isoDay(daysOf(gigsWhen));
        final String country = "fi".equals(gigsWhere) ? "FI"
                : "nordics".equals(gigsWhere) ? "nordics" : null;
        final Integer radius = "nearby".equals(gigsWhere) ? 25 : null;
        // Every filter value is read HERE, on the main thread, and handed to the worker as a
        // final: reading the fields inside the EXECUTOR lambda let a later keystroke change what
        // an in-flight request sent (cassandra 2026-12-22).
        final String sortArg = gigsSort;
        final String qArg = gigsQuery == null || gigsQuery.trim().isEmpty() ? null : gigsQuery.trim();
        final boolean matchArg = gigsMatchOnly;
        final String locArg = NdlbSettings.INSTANCE.gigsLoc(ctx);
        final int offset = reset ? 0 : gigsEvents.size();
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbGigsResponse> out = NdlbApi.INSTANCE.gigsEvents(
                    ctx, from, to, sortArg, qArg, country, radius, matchArg, GIGS_PAGE, offset, locArg);
            onPage(gen, () -> {
                if (destroyed || gigsBody == null) return;
                NdlbGigsResponse resp = ok(out);
                if (resp == null) {
                    // A dead gigs service is not "no events": say what happened, tap to retry.
                    // A failed "Show more" keeps the rows already loaded and continues from
                    // there instead of sending the user back to page one.
                    final boolean retryFromScratch = !gigsLoaded;
                    TextView again = actionText(getString(R.string.ndlb_gigs_unavailable,
                            NdlbUi.describe(out, "gigs service")));
                    again.setTextSize(13f);
                    again.setOnClickListener(v -> loadGigs(retryFromScratch));
                    if ("calendar".equals(gigsMode)) {
                        // the grid is not this read's: keep it and append the failure line
                        renderGigsCalendar();
                    } else if (gigsLoaded) {
                        drawGigsRows();
                    } else {
                        gigsBody.removeAllViews();
                    }
                    if (gigsBody != null) gigsBody.addView(again);
                    return;
                }
                fillGigs(resp);
            });
        });
    }

    private void fillGigs(NdlbGigsResponse resp) {
        if (gigsBody == null) return;
        if (resp.getTotal() != null) gigsTotal = resp.getTotal();
        List<NdlbGigEvent> evs = resp.getEvents() == null
                ? java.util.Collections.<NdlbGigEvent>emptyList() : resp.getEvents();
        // "Show more" pages: the list has to show EVERYTHING loaded so far, not just this page
        // (cassandra D1: redrawing only `evs` wiped rows 1-150 on the first tap of Show more).
        for (NdlbGigEvent e : evs) {
            if (!hasGig(e)) gigsEvents.add(e);
        }
        NdlbGigSections sec = resp.getSections();
        if (sec != null && sec.getFestivals() != null) gigsFestivals = sec.getFestivals().size();
        gigsLoaded = true;
        paintGigsStats();
        // The calendar draws from its own month read, so an empty LIST window must not hide it:
        // the month the user swiped to can be full while the 90-day list holds nothing.
        if ("calendar".equals(gigsMode)) {
            renderGigsCalendar();   // clears the body and draws the grid + that day's rows
            return;
        }
        drawGigsRows();
    }

    /** The list body from the rows already in {@link #gigsEvents} (no read). */
    private void drawGigsRows() {
        if (gigsBody == null) return;
        gigsBody.removeAllViews();
        if (gigsEvents.isEmpty()) {
            TextView none = new TextView(ctx);
            none.setText(getString(R.string.ndlb_gigs_none));
            none.setAlpha(0.7f);
            none.setTextSize(13f);
            gigsBody.addView(none);
            return;
        }
        for (NdlbGigEvent e : gigsEvents) gigsBody.addView(gigRow(e));
        if (gigsEvents.size() < gigsTotal) {
            TextView more = actionText(getString(R.string.ndlb_gigs_show_more, gigsEvents.size(), gigsTotal));
            more.setTextSize(13f);
            more.setOnClickListener(v -> {
                more.setVisibility(View.GONE);
                loadGigs(false);
            });
            gigsBody.addView(more);
        }
        // The rows only exist now: a Back that landed before the list reply answers still gets
        // its scroll position back (the offset is kept until it is applied).
        if (gigsPendingScroll > 0) scrollGigsTo(gigsPendingScroll);
    }

    /** The stats line, from the fields the reads already filled (list window + festivals). */
    private void paintGigsStats() {
        if (gigsStats == null) return;
        Double near = nearestKm(gigsEvents);
        gigsStats.setText(near == null
                ? getString(R.string.ndlb_gigs_stats_no_near, gigsTotal, gigsFestivals)
                : getString(R.string.ndlb_gigs_stats, gigsTotal, gigsFestivals,
                String.format(java.util.Locale.US, "%.1f km", near)));
    }

    /** yyyy-MM-dd of an ISO start ("" when it cannot be read). */
    private static String gigDateKey(@Nullable String iso) {
        if (iso != null && iso.length() >= 10 && iso.charAt(4) == '-' && iso.charAt(7) == '-') {
            return iso.substring(0, 10);
        }
        java.util.Date d = parseIso(iso);
        return d == null ? "" : new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(d);
    }

    private static String monthAdd(String yyyyMm, int delta) {
        try {
            int y = Integer.parseInt(yyyyMm.substring(0, 4));
            int m = Integer.parseInt(yyyyMm.substring(5, 7)) - 1 + delta;
            while (m < 0) { m += 12; y--; }
            while (m > 11) { m -= 12; y++; }
            return String.format(java.util.Locale.US, "%04d-%02d", y, m + 1);
        } catch (Exception exc) {  // noqa: BLE001
            return isoDay(0).substring(0, 7);
        }
    }

    private static String monthLabel(String yyyyMm, int delta) {
        try {
            int y = Integer.parseInt(yyyyMm.substring(0, 4));
            int m = Integer.parseInt(yyyyMm.substring(5, 7)) - 1 + delta;
            while (m < 0) { m += 12; y--; }
            while (m > 11) { m -= 12; y++; }
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault());
            return f.format(new java.util.GregorianCalendar(y, m, 1).getTime());
        } catch (Exception exc) {  // noqa: BLE001
            return yyyyMm;
        }
    }

    /** The month the calendar is showing (or would default to when none is picked yet). */
    private String currentGigMonth() {
        if (gigMonth != null && gigMonth.length() == 7) return gigMonth;
        String earliest = "";
        for (NdlbGigEvent e : gigsEvents) {
            String d = gigDateKey(e.getStart());
            if (d.length() >= 10 && (earliest.isEmpty() || d.compareTo(earliest) < 0)) earliest = d;
        }
        return earliest.length() >= 10 ? earliest.substring(0, 7) : isoDay(0).substring(0, 7);
    }

    /** Previous/next month: redraw at once, then make sure that month's events are loaded. */
    private void changeGigMonth(int delta) {
        gigMonth = monthAdd(currentGigMonth(), delta);
        gigDayPick = null;
        renderGigsCalendar();
        ensureGigsMonth(gigMonth);
    }

    /** Last day of a yyyy-MM month as "YYYY-MM-DDT23:59:59" (the service rejects an invalid date
     *  like 2027-02-31 and then falls back to now+90 days, which quietly returns another window). */
    private static String monthEndIso(String yyyyMm) {
        try {
            int y = Integer.parseInt(yyyyMm.substring(0, 4));
            int mo = Integer.parseInt(yyyyMm.substring(5, 7));
            java.util.Calendar c = new java.util.GregorianCalendar(y, mo - 1, 1);
            int last = c.getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
            return String.format(java.util.Locale.US, "%04d-%02d-%02dT23:59:59", y, mo, last);
        } catch (Exception exc) {  // noqa: BLE001
            return yyyyMm + "-28T23:59:59";
        }
    }

    /**
     * Load one month's events into {@link #gigsCalendar}, paging 200 per call until the month is
     * complete. A month with a big weekend easily exceeds one page (Feb 6 2027 had 32 events, the
     * while list window is a single 150-row page), so a single call is what left the rest of the
     * month blank (owner, 2026-12-21: "missing months of data").
     */
    private void ensureGigsMonth(final String m) {
        if (m == null || m.length() != 7) return;
        final int gen = pageGen;
        // The latch is keyed by month AND generation: a read that is still in flight for an
        // invalidated filter must not hold the month hostage when the new page asks for it (it
        // would sit on "Loading events…" until the stale reply finally answered and got dropped).
        final String latch = m + "@" + gen;
        if (gigsCalendar.containsKey(m) || !gigsMonthBusy.add(latch)) return;
        final String from = m + "-01";
        final String to = monthEndIso(m);
        final String country = "fi".equals(gigsWhere) ? "FI"
                : "nordics".equals(gigsWhere) ? "nordics" : null;
        final Integer radius = "nearby".equals(gigsWhere) ? 25 : null;
        final String q = gigsQuery == null || gigsQuery.trim().isEmpty() ? null : gigsQuery.trim();
        final boolean matchArg = gigsMatchOnly;
        final String locArg = NdlbSettings.INSTANCE.gigsLoc(ctx);
        EXECUTOR.execute(() -> {
            final java.util.List<NdlbGigEvent> got = new java.util.ArrayList<>();
            boolean failed = false;
            try {
                int offset = 0;
                int total = -1;
                for (int pg = 0; pg < 8; pg++) {                 // hard cap 1600 events in one month
                    final NdlbOutcome<NdlbGigsResponse> out = NdlbApi.INSTANCE.gigsEvents(
                            ctx, from, to, "date", q, country, radius, matchArg, 200, offset, locArg);
                    final NdlbGigsResponse resp = ok(out);
                    if (resp == null) { failed = true; break; }   // no partial month, no empty month
                    final java.util.List<NdlbGigEvent> evs = resp.getEvents() == null
                            ? java.util.Collections.<NdlbGigEvent>emptyList() : resp.getEvents();
                    got.addAll(evs);
                    final Integer t = resp.getTotal();
                    total = t == null ? -1 : t;
                    offset += evs.size();
                    if (evs.isEmpty() || evs.size() < 200 || (total > 0 && offset >= total)) break;
                }
            } catch (Throwable th) {                             // a throw must not wedge the month
                failed = true;
            }
            final boolean fail = failed;
            MAIN.post(() -> {
                gigsMonthBusy.remove(latch);
                if (destroyed || gen != pageGen) return;
                // A failed read must NOT be cached: an empty list in the map read as "this month
                // has nothing" for the rest of the session with no way to retry it.
                if (fail) {
                    gigsMonthFail.add(m);
                } else {
                    gigsMonthFail.remove(m);
                    gigsCalendar.put(m, got);
                }
                if (NdlbViews.GIGS.equals(page) && "calendar".equals(gigsMode) && m.equals(currentGigMonth())) {
                    renderGigsCalendar();
                }
            });
        });
    }

    /**
     * The gigs as a month calendar (owner, 2026-12-21: "no calendar view or toggle between").
     * 7 columns, Monday first; a day with events is accent + bold and tapping it lists that day's
     * events below the grid (tap again to go back to the whole month). Counts come from the
     * month's OWN paged fetch ({@link #gigsCalendar}); the list window is too short to count from.
     * Swipe left/right through the months.
     */
    private void renderGigsCalendar() {
        if (gigsBody == null) return;
        // Clearing first is what makes a redraw REPLACE the grid instead of appending a second
        // one below it (ndlb.55 fix).
        gigsBody.removeAllViews();
        final String m = currentGigMonth();
        gigMonth = m;
        java.util.Map<String, java.util.List<NdlbGigEvent>> byDay = new java.util.HashMap<>();
        java.util.List<NdlbGigEvent> monthEvents = gigsCalendar.get(m);
        if (monthEvents != null) {
            for (NdlbGigEvent e : monthEvents) {
                String d = gigDateKey(e.getStart());
                if (d.length() >= 10) byDay.computeIfAbsent(d, k -> new java.util.ArrayList<>()).add(e);
            }
        }
        int year, month;
        try {
            year = Integer.parseInt(m.substring(0, 4));
            month = Integer.parseInt(m.substring(5, 7)) - 1;
        } catch (Exception exc) {  // noqa: BLE001
            year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
            month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH);
        }

        // month navigation
        LinearLayout nav = new LinearLayout(ctx);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        TextView prev = actionText("\u2039 " + monthLabel(m, -1));
        prev.setTextSize(13f);
        prev.setOnClickListener(v -> changeGigMonth(-1));
        TextView title = new TextView(ctx);
        title.setText(monthLabel(m, 0));
        title.setTextSize(15f);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        title.setPadding(dp(12), 0, dp(12), 0);
        TextView next = actionText(monthLabel(m, 1) + " \u203a");
        next.setTextSize(13f);
        next.setOnClickListener(v -> changeGigMonth(1));
        nav.addView(prev);
        nav.addView(title);
        nav.addView(next);
        gigsBody.addView(nav);

        // swipe tracker: raw finger travel (not GestureDetector fling velocity, which a normal
        // phone swipe often misses). A swipe that the ScrollView steals arrives as ACTION_CANCEL,
        // so that ends the gesture too.
        final float dens = ctx.getResources().getDisplayMetrics().density;
        final float[] down = new float[2];
        final View.OnTouchListener swipe = new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        down[0] = ev.getRawX();
                        down[1] = ev.getRawY();
                        return false;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        float dx = ev.getRawX() - down[0];
                        float dy = ev.getRawY() - down[1];
                        if (Math.abs(dx) > 56f * dens && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                            changeGigMonth(dx < 0 ? 1 : -1);
                            return ev.getActionMasked() == android.view.MotionEvent.ACTION_UP;
                        }
                        return false;
                    }
                    default:
                        return false;
                }
            }
        };

        // 7-column grid, Monday first
        GridLayout grid = new GridLayout(ctx);
        grid.setColumnCount(7);
        grid.setOnTouchListener(swipe);
        String[] weekdays = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        for (String w : weekdays) {
            TextView h = new TextView(ctx);
            h.setText(w);
            h.setTextSize(11f);
            h.setAlpha(0.6f);
            h.setGravity(Gravity.CENTER);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            h.setLayoutParams(lp);
            grid.addView(h);
        }
        java.util.Calendar cal = new java.util.GregorianCalendar(year, month, 1);
        int lead = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;   // Sunday=1 -> Monday=0
        for (int i = 0; i < lead; i++) {
            TextView blank = new TextView(ctx);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.height = dp(40);
            blank.setLayoutParams(lp);
            blank.setOnTouchListener(swipe);
            grid.addView(blank);
        }
        int days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
        for (int d = 1; d <= days; d++) {
            final String key = String.format(java.util.Locale.US, "%04d-%02d-%02d", year, month + 1, d);
            int n = byDay.containsKey(key) ? byDay.get(key).size() : 0;
            TextView cell = new TextView(ctx);
            cell.setText(n > 0 ? (d + " \u00b7" + n) : String.valueOf(d));
            cell.setTextSize(13f);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, dp(8), 0, dp(8));
            boolean picked = key.equals(gigDayPick);
            if (n > 0) {
                cell.setTextColor(accent());
                cell.setTypeface(cell.getTypeface(), Typeface.BOLD);
            }
            cell.setAlpha(n > 0 || picked ? 1f : 0.35f);
            if (picked) cell.setBackgroundColor(0x33888888);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.height = dp(40);
            cell.setLayoutParams(lp);
            // Only a day that actually holds events can be picked: tapping an empty day used to
            // set gigDayPick and then print the "widen the time range" line for a day with zero
            // events, which read like the month was broken.
            if (n > 0) {
                cell.setOnClickListener(v -> {
                    gigDayPick = key.equals(gigDayPick) ? null : key;
                    renderGigsCalendar();
                });
            }
            cell.setOnTouchListener(swipe);
            grid.addView(cell);
        }
        gigsBody.addView(grid);

        // the month is fetched per month; while it is in flight (or if the fetch came back empty)
        // say so instead of drawing an empty month as if it were real.
        if (monthEvents == null) {
            if (gigsMonthFail.contains(m)) {
                // a failed month read is not an empty month: offer the tap
                TextView again = actionText(getString(R.string.ndlb_gigs_month_failed, monthLabel(m, 0)));
                again.setTextSize(13f);
                again.setPadding(0, dp(8), 0, 0);
                again.setOnClickListener(v -> {
                    gigsMonthFail.remove(m);
                    ensureGigsMonth(m);
                    renderGigsCalendar();
                });
                gigsBody.addView(again);
                return;
            }
            ensureGigsMonth(m);
            TextView loading = new TextView(ctx);
            loading.setText(getString(R.string.ndlb_gigs_loading));
            loading.setAlpha(0.6f);
            loading.setTextSize(13f);
            loading.setPadding(0, dp(8), 0, 0);
            gigsBody.addView(loading);
            return;
        }

        java.util.List<NdlbGigEvent> shown = new java.util.ArrayList<>();
        for (NdlbGigEvent e : monthEvents) {
            if (gigDayPick != null) {
                if (gigDayPick.equals(gigDateKey(e.getStart()))) shown.add(e);
            } else {
                shown.add(e);
            }
        }
        TextView count = new TextView(ctx);
        count.setText(getString(R.string.ndlb_gigs_month_count, monthEvents.size(), monthLabel(m, 0)));
        count.setTextSize(12f);
        count.setAlpha(0.6f);
        count.setPadding(0, dp(6), 0, dp(2));
        gigsBody.addView(count);
        if (shown.isEmpty()) {
            TextView none = new TextView(ctx);
            none.setText(R.string.ndlb_gigs_none);
            none.setAlpha(0.7f);
            none.setTextSize(13f);
            none.setPadding(0, dp(8), 0, 0);
            gigsBody.addView(none);
            return;
        }
        for (NdlbGigEvent e : shown) gigsBody.addView(gigRow(e));
        if (gigsPendingScroll > 0) scrollGigsTo(gigsPendingScroll);
    }

    private boolean hasGig(NdlbGigEvent e) {
        String id = nz(e.getId());
        if (id.isEmpty()) return false;
        for (NdlbGigEvent x : gigsEvents) if (id.equals(nz(x.getId()))) return true;
        return false;
    }

    @Nullable
    private static Double nearestKm(@Nullable List<NdlbGigEvent> evs) {
        if (evs == null) return null;
        Double best = null;
        for (NdlbGigEvent e : evs) {
            if (e.getDistanceKm() != null && (best == null || e.getDistanceKm() < best)) best = e.getDistanceKm();
        }
        return best;
    }

    private static int daysOf(String when) {
        if ("week".equals(when)) return 7;
        if ("month".equals(when)) return 30;
        if ("all".equals(when)) return 365;
        return 90;
    }

    private static String isoDay(int plusDays) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date(System.currentTimeMillis() + plusDays * 86400000L));
    }

    @Nullable
    private static java.util.Date parseIso(@Nullable String iso) {
        if (TextUtils.isEmpty(iso)) return null;
        String[] patterns = {"yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mmXXX", "yyyy-MM-dd"};
        for (String p : patterns) {
            try {
                return new java.text.SimpleDateFormat(p, java.util.Locale.US).parse(iso);
            } catch (java.text.ParseException ignored) {
                // try the next shape
            }
        }
        return null;
    }

    private static String gigDay(@Nullable String iso) {
        java.util.Date d = parseIso(iso);
        return d == null ? "" : new java.text.SimpleDateFormat("EEE dd/MM", java.util.Locale.ENGLISH).format(d);
    }

    private static String gigTime(@Nullable String iso) {
        java.util.Date d = parseIso(iso);
        return d == null ? "" : new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(d);
    }

    private String gigInDays(@Nullable String iso) {
        java.util.Date d = parseIso(iso);
        if (d == null) return "";
        long days = (d.getTime() - System.currentTimeMillis()) / 86400000L;
        if (days <= 0) return getString(R.string.ndlb_gigs_today);
        if (days == 1) return getString(R.string.ndlb_gigs_tomorrow);
        return getString(R.string.ndlb_gigs_in_days, (int) days);
    }

    private static String nz(@Nullable String s) {
        return s == null ? "" : s;
    }

    private String gigSub(NdlbGigEvent e) {
        StringBuilder sb = new StringBuilder();
        NdlbGigVenue v = e.getVenue();
        if (v != null && !v.getLabel().isEmpty()) sb.append(v.getLabel());
        if (e.getDistanceKm() != null) {
            sb.append(sb.length() > 0 ? " · " : "")
                    .append(String.format(java.util.Locale.US, "%.1f km", e.getDistanceKm()));
        }
        if (!TextUtils.isEmpty(e.getKind())) {
            sb.append(sb.length() > 0 ? " · " : "").append(e.getKind());
        }
        return sb.toString();
    }

    /** One list row: day + title, venue · km · kind, the library-match line, tap opens the detail. */
    private View gigRow(final NdlbGigEvent e) {
        String when = gigTime(e.getStart());
        String day = gigDay(e.getStart());
        String prefix = day.isEmpty() ? "" : (when.isEmpty() ? day : day + " " + when) + " · ";
        LinearLayout r = row(prefix + nz(e.getTitle()), gigSub(e), null);
        if (!TextUtils.isEmpty(e.getImage())) r.addView(thumb(e.getImage(), 56), 0);
        // Owner (2026-12-31): the price reads as the row's trailing column, beside the text
        // (title / venue / in-library), not as its own line under the thumbnail.
        TextView pv = gigPriceView(e, 13f, true);
        if (pv != null) {
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.leftMargin = dp(8);
            pv.setLayoutParams(plp);
            pv.setGravity(Gravity.END);
            pv.setSingleLine(true);
            r.addView(pv);
        }
        List<String> owned = e.getMatch() == null ? null : e.getMatch().getOwned();
        if (owned != null && !owned.isEmpty()) {
            TextView m = new TextView(ctx);
            m.setText(getString(R.string.ndlb_gigs_in_library, TextUtils.join(", ", owned)));
            m.setTextSize(12f);
            m.setTextColor(accent());
            m.setPadding(dp(2), 0, 0, dp(2));
            LinearLayout text = textColumnOf(r);
            if (text != null) text.addView(m);
        }
        r.setOnClickListener(v -> openGig(e));
        return r;
    }

    /** The weight-1 text column of a {@link #row} (title + sub), so a line can join it. */
    @Nullable
    private LinearLayout textColumnOf(LinearLayout r) {
        for (int i = 0; i < r.getChildCount(); i++) {
            View v = r.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            if (lp != null && lp.weight > 0) return (LinearLayout) v;
        }
        return null;
    }

    private void openGig(final NdlbGigEvent item) {
        stopPreview();
        // Remember where the list/calendar was: closing the event puts the page back there
        // (the row the user tapped must still be under his thumb).
        gigsReturnScroll = scrollView == null ? 0 : scrollView.getScrollY();
        clear();
        gigDetailOpen = true;
        page = NdlbViews.GIGS;
        refreshChrome();
        final int gen = pageGen;
        content.addView(gigHead(nz(item.getTitle())));
        content.addView(gigDetail(item));
        if (scrollView != null) scrollView.scrollTo(0, 0);
        final String id = nz(item.getId());
        if (id.isEmpty()) return;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbGigEvent> out = NdlbApi.INSTANCE.gigEvent(ctx, id);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbGigEvent full = ok(out);
                if (full == null) return;   // the row's own detail stays on screen
                clear();
                content.addView(gigHead(nz(full.getTitle())));
                content.addView(gigDetail(full));
            });
        });
    }

    /**
     * Close the opened event and put the gigs view back where it was: the same List|Calendar
     * view, the same month and picked day, the same rows and the same scroll position. Both the
     * in-page Back and the system Back go through here (they used to call renderGigs(), which
     * reset the month, the day pick and the loaded rows — so an opened event could not be left
     * without losing your place).
     */
    private void closeGigDetail() {
        gigDetailOpen = false;
        gigsScrollTarget = gigsReturnScroll;
        gigsReturnScroll = 0;
        renderGigs();
    }

    private LinearLayout gigHead(String title) {
        LinearLayout head = row(title, "", getString(R.string.ndlb_back));
        TextView back = actionOf(head);
        if (back != null) back.setOnClickListener(v -> closeGigDetail());
        return head;
    }

    /** Event detail: meta line, venue + map, lineup with library flags, tickets, links, ICS. */
    private LinearLayout gigDetail(final NdlbGigEvent e) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);

        StringBuilder meta = new StringBuilder();
        if (!TextUtils.isEmpty(e.getKind())) meta.append(e.getKind());
        String day = gigDay(e.getStart());
        if (!day.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(day);
        String t1 = gigTime(e.getStart());
        String t2 = gigTime(e.getEnd());
        if (!t1.isEmpty()) {
            String range = Boolean.TRUE.equals(e.getAllDay()) ? "" : (t2.isEmpty() ? t1 : t1 + " – " + t2);
            if (!range.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(range);
        }
        String in = gigInDays(e.getStart());
        if (!in.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(in);
        if (meta.length() > 0) {
            TextView mv = new TextView(ctx);
            mv.setText(meta.toString());
            mv.setTextSize(13f);
            mv.setAlpha(0.8f);
            box.addView(mv);
        }

        NdlbGigVenue v = e.getVenue();
        if (v != null) {
            if (!TextUtils.isEmpty(v.getName())) {
                TextView vn = new TextView(ctx);
                vn.setText(v.getName());
                vn.setTextSize(15f);
                vn.setPadding(0, dp(6), 0, 0);
                box.addView(vn);
            }
            StringBuilder line = new StringBuilder();
            if (!TextUtils.isEmpty(v.getAddress())) line.append(v.getAddress());
            String city = v.getCity() == null ? "" : v.getCity();
            String country = v.getCountry() == null ? "" : v.getCountry();
            String place = (city + (country.isEmpty() ? "" : " " + country)).trim();
            if (!place.isEmpty()) line.append(line.length() > 0 ? ", " : "").append(place);
            if (e.getDistanceKm() != null) {
                line.append(line.length() > 0 ? " · " : "")
                        .append(String.format(java.util.Locale.US, "%.1f km", e.getDistanceKm()));
            }
            if (line.length() > 0) {
                TextView lv = new TextView(ctx);
                lv.setText(line.toString());
                lv.setTextSize(12f);
                lv.setAlpha(0.7f);
                box.addView(lv);
            }
            if (v.getLat() != null && v.getLon() != null) {
                TextView map = actionText(getString(R.string.ndlb_gigs_map));
                map.setTextSize(13f);
                final String geo = "geo:" + v.getLat() + "," + v.getLon();
                map.setOnClickListener(x -> openUrl(geo));
                box.addView(map);
            }
        }
        // Ticket price as its own row (owner, 2026-12-21): cheapest..dearest across the ticket
        // links, coloured green (cheap) to red (dear), shown when any source carries a price.
        GigPrice gp = gigPriceOf(e);
        if (gp != null) {
            LinearLayout pr = row(getString(R.string.ndlb_gigs_price), "", null);
            TextView pv = new TextView(ctx);
            pv.setText(gp.text);
            pv.setTextSize(15f);
            pv.setTextColor(priceColor(gp.min));
            pv.setTypeface(pv.getTypeface(), Typeface.BOLD);
            pr.addView(pv);
            box.addView(pr);
        }
        // A bigger event picture in the detail view (was a 140 dp thumb next to the text).
        if (!TextUtils.isEmpty(e.getImage())) {
            ImageView hero = new ImageView(ctx);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
            hlp.topMargin = dp(8);
            hlp.bottomMargin = dp(4);
            hero.setLayoutParams(hlp);
            hero.setScaleType(ImageView.ScaleType.CENTER_CROP);
            NdlbImages.load(ctx, hero, e.getImage());
            box.addView(hero);
        }

        List<NdlbGigLineup> lineup = e.getLineup();
        if (lineup != null && !lineup.isEmpty()) {
            TextView lh = new TextView(ctx);
            lh.setText(getString(R.string.ndlb_gigs_lineup, lineup.size()));
            lh.setTextSize(14f);
            lh.setTypeface(lh.getTypeface(), Typeface.BOLD);
            lh.setPadding(0, dp(10), 0, dp(2));
            box.addView(lh);
            for (NdlbGigLineup a : lineup) {
                String sub = Boolean.TRUE.equals(a.getOwned()) ? getString(R.string.ndlb_in_library)
                        : Boolean.TRUE.equals(a.getAdjacent()) ? "adjacent to your library" : "";
                LinearLayout ar = row(nz(a.getName()), sub, null);
                if (Boolean.TRUE.equals(a.getOwned()) || Boolean.TRUE.equals(a.getAdjacent())) {
                    ar.setOnClickListener(x -> openArtistByName(nz(a.getName())));
                }
                box.addView(ar);
            }
        } else if (e.getLineupCount() != null && e.getLineupCount() > 0) {
            TextView lh = new TextView(ctx);
            lh.setText(getString(R.string.ndlb_gigs_lineup, e.getLineupCount()));
            lh.setTextSize(13f);
            lh.setAlpha(0.7f);
            box.addView(lh);
        }

        NdlbGigLinks links = e.getLinks();
        if (links != null) {
            if (links.getTickets() != null && !links.getTickets().isEmpty()) {
                TextView th = new TextView(ctx);
                th.setText(getString(R.string.ndlb_gigs_tickets));
                th.setTextSize(14f);
                th.setTypeface(th.getTypeface(), Typeface.BOLD);
                th.setPadding(0, dp(10), 0, dp(2));
                box.addView(th);
                for (NdlbGigTicket tk : links.getTickets()) {
                    StringBuilder sub = new StringBuilder();
                    if (tk.getPriceMin() != null || tk.getPriceMax() != null) {
                        String cur = tk.getCurrency() == null ? "" : " " + tk.getCurrency();
                        if (tk.getPriceMin() != null && tk.getPriceMax() != null
                                && !tk.getPriceMin().equals(tk.getPriceMax())) {
                            sub.append(String.format(java.util.Locale.US, "%.0f–%.0f", tk.getPriceMin(), tk.getPriceMax())).append(cur);
                        } else {
                            double p = tk.getPriceMin() != null ? tk.getPriceMin() : tk.getPriceMax();
                            sub.append(String.format(java.util.Locale.US, "%.0f", p)).append(cur);
                        }
                    }
                    if (Boolean.TRUE.equals(tk.getSoldOut())) {
                        sub.append(sub.length() > 0 ? " · " : "").append(getString(R.string.ndlb_gigs_sold_out));
                    }
                    LinearLayout tr = row(TextUtils.isEmpty(tk.getVendor()) ? "Tickets" : tk.getVendor(),
                            sub.toString(), null);
                    final String url = tk.getUrl();
                    tr.setOnClickListener(x -> openUrl(url));
                    box.addView(tr);
                }
            }
            if (!TextUtils.isEmpty(links.getEvent())) {
                TextView a = actionText(getString(R.string.ndlb_gigs_event_page));
                a.setTextSize(13f);
                final String url = links.getEvent();
                a.setOnClickListener(x -> openUrl(url));
                box.addView(a);
            }
            if (!TextUtils.isEmpty(links.getSite())) {
                TextView a = actionText(getString(R.string.ndlb_gigs_site));
                a.setTextSize(13f);
                final String url = links.getSite();
                a.setOnClickListener(x -> openUrl(url));
                box.addView(a);
            }
        }
        // One page, every listing: when several sources know the same event (the gigs service
        // folds a cross-source duplicate into one row), open the rest of them from here instead
        // of hunting for the event on the other site.
        List<NdlbGigSource> srcs = e.getSources();
        if (srcs != null && srcs.size() > 1) {
            java.util.Set<String> seenUrls = new java.util.HashSet<>();
            if (links != null) {
                if (!TextUtils.isEmpty(links.getEvent())) seenUrls.add(links.getEvent());
                if (!TextUtils.isEmpty(links.getSite())) seenUrls.add(links.getSite());
                if (links.getTickets() != null) {
                    for (NdlbGigTicket tk : links.getTickets()) {
                        if (!TextUtils.isEmpty(tk.getUrl())) seenUrls.add(tk.getUrl());
                    }
                }
            }
            List<NdlbGigSource> extra = new java.util.ArrayList<>();
            for (NdlbGigSource s : srcs) {
                if (s == null || TextUtils.isEmpty(s.getUrl())) continue;
                if (seenUrls.add(s.getUrl())) extra.add(s);
            }
            if (!extra.isEmpty()) {
                TextView sh = new TextView(ctx);
                sh.setText(getString(R.string.ndlb_gigs_sources, extra.size()));
                sh.setTextSize(14f);
                sh.setTypeface(sh.getTypeface(), Typeface.BOLD);
                sh.setPadding(0, dp(10), 0, dp(2));
                box.addView(sh);
                for (NdlbGigSource s : extra) {
                    String nm = TextUtils.isEmpty(s.getSource()) ? "Source" : s.getSource();
                    LinearLayout sr = row(nm, "", null);
                    final String url = s.getUrl();
                    sr.setOnClickListener(x -> openUrl(url));
                    box.addView(sr);
                }
            }
        }
        if (!TextUtils.isEmpty(e.getDescription())) {
            TextView d = new TextView(ctx);
            d.setText(e.getDescription());
            d.setTextSize(12f);
            d.setAlpha(0.7f);
            d.setPadding(0, dp(8), 0, 0);
            box.addView(d);
        }
        String ics = NdlbApi.INSTANCE.gigsIcsUrl(ctx, nz(e.getId()));
        if (!TextUtils.isEmpty(ics)) {
            TextView a = actionText(getString(R.string.ndlb_gigs_ics));
            a.setTextSize(13f);
            final String url = ics;
            a.setOnClickListener(x -> openUrl(url));
            box.addView(a);
        }
        return box;
    }

    /** A ticket price: the display text and the cheapest figure that drives the colour. */
    private static final class GigPrice {
        final String text;
        final double min;

        GigPrice(String text, double min) {
            this.text = text;
            this.min = min;
        }
    }

    /**
     * Green (cheap) to red (dear) for a ticket price: 0 € green, 100 € and up red. A 0 with no
     * higher bound means "price unknown / sold out" (Lippu.fi sends 0.0 there) and is dropped as no
     * price at all.
     */
    private static int priceColor(double eur) {
        float f = (float) Math.max(0.0, Math.min(1.0, eur / 100.0));
        return android.graphics.Color.HSVToColor(new float[]{(1f - f) * 120f, 0.82f, 0.70f});
    }

    /** "20-25 EUR" / "20 EUR" from the ticket links, or null when no source knows a price. */
    @Nullable
    private static GigPrice gigPriceOf(@Nullable NdlbGigEvent e) {
        if (e == null || e.getLinks() == null || e.getLinks().getTickets() == null) return null;
        Double min = null;
        Double max = null;
        String cur = "";
        for (NdlbGigTicket tk : e.getLinks().getTickets()) {
            if (tk == null) continue;
            if (tk.getPriceMin() == null && tk.getPriceMax() == null) continue;
            double a = tk.getPriceMin() != null ? tk.getPriceMin() : tk.getPriceMax();
            double b = tk.getPriceMax() != null ? tk.getPriceMax() : tk.getPriceMin();
            if (a <= 0 && b <= 0) continue;      // 0 / 0 is unknown, not a free ticket
            if (a <= 0) a = b;
            if (b < a) b = a;
            min = min == null ? a : Math.min(min, a);
            max = max == null ? b : Math.max(max, b);
            if (TextUtils.isEmpty(cur) && !TextUtils.isEmpty(tk.getCurrency())) cur = tk.getCurrency();
        }
        if (min == null || max == null) return null;
        String sym = "EUR".equalsIgnoreCase(cur) ? "\u20ac" : (TextUtils.isEmpty(cur) ? "" : cur + " ");
        String text = Math.abs(min - max) < 0.01
                ? String.format(java.util.Locale.US, "%.0f", min) + " " + sym
                : String.format(java.util.Locale.US, "%.0f\u2013%.0f", min, max) + " " + sym;
        return new GigPrice(text.trim(), min);
    }

    /** The coloured price badge, or null when the event carries no price (most do not). */
    @Nullable
    private TextView gigPriceView(@Nullable NdlbGigEvent e, float size, boolean bold) {
        GigPrice p = gigPriceOf(e);
        if (p == null) return null;
        TextView tv = new TextView(ctx);
        tv.setText(p.text);
        tv.setTextSize(size);
        tv.setTextColor(priceColor(p.min));
        if (bold) tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
        return tv;
    }

    /** Open an external link (event page, ticket shop, map, ICS) in whatever app answers. */
    private void openUrl(@Nullable String url) {
        if (TextUtils.isEmpty(url)) return;
        try {
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            toast(getString(R.string.ndlb_link_failed));
        }
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private static <T> T ok(@Nullable NdlbOutcome<T> outcome) {
        if (outcome instanceof NdlbOutcome.Ok) return ((NdlbOutcome.Ok<T>) outcome).getValue();
        return null;
    }
}
