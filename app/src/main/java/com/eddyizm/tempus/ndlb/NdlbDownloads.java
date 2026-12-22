package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.eddyizm.tempus.App;
import com.eddyizm.tempus.R;
import com.eddyizm.tempus.provider.AlbumArtContentProvider;
import com.eddyizm.tempus.subsonic.models.AlbumID3;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.util.Constants;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The bridge half of the Downloads tab: what the Discover tab fetched for you, and the newest
 * things in the library — four sub-tabs, as the owner asked (2026-12-21):
 *
 *   Bridge  — the tracks the bridge fetched for you (`ndlb_fetched`), played by the golden button
 *   Tracks  — the newest library additions (`GET /recent` tracks[]): track name + artist · album
 *   Albums  — the newest library albums as a cover grid; tapping one opens the album page
 *   DJ sets — the DJ sets the library holds (`GET /dj-sets`) as a cover grid; tapping one opens
 *             its album page (single-track sets play through the same page's first row)
 *
 * Covers: library cover ids ("al-…") are NOT URLs — the app's { @link AlbumArtContentProvider }
 * serves them; a plain Glide.load(id) failed into the song placeholder (the odd note glyph in
 * front of some library rows, owner 2026-12-21).
 */
public final class NdlbDownloads {
    private static final String PREF_FETCHED = "ndlb_fetched";
    /** One worker for the bridge reads this page starts. */
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Rows drawn on "Tracks" (the bridge caps /recent at 40 albums; 60 tracks covers it). */
    private static final int RECENT_ROWS_CAP = 60;
    private static final int GRID_COLS = 3;
    private static final int GRID_CAP = 24;

    private static final String TAB_BRIDGE = "bridge";
    private static final String TAB_TRACKS = "tracks";
    private static final String TAB_ALBUMS = "albums";
    private static final String TAB_DJSETS = "djsets";
    // Tracks in front, Bridge last (owner, 2026-12-21: "Tracks should be the front one.
    // And bridge should be moved to right").
    private static final String[] TABS = {TAB_TRACKS, TAB_ALBUMS, TAB_DJSETS, TAB_BRIDGE};

    /** Which sub-tab was open last (kept for the process, not a persisted pref). */
    private static String selectedTab = TAB_TRACKS;

    private NdlbDownloads() {
    }

    public static void attach(final Context ctx, final LinearLayout container) {
        if (ctx == null || container == null) return;
        container.removeAllViews();

        final HorizontalScrollView tabBar = new HorizontalScrollView(ctx);
        final LinearLayout tabs = new LinearLayout(ctx);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.addView(tabs);
        container.addView(tabBar);

        // The page scrolls as one (no 40 % cap: the owner wants the rows visible, not cut off).
        final ScrollView sv = new ScrollView(ctx);
        sv.setFillViewport(true);
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        // Room for the bottom nav + the peek player bar: without it the last tracks sat behind
        // them and could not be scrolled clear (owner, 2026-12-22: "the menus and active song
        // eats the bottom tracks").
        box.setPadding(0, 0, 0, NdlbUi.bottomReserve(ctx));
        sv.setClipToPadding(false);
        sv.addView(box);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(sv);

        final TextView[] chips = new TextView[TABS.length];
        for (int i = 0; i < TABS.length; i++) {
            final String key = TABS[i];
            TextView chip = new TextView(ctx);
            chip.setText(tabLabel(ctx, key));
            chip.setTextSize(15f);
            chip.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
            chip.setTag(key);
            chip.setOnClickListener(v -> {
                selectedTab = key;
                paintTabs(ctx, chips);
                renderTab(ctx, box, key);
            });
            chips[i] = chip;
            tabs.addView(chip);
        }
        paintTabs(ctx, chips);
        renderTab(ctx, box, selectedTab);
    }

    private static String tabLabel(Context ctx, String key) {
        switch (key) {
            case TAB_BRIDGE:
                return ctx.getString(R.string.ndlb_dl_tab_bridge);
            case TAB_ALBUMS:
                return ctx.getString(R.string.ndlb_dl_tab_albums);
            case TAB_DJSETS:
                return ctx.getString(R.string.ndlb_dl_tab_djsets);
            default:
                return ctx.getString(R.string.ndlb_dl_tab_tracks);
        }
    }

    private static void paintTabs(Context ctx, TextView[] chips) {
        int accent = accent(ctx);
        for (TextView c : chips) {
            boolean on = String.valueOf(c.getTag()).equals(selectedTab);
            c.setTypeface(c.getTypeface(), on ? Typeface.BOLD : Typeface.NORMAL);
            c.setAlpha(on ? 1f : 0.55f);
            c.setTextColor(accent);
        }
    }

    private static int accent(Context ctx) {
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(androidx.appcompat.R.attr.colorAccent, tv, true)) {
            return tv.data;
        }
        return 0xFF4FC3F7;
    }

    private static void renderTab(Context ctx, LinearLayout box, String key) {
        box.removeAllViews();
        switch (key == null ? "" : key) {
            case TAB_BRIDGE:
                renderBridge(ctx, box);
                break;
            case TAB_ALBUMS:
                renderAlbums(ctx, box);
                break;
            case TAB_DJSETS:
                renderDjSets(ctx, box);
                break;
            default:
                renderTracks(ctx, box);
                break;
        }
    }

    /* ---------- Bridge: the tracks Discover fetched for you ---------- */

    private static void renderBridge(final Context ctx, final LinearLayout box) {
        Set<String> keys = ctx.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE)
                .getStringSet("keys", null);
        List<String> list = new ArrayList<>(keys == null ? Collections.<String>emptyList() : keys);
        Collections.sort(list, String.CASE_INSENSITIVE_ORDER);

        TextView head = new TextView(ctx);
        head.setText(ctx.getString(R.string.ndlb_downloads_title, list.size()));
        head.setTextSize(16f);
        head.setTypeface(head.getTypeface(), Typeface.BOLD);
        head.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));
        box.addView(head);

        if (list.isEmpty()) {
            TextView none = new TextView(ctx);
            none.setText(ctx.getString(R.string.ndlb_downloads_none));
            none.setTextSize(13f);
            none.setAlpha(0.7f);
            none.setPadding(0, 0, 0, dp(ctx, 8));
            box.addView(none);
            return;
        }
        final List<NdlbPlay.Row> rows = new ArrayList<>();
        for (String key : list) {
            int bar = key.indexOf('|');
            final String artist = bar < 0 ? "" : key.substring(0, bar);
            final String title = bar < 0 ? key : key.substring(bar + 1);
            // The stored key is lowercased (NdlbText.fetchKey); title-case it back for the screen.
            // The visible list is the queue: tapping a row plays it and walks the rows around it.
            final int at = rows.size();
            rows.add(new NdlbPlay.Row(null, artist, title));
            box.addView(trackRow(ctx, pretty(title), pretty(artist),
                    v -> NdlbPlay.playList(ctx, rows, at), artist, NdlbDownloads.pretty(title), null));
        }
    }

    /* ---------- Tracks: the newest library additions (tracks[]) ---------- */

    private static void renderTracks(final Context ctx, final LinearLayout box) {
        TextView head = new TextView(ctx);
        head.setText(ctx.getString(R.string.ndlb_recent_title));
        head.setTextSize(16f);
        head.setTypeface(head.getTypeface(), Typeface.BOLD);
        head.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));
        box.addView(head);
        EXECUTOR.execute(() -> {
            // The owner (2026-12-20): the Downloads front was too thin at 5; show the latest 20
            // additions (bridge /recent caps at 40, cache keyed by limit).
            final NdlbOutcome<NdlbRecent> out = NdlbApi.INSTANCE.recent(ctx, 20, false);
            if (!(out instanceof NdlbOutcome.Ok)) {
                MAIN.post(() -> {
                    TextView none = new TextView(ctx);
                    none.setText(ctx.getString(R.string.ndlb_discover_no_hits));
                    none.setTextSize(13f);
                    none.setAlpha(0.7f);
                    box.addView(none);
                });
                return;
            }
            final NdlbRecent recent = (NdlbRecent) ((NdlbOutcome.Ok<?>) out).getValue();
            MAIN.post(() -> {
                if (recent == null) return;
                List<NdlbRecentTrack> tracks = recent.getTracks();
                if (tracks != null && !tracks.isEmpty()) {
                    int shown = 0;
                    // The visible list is the queue (owner, 2026-12-22): top row first, bottom last.
                    final List<NdlbPlay.Row> rows = new ArrayList<>();
                    for (final NdlbRecentTrack t : tracks) {
                        // skip before the cap: a null element or an empty title must not eat a row
                        // of the 60 (audit M5, 2026-12-21)
                        if (t == null) continue;
                        String title = t.getTitle() == null ? "" : t.getTitle();
                        if (TextUtils.isEmpty(title)) continue;
                        if (shown++ >= RECENT_ROWS_CAP) break;
                        StringBuilder sub = new StringBuilder();
                        if (!TextUtils.isEmpty(t.getArtist())) sub.append(credits(t.getArtist()));
                        if (!TextUtils.isEmpty(t.getAlbum())) {
                            sub.append(sub.length() > 0 ? " · " : "").append(t.getAlbum());
                        }
                        final String artist = t.getArtist() == null ? "" : t.getArtist();
                        final int at = rows.size();
                        rows.add(new NdlbPlay.Row(t.getSongId(), artist, title));
                        box.addView(trackRow(ctx, title, sub.toString(),
                                v -> NdlbPlay.playList(ctx, rows, at),
                                artist, title, t.getSongId()));
                    }
                    return;
                }
                // A bridge that sends no tracks: the album rows are the fallback list.
                List<NdlbRecentAlbum> albums = recent.getAlbums();
                if (albums == null || albums.isEmpty()) return;
                int shown = 0;
                for (final NdlbRecentAlbum ra : albums) {
                    if (shown++ >= 20) break;
                    StringBuilder sub = new StringBuilder();
                    if (!TextUtils.isEmpty(ra.getArtist())) sub.append(credits(ra.getArtist()));
                    if (ra.getSongCount() != null && ra.getSongCount() > 1) {
                        sub.append(sub.length() > 0 ? " · " : "").append(ra.getSongCount()).append(" tracks");
                    }
                    if (ra.getYear() != null && ra.getYear() > 0) {
                        sub.append(sub.length() > 0 ? " · " : "").append(ra.getYear());
                    }
                    final String albumId = ra.getAlbumId();
                    final String albumLabel = ra.getTitle() == null ? "" : ra.getTitle();
                    if (TextUtils.isEmpty(albumId)) {
                        box.addView(plainRow(ctx, albumLabel, sub.toString()));
                    } else {
                        box.addView(trackRow(ctx, albumLabel, sub.toString(),
                                v -> openAlbum(ctx, albumId, albumLabel)));
                    }
                }
            });
        });
    }

    /* ---------- Albums: the newest library albums as a cover grid ---------- */

    private static void renderAlbums(final Context ctx, final LinearLayout box) {
        TextView head = new TextView(ctx);
        head.setText(ctx.getString(R.string.ndlb_dl_albums_title));
        head.setTextSize(16f);
        head.setTypeface(head.getTypeface(), Typeface.BOLD);
        head.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));
        box.addView(head);
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRecent> out = NdlbApi.INSTANCE.recent(ctx, 20, false);
            final NdlbRecent recent = out instanceof NdlbOutcome.Ok
                    ? ((NdlbRecent) ((NdlbOutcome.Ok<?>) out).getValue()) : null;
            MAIN.post(() -> {
                List<NdlbRecentAlbum> albums = recent == null ? null : recent.getAlbums();
                if (albums == null || albums.isEmpty()) {
                    TextView none = new TextView(ctx);
                    none.setText(recent == null ? ctx.getString(R.string.ndlb_discover_no_hits)
                            : ctx.getString(R.string.ndlb_dl_albums_none));
                    none.setTextSize(13f);
                    none.setAlpha(0.7f);
                    box.addView(none);
                    return;
                }
                GridLayout grid = grid(ctx);
                int shown = 0;
                for (final NdlbRecentAlbum ra : albums) {
                    if (ra == null || TextUtils.isEmpty(ra.getAlbumId())) continue;
                    if (shown++ >= GRID_CAP) break;
                    String sub = ra.getArtist() == null ? "" : credits(ra.getArtist());
                    final String albumId = ra.getAlbumId();
                    final String albumLabel = ra.getTitle() == null ? "" : ra.getTitle();
                    // the bridge now carries `cover`; fall back to the album id, which Navidrome's
                    // getCoverArt also answers (owner, 2026-12-21: grid squares were blank)
                    String coverId = TextUtils.isEmpty(ra.getCover()) ? albumId : ra.getCover();
                    grid.addView(cell(ctx, coverId, albumLabel, sub,
                            v -> openAlbum(ctx, albumId, albumLabel)));
                }
                box.addView(grid);
            });
        });
    }

    /* ---------- DJ sets: the library's sets as a cover grid ---------- */

    private static void renderDjSets(final Context ctx, final LinearLayout box) {
        TextView head = new TextView(ctx);
        head.setText(ctx.getString(R.string.ndlb_dl_djsets_title));
        head.setTextSize(16f);
        head.setTypeface(head.getTypeface(), Typeface.BOLD);
        head.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));
        box.addView(head);
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbDjSets> out = NdlbApi.INSTANCE.djSets(ctx, 200, false);
            final NdlbDjSets sets = out instanceof NdlbOutcome.Ok
                    ? (NdlbDjSets) ((NdlbOutcome.Ok<?>) out).getValue() : null;
            MAIN.post(() -> {
                List<NdlbDjSet> items = sets == null ? null : sets.getItems();
                if (items == null || items.isEmpty()) {
                    TextView none = new TextView(ctx);
                    none.setText(sets == null ? ctx.getString(R.string.ndlb_discover_no_hits)
                            : ctx.getString(R.string.ndlb_dl_djsets_none));
                    none.setTextSize(13f);
                    none.setAlpha(0.7f);
                    box.addView(none);
                    return;
                }
                // Newest first: year, then the library create time (the newest additions on top).
                List<NdlbDjSet> sorted = new ArrayList<>(items);
                Collections.sort(sorted, (a, b) -> {
                    int ya = a.getYear() == null ? 0 : a.getYear();
                    int yb = b.getYear() == null ? 0 : b.getYear();
                    if (ya != yb) return Integer.compare(yb, ya);
                    return String.valueOf(b.getCreated()).compareToIgnoreCase(String.valueOf(a.getCreated()));
                });
                GridLayout grid = grid(ctx);
                int shown = 0;
                for (NdlbDjSet d : sorted) {
                    if (d == null) continue;
                    if (shown++ >= GRID_CAP) break;
                    // a DJ-set album usually has no embedded art: pass the album id so Navidrome
                    // serves its placeholder instead of the whole row being dropped (2026-12-21)
                    String coverId = TextUtils.isEmpty(d.getCover()) ? d.getAlbumId() : d.getCover();
                    String name = d.getName() == null ? "" : d.getName();
                    String sub = (d.getArtist() == null ? "" : d.getArtist())
                            + (d.getYear() != null && d.getYear() > 0 ? " · " + d.getYear() : "");
                    final String albumId = d.getAlbumId();
                    final String artist = d.getArtist() == null ? "" : d.getArtist();
                    grid.addView(cell(ctx, coverId, name, sub, v -> {
                        if (!TextUtils.isEmpty(albumId)) openAlbum(ctx, albumId, name);
                        else NdlbPlay.play(ctx, artist, name);
                    }));
                }
                box.addView(grid);
            });
        });
    }

    /* ---------- grid helpers ---------- */

    private static GridLayout grid(Context ctx) {
        GridLayout g = new GridLayout(ctx);
        g.setColumnCount(GRID_COLS);
        g.setPadding(0, dp(ctx, 4), 0, dp(ctx, 8));
        return g;
    }

    /** One cover cell: square picture, title (2 lines), subtitle; the whole cell is the tap target. */
    private static LinearLayout cell(final Context ctx, String coverId, String title, String sub,
                                     final View.OnClickListener onClick) {
        LinearLayout cell = new LinearLayout(ctx);
        cell.setOrientation(LinearLayout.VERTICAL);
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 8));
        cell.setLayoutParams(lp);

        ImageView iv = new ImageView(ctx);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 100)));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!TextUtils.isEmpty(coverId)) {
            NdlbImages.load(ctx, iv, coverId);
        }
        cell.addView(iv);

        TextView t = new TextView(ctx);
        t.setText(title == null ? "" : title);
        t.setTextSize(13f);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        cell.addView(t);

        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(ctx);
            s.setText(sub);
            s.setTextSize(11f);
            s.setAlpha(0.7f);
            s.setMaxLines(1);
            s.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(s);
        }
        cell.setOnClickListener(onClick);
        return cell;
    }

    /** "Armin van Buuren; Avalan" (Navidrome credit separator) -> "Armin van Buuren, Avalan". */
    private static String credits(String artist) {
        return artist == null ? "" : artist.replace("; ", ", ").replace(';', ',');
    }

    /* ---------- rows ---------- */

    /**
     * One Downloads row: title + subtitle on the left, the round golden play button on the right.
     * The row itself is a tap target too (the whole row plays, like the Discover track rows).
     */
    private static LinearLayout trackRow(final Context ctx, String title, String sub,
                                         final View.OnClickListener onPlay) {
        return trackRow(ctx, title, sub, onPlay, null, null, null);
    }

    /**
     * Same row, with the 3-dot track menu to the right of the golden play button when
     * menuArtist/menuTitle are given (a track row; album rows pass null and stay as they were).
     */
    private static LinearLayout trackRow(final Context ctx, String title, String sub,
                                         final View.OnClickListener onPlay,
                                         @Nullable String menuArtist, @Nullable String menuTitle,
                                         @Nullable String songId) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(ctx);
        t.setText(title == null ? "" : title);
        t.setTextSize(15f);
        t.setMaxLines(2);
        col.addView(t);
        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(ctx);
            s.setText(sub);
            s.setTextSize(12f);
            s.setAlpha(0.7f);
            s.setMaxLines(2);
            col.addView(s);
        }
        r.addView(col);
        TextView act = new TextView(ctx);
        act.setTextSize(14f);
        act.setTypeface(act.getTypeface(), Typeface.BOLD);
        NdlbActions.goldPlay(ctx, act);
        act.setOnClickListener(onPlay);
        r.addView(act);
        if (!TextUtils.isEmpty(menuTitle)) {
            r.addView(NdlbActions.menuButton(ctx, songId,
                    menuArtist == null ? "" : menuArtist, menuTitle));
        }
        r.setOnClickListener(onPlay);
        return r;
    }

    /** A row with no action (a fallback album that carries no id to play). */
    private static LinearLayout plainRow(final Context ctx, String title, String sub) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        TextView t = new TextView(ctx);
        t.setText(title == null ? "" : title);
        t.setTextSize(15f);
        t.setMaxLines(2);
        r.addView(t);
        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(ctx);
            s.setText(sub);
            s.setTextSize(12f);
            s.setAlpha(0.7f);
            r.addView(s);
        }
        return r;
    }

    /**
     * Open a library album's own page (the normal library view): getAlbum → AlbumPageFragment with
     * the album as ALBUM_OBJECT, exactly as the library's album list does.
     */
    private static void openAlbum(final Context ctx, final String albumId, final String label) {
        EXECUTOR.execute(() -> {
            AlbumID3 album = null;
            try {
                retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                        App.getSubsonicClientInstance(false).getBrowsingClient()
                                .getAlbum(albumId).execute();
                if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null
                        && r.body().getSubsonicResponse().getAlbum() != null) {
                    album = r.body().getSubsonicResponse().getAlbum();
                }
            } catch (Throwable t) {
                android.util.Log.w("NdlbDownloads", "album fetch failed: " + t);
            }
            final AlbumID3 al = album;
            MAIN.post(() -> {
                if (al == null) {
                    Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found, label),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (ctx instanceof MainActivity) {
                    Bundle b = new Bundle();
                    b.putParcelable(Constants.ALBUM_OBJECT, al.strippedForNav());
                    ((MainActivity) ctx).navController.navigate(R.id.albumPageFragment, b);
                }
            });
        });
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** "armin van buuren" -> "Armin Van Buuren" (the stored fetch key is lowercased). */
    static String pretty(@Nullable String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        boolean up = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(up ? Character.toUpperCase(c) : c);
            up = c == ' ' || c == '(' || c == '[' || c == '-' || c == '/' || c == '&';
        }
        return sb.toString();
    }
}
