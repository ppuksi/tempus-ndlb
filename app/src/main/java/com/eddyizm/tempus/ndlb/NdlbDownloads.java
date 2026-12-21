package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.eddyizm.tempus.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * The bridge half of the Downloads tab: what the Discover tab fetched for you.
 *
 * Upstream Tempus lists offline copies saved by its own downloader; this fork fetches through the
 * bridge, so the tab stayed empty even after a dozen tracks had landed (owner, 2026-12-20: "Downloads
 * and discover both feel flat and super empty"). This section reads the `ndlb_fetched` keys the
 * Discover rows write and offers the golden play button through the app's own player for each one.
 *
 * "Latest tracks" shows the TRACKS the bridge's `GET /recent` reports (`tracks[]`: songId, title,
 * artist, album, albumId): the album list alone printed the same album title over and over for
 * single-track releases — on the phone it read as "album name only" (owner, 2026-12-21). The album
 * rows stay as the fallback for a bridge that does not send `tracks`.
 */
public final class NdlbDownloads {
    private static final String PREF_FETCHED = "ndlb_fetched";
    /** One worker for the album fetches the "Just added" rows start. */
    private static final java.util.concurrent.ExecutorService EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    /** Rows drawn on "Latest tracks" (the bridge caps /recent at 40 albums; 60 tracks covers it). */
    private static final int RECENT_ROWS_CAP = 60;

    private NdlbDownloads() {
    }

    public static void attach(final Context ctx, final LinearLayout container) {
        if (ctx == null || container == null) return;
        container.removeAllViews();
        Set<String> keys = ctx.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE)
                .getStringSet("keys", null);
        List<String> list = new ArrayList<>(keys == null ? Collections.<String>emptyList() : keys);
        Collections.sort(list, String.CASE_INSENSITIVE_ORDER);

        // Upstream's Downloads root is a plain vertical LinearLayout whose RecyclerView takes
        // weight=1; an uncapped list of fetches filled the screen and squeezed upstream's own list
        // to zero height (cassandra D5, 2026-12-20). The section scrolls in its own box, capped
        // at 40 % of the screen.
        final ScrollView sv = new ScrollView(ctx);
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);
        // Fill the space the page gives the container and scroll as one page (no 40 % cap: the
        // owner wants Latest tracks visible, not cut off mid-screen).
        sv.setFillViewport(true);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(sv);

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
        } else {
            for (String key : list) {
                int bar = key.indexOf('|');
                final String artist = bar < 0 ? "" : key.substring(0, bar);
                final String title = bar < 0 ? key : key.substring(bar + 1);
                // The stored key is lowercased (NdlbText.fetchKey); title-case it back for the screen.
                box.addView(trackRow(ctx, pretty(title), pretty(artist),
                        v -> NdlbPlay.play(ctx, artist, title)));
            }
        }
        attachRecent(ctx, box);
    }

    /**
     * "Latest tracks": the newest library additions as the bridge's `tracks[]` rows — track title,
     * "artist · album" underneath, the golden play button plays THAT track by its songId
     * (`playById`; falls back to the name search). Album rows (`albums[]`, artist · N tracks · year,
     * Play = play the album) only when the bridge sent no tracks. Moved here from the Discover
     * landing page (owner, 2026-12-20): Discover keeps the charts + DJ sets + New &amp; fresh rails,
     * Downloads carries the library additions.
     */
    private static void attachRecent(final Context ctx, final LinearLayout box) {
        TextView head = new TextView(ctx);
        head.setText(ctx.getString(R.string.ndlb_recent_title));
        head.setTextSize(16f);
        head.setTypeface(head.getTypeface(), Typeface.BOLD);
        head.setPadding(0, dp(ctx, 12), 0, dp(ctx, 4));
        box.addView(head);
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        EXECUTOR.execute(() -> {
            // The owner (2026-12-20): the Downloads front was too thin at 5; show the latest 20
            // additions (bridge /recent caps at 40, cache keyed by limit).
            final NdlbOutcome<NdlbRecent> out = NdlbApi.INSTANCE.recent(ctx, 20);
            if (!(out instanceof NdlbOutcome.Ok)) {
                main.post(() -> {
                    TextView none = new TextView(ctx);
                    none.setText(ctx.getString(R.string.ndlb_discover_no_hits));
                    none.setTextSize(13f);
                    none.setAlpha(0.7f);
                    box.addView(none);
                });
                return;
            }
            final NdlbRecent recent = (NdlbRecent) ((NdlbOutcome.Ok<?>) out).getValue();
            main.post(() -> {
                if (recent == null) return;
                List<NdlbRecentTrack> tracks = recent.getTracks();
                if (tracks != null && !tracks.isEmpty()) {
                    int shown = 0;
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
                        box.addView(trackRow(ctx, title, sub.toString(),
                                v -> NdlbPlay.playById(ctx, t.getSongId(), artist, title)));
                    }
                    return;
                }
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
                                v -> playAlbum(ctx, albumId, albumLabel)));
                    }
                }
                // the box just grew: nothing to cap, the page scrolls as one
            });
        });
    }

    /** "Armin van Buuren; Avalan" (Navidrome credit separator) -> "Armin van Buuren, Avalan". */
    private static String credits(String artist) {
        return artist == null ? "" : artist.replace("; ", ", ").replace(';', ',');
    }

    /**
     * One Downloads row: title + subtitle on the left, the round golden play button on the right.
     * The row itself is a tap target too (the whole row plays, like the Discover track rows).
     */
    private static LinearLayout trackRow(final Context ctx, String title, String sub,
                                         final View.OnClickListener onPlay) {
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

    /** Play a library album through the app's own player: getAlbum → startQueue. */
    private static void playAlbum(final Context ctx, final String albumId, final String label) {
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        EXECUTOR.execute(() -> {
            java.util.List<com.eddyizm.tempus.subsonic.models.Child> songs = null;
            try {
                retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                        com.eddyizm.tempus.App.getSubsonicClientInstance(false).getBrowsingClient()
                                .getAlbum(albumId).execute();
                if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null
                        && r.body().getSubsonicResponse().getAlbum() != null) {
                    songs = r.body().getSubsonicResponse().getAlbum().getSongs();
                }
            } catch (Throwable t) {
                android.util.Log.w("NdlbDownloads", "album fetch failed: " + t);
            }
            final java.util.List<com.eddyizm.tempus.subsonic.models.Child> list = songs;
            main.post(() -> {
                if (list == null || list.isEmpty()) {
                    android.widget.Toast.makeText(ctx,
                            ctx.getString(R.string.ndlb_play_not_found, label),
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                    com.eddyizm.tempus.service.MediaManager.startQueue(
                            ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                                    .getMediaBrowserListenableFuture(), list, 0);
                    if (ctx instanceof com.eddyizm.tempus.ui.activity.MainActivity) {
                        ((com.eddyizm.tempus.ui.activity.MainActivity) ctx).setBottomSheetInPeek(true);
                    }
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
