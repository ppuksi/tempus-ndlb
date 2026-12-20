package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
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
 * Discover rows write and offers Play through the app's own player for each one.
 */
public final class NdlbDownloads {
    private static final String PREF_FETCHED = "ndlb_fetched";
    /** One worker for the album fetches the "Just added" rows start. */
    private static final java.util.concurrent.ExecutorService EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();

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
                LinearLayout r = new LinearLayout(ctx);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView t = new TextView(ctx);
                // The stored key is lowercased (NdlbText.fetchKey); title-case it back for the screen.
                t.setText(pretty(title));
                t.setTextSize(15f);
                t.setMaxLines(2);
                col.addView(t);
                if (!TextUtils.isEmpty(artist)) {
                    TextView s = new TextView(ctx);
                    s.setText(pretty(artist));
                    s.setTextSize(12f);
                    s.setAlpha(0.7f);
                    col.addView(s);
                }
                r.addView(col);
                TextView act = new TextView(ctx);
                act.setText(ctx.getString(R.string.ndlb_play));
                act.setTextSize(14f);
                act.setTypeface(act.getTypeface(), Typeface.BOLD);
                act.setPadding(dp(ctx, 10), dp(ctx, 6), 0, dp(ctx, 6));
                act.setOnClickListener(v -> NdlbPlay.play(ctx, artist, title));
                r.addView(act);
                box.addView(r);
            }
        }
        attachRecent(ctx, box);
        capBox(ctx, sv, box);
    }

    /**
     * "Just added to your library": the newest library albums (title, artist · N tracks · year,
     * Play = play the album). Moved here from the Discover landing page (owner, 2026-12-20):
     * Discover keeps the charts + DJ sets + New &amp; fresh rails, Downloads carries the library
     * additions.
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
            final NdlbOutcome<NdlbRecent> out = NdlbApi.INSTANCE.recent(ctx, 5);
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
                if (recent == null || recent.getAlbums() == null || recent.getAlbums().isEmpty()) return;
                int shown = 0;
                for (NdlbRecentAlbum ra : recent.getAlbums()) {
                    if (shown++ >= 5) break;
                    StringBuilder sub = new StringBuilder();
                    if (!TextUtils.isEmpty(ra.getArtist())) sub.append(ra.getArtist());
                    if (ra.getSongCount() != null && ra.getSongCount() > 1) {
                        sub.append(sub.length() > 0 ? " · " : "").append(ra.getSongCount()).append(" tracks");
                    }
                    if (ra.getYear() != null && ra.getYear() > 0) {
                        sub.append(sub.length() > 0 ? " · " : "").append(ra.getYear());
                    }
                    LinearLayout r = new LinearLayout(ctx);
                    r.setOrientation(LinearLayout.HORIZONTAL);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView t = new TextView(ctx);
                    t.setText(ra.getTitle() == null ? "" : ra.getTitle());
                    t.setTextSize(15f);
                    t.setMaxLines(2);
                    col.addView(t);
                    if (sub.length() > 0) {
                        TextView s = new TextView(ctx);
                        s.setText(sub.toString());
                        s.setTextSize(12f);
                        s.setAlpha(0.7f);
                        col.addView(s);
                    }
                    r.addView(col);
                    if (!TextUtils.isEmpty(ra.getAlbumId())) {
                        final String albumId = ra.getAlbumId();
                        final String albumLabel = ra.getTitle() == null ? "" : ra.getTitle();
                        TextView act = new TextView(ctx);
                        act.setText(ctx.getString(R.string.ndlb_play));
                        act.setTextSize(14f);
                        act.setTypeface(act.getTypeface(), Typeface.BOLD);
                        act.setPadding(dp(ctx, 10), dp(ctx, 6), 0, dp(ctx, 6));
                        act.setOnClickListener(v -> playAlbum(ctx, albumId, albumLabel));
                        r.addView(act);
                    }
                    box.addView(r);
                }
                // the box just grew: cap it again so upstream's list keeps its height
                ViewGroup.LayoutParams lp = ((ViewGroup) box.getParent()).getLayoutParams();
                if (lp != null) capBox(ctx, (ScrollView) box.getParent(), box);
            });
        });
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

    /** Cap the box at 40 % of the screen height when it is taller. */
    private static void capBox(final Context ctx, final ScrollView sv, final LinearLayout box) {
        box.post(() -> {
            int max = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.40f);
            if (box.getHeight() > max) {
                ViewGroup.LayoutParams lp = sv.getLayoutParams();
                if (lp != null) {
                    lp.height = max;
                    sv.setLayoutParams(lp);
                }
            }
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
