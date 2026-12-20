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
    private static final String[] GENRES = {
            "all", "trance", "dance", "house", "tech-house", "techno", "electro", "hardstyle",
            "drum-and-bass", "dubstep", "hardcore", "pop", "rock", "rap", "rnb", "alternative",
            "jazz", "metal", "soul", "blues", "folk", "reggae", "classical", "latin",
            "spotify-global", "spotify-finland"
    };

    private Context ctx;
    private LinearLayout content;
    private EditText query;
    private volatile boolean destroyed;
    private Runnable typeSearch;
    private MediaPlayer preview;
    private String previewUrl;
    private NdlbArtistHit lastArtist;
    private TextView previewNow;

    @Nullable
    @Override
    public View onCreateView(@NonNull android.view.LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        ctx = requireContext();
        destroyed = false;   // the fragment can come back after onDestroyView (back stack)
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        // The peek player bar (136dp) and the bottom nav overlay the bottom of this fragment: with
        // only a 16dp bottom pad the last row of any list sits behind them and cannot be scrolled
        // into view — on the device the "Show more mixes" link was literally unreachable.
        int reserve = pad + getResources().getDimensionPixelSize(R.dimen.bottom_sheet_behavior_peek_height)
                + dp(56);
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
        root.addView(searchRow);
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

        // Genre chips: one row, horizontally scrollable.
        HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        LinearLayout chips = new LinearLayout(ctx);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (String g : GENRES) {
            TextView chip = new TextView(ctx);
            chip.setText(g.equals("all") ? getString(R.string.ndlb_charts_all) : g);
            chip.setTextSize(13f);
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setTextColor(accent());
            chip.setOnClickListener(v -> loadChart(g));
            chips.addView(chip);
        }
        chipScroll.addView(chips);
        root.addView(chipScroll);

        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content);
        loadFrontPage();
        return scroll;
    }

    @Override
    public void onDestroyView() {
        destroyed = true;
        pageGen++;
        NdlbApi.cancelPageReads();
        stopPreview();
        super.onDestroyView();
    }

    private void stopPreview() {
        stopPreview(true);
    }

    /** Stop whatever is playing or preparing; `restoreLabel` leaves a pending row's label alone. */
    private void stopPreview(boolean restoreLabel) {
        MediaPlayer old = preview;
        preview = null;
        previewUrl = null;
        if (old != null) {
            try {
                old.setOnPreparedListener(null);
                old.setOnCompletionListener(null);
                old.setOnErrorListener(null);
                old.release();
            } catch (Exception ignored) {
            }
        }
        if (restoreLabel && previewNow != null) {
            previewNow.setText(getString(R.string.ndlb_preview));
        }
        if (restoreLabel) previewNow = null;
    }

    /**
     * 30 s Deezer preview: play/stop toggle, ONE audio at a time.
     *
     * The player is claimed BEFORE prepareAsync (cassandra HIGH, 2026-12-19): with the claim inside
     * onPrepared a second tap could not stop a still-preparing first one -> two audios, one
     * untracked, both labels lying. Same row stops; another row kills the previous player first.
     */
    /** Pause whatever the app is playing (the MediaBrowser) before a preview starts. */
    private void pauseAppPlayback() {
        try {
            if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaBrowser> fut =
                        ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx).getMediaBrowserListenableFuture();
                if (fut != null) {
                    fut.addListener(() -> {
                        try {
                            if (fut.isDone()) fut.get().pause();
                        } catch (Exception ignored) {
                        }
                    }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
                }
            }
        } catch (Exception ignored) {
            // never block a preview on the player's state
        }
    }

    private void togglePreview(final String key, final String url, final TextView action) {
        if (TextUtils.isEmpty(url) && TextUtils.isEmpty(key)) return;
        if (key != null && key.equals(previewUrl)) {
            stopPreview();
            return;
        }
        if (previewNow != null && previewNow != action) {
            previewNow.setText(getString(R.string.ndlb_preview));
        }
        stopPreview(false);
        // Owner, 2026-12-19: the preview ran on top of the app's own playback -> two audio feeds.
        // Pause the MediaBrowser first, so only one thing is ever audible.
        pauseAppPlayback();
        previewUrl = key != null ? key : url;
        previewNow = action;
        action.setText(getString(R.string.ndlb_preview_stop));
        final MediaPlayer mp = new MediaPlayer();
        preview = mp;
        try {
            mp.setDataSource(ctx, Uri.parse(url));
            mp.setOnPreparedListener(pr -> {
                if (destroyed || preview != pr) {
                    try {
                        pr.release();
                    } catch (Exception ignored) {
                    }
                    return;
                }
                pr.start();
            });
            mp.setOnCompletionListener(pr -> stopPreview());
            mp.setOnErrorListener((pr, what, extra) -> {
                stopPreview();
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            stopPreview();
            toast(getString(R.string.ndlb_preview_failed));
        }
    }

    /**
     * A chart row's Preview: the `/charts` URL is a signed Deezer link that expires in ~15 min, so
     * ask the bridge for a fresh one (`GET /preview?deezerId=`, another lane added it while this was
     * being built) and fall back to the embedded URL.
     */
    private void previewChartItem(final NdlbChartItem it, final TextView action) {
        final String embedded = it.getPreview() == null ? "" : it.getPreview();
        final String deezerId = it.getDeezerId() == null ? "" : it.getDeezerId();
        final String key = "dz:" + deezerId;
        if (key.equals(previewUrl)) {
            stopPreview();
            return;
        }
        if (TextUtils.isEmpty(deezerId)) {
            togglePreview(embedded, embedded, action);
            return;
        }
        action.setText(getString(R.string.ndlb_discover_searching));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbPreview> out = NdlbApi.INSTANCE.freshPreview(ctx, deezerId);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbPreview pv = ok(out);
                String url = pv != null && !TextUtils.isEmpty(pv.getPreview()) ? pv.getPreview() : embedded;
                if (TextUtils.isEmpty(url)) {
                    action.setText(getString(R.string.ndlb_preview));
                    return;
                }
                togglePreview(key, url, action);
            });
        });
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
            Glide.with(ctx).load(url).into(iv);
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

    private static final String PREF_FETCHED = "ndlb_fetched";

    private boolean isFetched(String artist, String title) {
        if (TextUtils.isEmpty(title)) return false;
        java.util.Set<String> set = ctx.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE)
                .getStringSet("keys", null);
        return set != null && set.contains(NdlbText.fetchKey(artist, title));
    }

    private void markFetched(String artist, String title) {
        if (TextUtils.isEmpty(title)) return;
        android.content.SharedPreferences prefs = ctx.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE);
        java.util.Set<String> set = new java.util.HashSet<>(prefs.getStringSet("keys", new java.util.HashSet<>()));
        set.add(NdlbText.fetchKey(artist, title));
        prefs.edit().putStringSet("keys", new java.util.HashSet<>(set)).apply();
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

    /**
     * The Discover landing page: top 5 of a couple of charts, with a "See all" that opens the full
     * chart. The page used to be a black rectangle until you typed something (owner, 2026-12-19).
     */
    private void loadFrontPage() {
        if (TextUtils.isEmpty(NdlbSettings.INSTANCE.baseUrl(ctx))) return;
        final String[] genres = {"all", "trance", "house", "techno", "dance", "tech-house"};
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final java.util.LinkedHashMap<String, NdlbChart> loaded = new java.util.LinkedHashMap<>();
            final java.util.concurrent.atomic.AtomicReference<String> why =
                    new java.util.concurrent.atomic.AtomicReference<>("");
            for (String g : genres) {
                // A cancelled read (the page moved on, cancelPageReads) would otherwise be
                // followed by the next genre, each hanging until the timeout.
                if (gen != pageGen) return;
                NdlbOutcome<NdlbChart> out = NdlbApi.INSTANCE.charts(ctx, g, 5);
                NdlbChart c = ok(out);
                if (c != null && c.getItems() != null && !c.getItems().isEmpty()) {
                    loaded.put(g, c);
                } else if (why.get().isEmpty()) {
                    why.set(NdlbUi.describe(out));
                }
            }
            onPage(gen, () -> {
                if (destroyed || content.getChildCount() > 0) return;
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
                    return;
                }
                for (java.util.Map.Entry<String, NdlbChart> e : loaded.entrySet()) {
                    final String genre = e.getKey();
                    NdlbChart c = e.getValue();
                    LinearLayout head = row(c.getLabel() == null ? genre : c.getLabel(), "",
                            getString(R.string.ndlb_see_all));
                    TextView all = actionOf(head);
                    if (all != null) all.setOnClickListener(v -> loadChart(genre));
                    content.addView(head);
                    int rank = 0;
                    for (NdlbChartItem it : c.getItems()) {
                        rank++;
                        content.addView(chartRow(rank, it));
                    }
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
            TextView pv = actionText(getString(R.string.ndlb_preview));
            pv.setTextSize(12f);
            pv.setOnClickListener(v -> previewChartItem(it, pv));
            r.addView(pv);
        }
        TextView act = actionText(getString(R.string.ndlb_fetch));
        r.addView(act);
        boolean inLib = Boolean.TRUE.equals(it.getOwned()) || isFetched(artist, title);
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) {
            act.setVisibility(View.GONE);
        } else if (inLib) {
            bindPlayable(r, act, artist, title);
        } else if (canPost()) {
            act.setOnClickListener(v -> fetchTrack(artist, title, act, r, secsOf(it.getDurationMs())));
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
            TextView pv = actionText(getString(R.string.ndlb_preview));
            pv.setTextSize(12f);
            pv.setOnClickListener(v -> previewChartItem(it, pv));
            r.addView(pv);
        }
        TextView act = actionText(getString(R.string.ndlb_fetch));
        r.addView(act);
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        // /charts stamps `owned` on every row (live: For An Angel (PvD's E-Werk Club Mix) owned=true,
        // songId set). Chart rows used to read only the local fetched-prefs, so a track already in
        // the library offered Fetch — and tapping it sent tracklane hunting for a song on the disk.
        final boolean inLib = Boolean.TRUE.equals(it.getOwned()) || isFetched(artist, title);
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) {
            act.setVisibility(View.GONE);
        } else if (inLib) {
            bindPlayable(r, act, artist, title);
        } else if (canPost()) {
            act.setOnClickListener(v -> fetchTrack(artist, title, act, r, secsOf(it.getDurationMs())));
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
                else if (canPost()) fetchTrack(artist, title, act, r, secsOf(it.getDurationMs()));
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
            final NdlbOutcome<NdlbSearchResult> out = NdlbApi.INSTANCE.searchArtists(ctx, q, 8);
            final NdlbOutcome<NdlbTrackSearch> tracks = NdlbApi.INSTANCE.searchTracks(ctx, q, 12);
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
                        if (n >= 12) break;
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
        header(name);
        // Each block renders the moment its own call answers: a slow or hung /mixes (yt-dlp) must
        // not hold the albums and top songs hostage for a 150 s read timeout (cassandra, 2026-12-19).
        final boolean refreshNow = forceArtistRefresh;
        forceArtistRefresh = false;
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            // Cache-first on a normal open (the bridge holds the discography for days); only a tap
            // on the partial/unavailable notice forces a refresh, because that cached answer is
            // exactly what we are trying to replace (cassandra, .21 and .22 audits).
            final NdlbOutcome<NdlbArtistInfo> artOut = NdlbApi.INSTANCE.artistInfo(ctx, mbid, refreshNow);
            onPage(gen, () -> {
                if (destroyed) return;
                renderAlbums(mbid, name, artOut);
            });
        });
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTopSongs> topOut = NdlbApi.INSTANCE.topSongs(ctx, mbid, name, 10);
            onPage(gen, () -> {
                if (destroyed) return;
                if (ok(topOut) == null) {
                    android.util.Log.w(TAG, "top songs failed: " + NdlbUi.describe(topOut));
                }
                renderSongs(name, topOut);
            });
        });
        EXECUTOR.execute(() -> {
            // Library mixes: the sets already tagged in Navidrome (vera, 2026-12-19 — a mix is an
            // album under the DJ once ALBUMARTIST is the DJ and the genre says DJ Mix).
            final NdlbOutcome<NdlbLibMixes> libOut = NdlbApi.INSTANCE.libMixes(ctx, name, 10);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbLibMixes lm = ok(libOut);
                if (lm != null && lm.getItems() != null && !lm.getItems().isEmpty()) {
                    renderLibMixes(name, lm.getItems());
                }
            });
        });
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixes> mixOut = NdlbApi.INSTANCE.mixes(ctx, name, MIX_PAGE);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbMixes mixes = ok(mixOut);
                if (mixes != null && mixes.getItems() != null && !mixes.getItems().isEmpty()) {
                    renderMixes(name, mixes.getItems(), MIX_PAGE);
                }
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
                TextView act = actionText(getString(R.string.ndlb_fetch));
                r.addView(act);
                final boolean owned = Boolean.TRUE.equals(s.getOwned()) || isFetched(name, st);
                if (owned) {
                    bindPlayable(r, act, name, st);
                } else if (canPost()) {
                    act.setOnClickListener(v -> fetchTrack(name, st, act, r, secsOf(s.getDurationMs())));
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
                        else if (canPost()) fetchTrack(name, st, act, r, secsOf(s.getDurationMs()));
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

    private void loadChart(final String genre) {
        clear();
        header(getString(R.string.ndlb_charts_loading));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbChart> out = NdlbApi.INSTANCE.charts(ctx, genre, 50);
            onPage(gen, () -> {
                if (destroyed) return;
                clear();
                NdlbChart chart = ok(out);
                if (chart == null || chart.getItems() == null || chart.getItems().isEmpty()) {
                    String why = NdlbUi.describe(out);
                    if (chart == null && !why.isEmpty()) {
                        // A failed chart read is retryable; never print the transport error as the
                        // result text.
                        TextView again = actionText(getString(R.string.ndlb_section_unavailable, genre, why));
                        again.setTextSize(13f);
                        again.setOnClickListener(v -> loadChart(genre));
                        content.addView(again);
                    } else {
                        header(getString(R.string.ndlb_discover_no_hits));
                    }
                    return;
                }
                header(chart.getLabel() == null ? genre : chart.getLabel());
                int rank = 0;
                for (NdlbChartItem it : chart.getItems()) {
                    rank++;
                    content.addView(chartRow(rank, it));
                }
            });
        });
    }

    /** 6.5: album detail from `GET /release-group?mbid=` — cover, facts, Request, per-track Fetch. */
    private void showAlbum(final String albMbid, @Nullable final String title, final String artistName) {
        if (TextUtils.isEmpty(albMbid)) return;
        stopPreview();
        clear();
        TextView back = actionText(getString(R.string.ndlb_back));
        if (lastArtist != null) back.setOnClickListener(v -> showArtist(lastArtist));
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
                        TextView act = actionText(getString(R.string.ndlb_fetch));
                        r.addView(act);
                        if (Boolean.TRUE.equals(t.getOwned()) || isFetched(artistName, tt)) {
                            act.setText(getString(R.string.ndlb_play));
                            act.setTextColor(accent());
                            act.setOnClickListener(v -> playSong(artistName, tt));
                        } else if (canPost()) {
                            act.setOnClickListener(v -> fetchTrack(artistName, tt, act, null,
                                    secsOf(t.getLengthMs())));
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

    private static final int MIX_PAGE = 8;   // first page
    private static final int MIX_MORE = 25;  // mixlane caps at 25
    /** Tag on every view of the mixes section, so "Show more" can replace just that section. */
    private static final String MIX_TAG = "ndlb_mixes";

    private void renderMixes(final String artistName, final List<NdlbMixItem> items, final int requested) {
        TextView h = header(getString(R.string.ndlb_mixes));
        h.setTag(MIX_TAG);
        // Popular first: the mixlane answers in YouTube relevance order; views are the honest
        // proxy for "best / most popular set" (owner ask, 2026-12-19).
        List<NdlbMixItem> sorted = new java.util.ArrayList<>(items);
        java.util.Collections.sort(sorted, (x, y) -> Long.compare(
                y.getViews() == null ? 0L : y.getViews(), x.getViews() == null ? 0L : x.getViews()));
        for (NdlbMixItem m : sorted) {
            StringBuilder sub = new StringBuilder(m.getChannel() == null ? "" : m.getChannel());
            if (m.getDurationSec() != null && m.getDurationSec() > 0) {
                sub.append(sub.length() > 0 ? " · " : "").append(m.getDurationSec() / 3600).append("h")
                        .append(String.format("%02d", (m.getDurationSec() % 3600) / 60));
            }
            if (m.getViews() != null) {
                sub.append(sub.length() > 0 ? " · " : "").append(compactViews(m.getViews())).append(" views");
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
        // lane's cap (25), so the link must not reappear there.
        if (items.size() >= requested && requested < MIX_MORE) {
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
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixes> out = NdlbApi.INSTANCE.mixes(ctx, artistName, MIX_MORE);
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
                renderMixes(artistName, mixes.getItems(), MIX_MORE);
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

    /** Date, views, channel, description, and the Download action. */
    private void fillMix(final LinearLayout box, final TextView line, final String vid,
                         final NdlbMixMeta meta, final NdlbMixItem m) {
        String date = prettyDate(meta.getUploadDate());
        StringBuilder head = new StringBuilder();
        if (!TextUtils.isEmpty(date)) head.append(date);
        if (meta.getViews() != null && meta.getViews() > 0) {
            head.append(head.length() > 0 ? " · " : "").append(compactViews(meta.getViews())).append(" views");
        }
        if (!TextUtils.isEmpty(meta.getChannel())) {
            head.append(head.length() > 0 ? " · " : "").append(meta.getChannel());
        }
        line.setText(head.toString());
        line.setTextSize(13f);
        line.setOnClickListener(null);
        if (!TextUtils.isEmpty(meta.getDescription())) {
            TextView desc = actionText(meta.getDescription());
            desc.setTextSize(11f);
            desc.setClickable(false);
            box.addView(desc);
        }
        final TextView dl = actionText(getString(R.string.ndlb_mix_download));
        dl.setTextSize(13f);
        dl.setOnClickListener(v -> fetchMix(vid, dl));
        box.addView(dl);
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

    /** POST /mix-fetch then poll /mix-job until it lands (or fails). */
    private void fetchMix(final String vid, final TextView button) {
        button.setEnabled(false);
        button.setText(getString(R.string.ndlb_mix_downloading));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMixJob> out = NdlbApi.INSTANCE.mixFetch(ctx, vid);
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
        act.setText(getString(R.string.ndlb_play));
        act.setTextColor(accent());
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

    private void fetchTrack(final String artist, final String title, final TextView action,
                            @Nullable final LinearLayout row, final double wantSec) {
        action.setEnabled(false);
        action.setText(getString(R.string.ndlb_fetching));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.track(ctx, artist, title, wantSec);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbTrackJob job = ok(out);
                if (job != null && (Boolean.TRUE.equals(job.getAlready()) || "done".equals(job.getStatus()))) {
                    markFetched(artist, title);
                    if (row != null) bindPlayable(row, action, artist, title);
                    else {
                        action.setText(getString(R.string.ndlb_play));
                        action.setTextColor(accent());
                        action.setOnClickListener(v -> playSong(artist, title));
                    }
                    toastPlayable(getString(R.string.ndlb_fetched_as, landedName(job, title)),
                            () -> playSong(artist, title));
                    return;
                }
                if (job != null && job.getId() != null && !job.isTerminal()) {
                    poll(job.getId(), action, 0, row);
                    return;
                }
                action.setEnabled(true);
                action.setText(getString(R.string.ndlb_fetch));
                toast(getString(R.string.ndlb_request_failed, NdlbUi.describe(out)));
            });
        });
    }

    private void poll(final String jobId, final TextView action, final int attempt,
                      @Nullable final LinearLayout row) {
        if (destroyed || attempt >= 120) {   // 120 x 2.5 s = 5 min (a Fetch took 90 s on the emulator)
            if (!destroyed) {
                action.setEnabled(true);
                action.setText(getString(R.string.ndlb_fetch));
                toast(getString(R.string.ndlb_fetch_slow));
            }
            return;
        }
        // A poll belongs to a job, not to a page generation: a re-render while the Fetch runs
        // (e.g. a Request on the artist page) must not forget it (cassandra D3).
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.trackJob(ctx, jobId);
            MAIN.post(() -> {
                if (destroyed) return;
                NdlbTrackJob job = ok(out);
                if (job == null) {
                    if (NdlbOutcome.isNotFound(out)) {
                        action.setEnabled(true);
                        action.setText(getString(R.string.ndlb_fetch));
                        return;
                    }
                    poll(jobId, action, attempt + 1, row);
                    return;
                }
                if ("done".equals(job.getStatus())) {
                    String a = job.getArtist() == null ? "" : job.getArtist();
                    String t = job.getTitle() == null ? "" : job.getTitle();
                    markFetched(a, t);
                    if (row != null) bindPlayable(row, action, a, t);
                    else bindPlayable(new LinearLayout(ctx), action, a, t);
                    toastPlayable(getString(R.string.ndlb_fetched_as, landedName(job, "done")),
                            () -> playSong(job.getArtist() == null ? "" : job.getArtist(),
                                    job.getTitle() == null ? "" : job.getTitle()));
                } else if (job.isTerminal()) {
                    action.setEnabled(true);
                    action.setText(getString(R.string.ndlb_fetch));
                    toast(getString(R.string.ndlb_request_failed,
                            job.getError() != null ? job.getError() : String.valueOf(job.getStatus())));
                } else {
                    String st = job.getStatus() == null ? "" : job.getStatus();
                    action.setText(st.isEmpty() ? getString(R.string.ndlb_fetching)
                            : (st.substring(0, 1).toUpperCase() + st.substring(1) + "…"));
                    poll(jobId, action, attempt + 1, row);
                }
            });
        }), 2500);
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private static <T> T ok(@Nullable NdlbOutcome<T> outcome) {
        if (outcome instanceof NdlbOutcome.Ok) return ((NdlbOutcome.Ok<T>) outcome).getValue();
        return null;
    }
}
