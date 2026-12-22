package com.eddyizm.tempus.ndlb;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.eddyizm.tempus.R;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Remix variants of the track that is playing right now (the owner's spot on the player screen,
 * next to the bitrate chip, 2026-12-19; also opened from the track menu's "Remixes" row).
 *
 * The bridge's `GET /remixes?title=&artist=` is a Deezer *text* search, so it happily returns
 * other artists' songs that merely share the words ("Nothing But You" -> "Nothing Here but You
 * (Uone & Jamie Stevens Remix)" by Beacon Bloom). Rows are therefore filtered on the BASE title
 * (brackets dropped, lowercased) before they are shown: only actual variants of this track survive.
 * A variant by another remixer is kept (that is what a remix is); a different song is not.
 *
 * The bridge answers `{pending: true, items: []}` while it fans out its seven sources in the
 * background (a cold look takes up to ~45 s). The dialog used to print "No remix variants found"
 * on that answer, which is exactly what the owner saw for "Man On The Run" (2026-12-22). It now
 * says it is still searching, re-asks every 4 s, and carries a reload glyph in the title that
 * forces a fresh fan-out (`refresh=1`) for when the stored answer is empty or stale.
 *
 * Row actions are the shared glyphs (owner, 2026-12-21): grey play = 30 s preview, grey download
 * icon = Fetch, round golden play button = already in the library (plays it).
 */
public final class NdlbRemixDialog {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** `pending` answers re-asked this many times, 4 s apart (100 s: a cold fan-out is ~45-70 s). */
    private static final int PENDING_TRIES = 25;
    private static final long PENDING_RETRY_MS = 4000L;

    private NdlbRemixDialog() {
    }

    public static void show(final Context ctx, final String artist, final String title) {
        if (ctx == null || TextUtils.isEmpty(title)) return;
        final Session s = new Session(ctx, artist, title);

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(s.list);

        s.dialog = new AlertDialog.Builder(ctx)
                .setCustomTitle(s.header())
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        s.previewer = new NdlbPreviewer(ctx);
        // The rows live in this dialog's own view tree: dismissing it detaches them, and
        // NdlbFetches drops a watcher whose view is gone, so the job keeps running (and still
        // lands, with the screen's own notice) without touching a dead row.
        s.dialog.setOnDismissListener(d -> {
            s.dismissed = true;
            s.previewer.release();
        });
        s.reload.setOnClickListener(v -> s.load(true));
        s.dialog.show();
        s.load(false);
    }

    /** One open dialog: the request, the retry counter and the views it paints into. */
    private static final class Session {
        final Context ctx;
        final LinearLayout list;
        final String artist;
        final String title;
        final String searchArtist;
        final int pad;
        ImageView reload;
        AlertDialog dialog;
        NdlbPreviewer previewer;
        boolean dismissed;
        boolean loading;
        int attempt;

        Session(Context ctx, String artist, String title) {
            this.ctx = ctx;
            this.artist = artist;
            this.title = title;
            // The search query is the FIRST artist only: Navidrome hands a whole credit line
            // ("Armin van Buuren • Avalan", "A; B"), and a text search with the joined string
            // matches nothing — that is how this dialog could answer "No remix variants found"
            // for a track that has eight (owner, 2026-12-22).
            this.searchArtist = NdlbText.firstArtist(artist);
            this.pad = dp(ctx, 16);
            this.list = new LinearLayout(ctx);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(pad, pad, pad, pad);
        }

        /** The dialog title with the reload glyph: forces a fresh fan-out (`refresh=1`). */
        android.view.View header() {
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView headTitle = new TextView(ctx);
            headTitle.setText(R.string.ndlb_remixes);
            headTitle.setTextSize(19f);
            headTitle.setTypeface(headTitle.getTypeface(), Typeface.BOLD);
            headTitle.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(headTitle);

            reload = new ImageView(ctx);
            reload.setImageResource(R.drawable.ic_refresh);
            reload.setColorFilter(accentColor(ctx));
            int hit = dp(ctx, 12);
            reload.setPadding(hit, hit, hit, hit);
            reload.setContentDescription(ctx.getString(R.string.ndlb_remixes_reload));
            reload.setBackgroundResource(android.R.drawable.list_selector_background);
            head.addView(reload);

            FrameLayout wrap = new FrameLayout(ctx);
            wrap.setPadding(dp(ctx, 22), dp(ctx, 16), dp(ctx, 12), dp(ctx, 4));
            wrap.addView(head);
            return wrap;
        }

        /** Ask the bridge. {@code force} skips its stored answer and fans the seven sources out now. */
        void load(final boolean force) {
            if (dismissed || loading) return;
            loading = true;
            if (force) attempt = 0;
            reload.setAlpha(0.4f);
            showLine(ctx.getString(R.string.ndlb_discover_searching));
            EXECUTOR.execute(() -> {
                final NdlbOutcome<NdlbRemixes> out =
                        NdlbApi.INSTANCE.remixes(ctx, title, searchArtist, 12, force);
                MAIN.post(() -> {
                    if (dismissed) return;
                    loading = false;
                    reload.setAlpha(1f);
                    onAnswer(out);
                });
            });
        }

        private void onAnswer(NdlbOutcome<NdlbRemixes> out) {
            NdlbRemixes rm = null;
            if (out instanceof NdlbOutcome.Ok) rm = ((NdlbOutcome.Ok<NdlbRemixes>) out).getValue();
            List<NdlbRemixItem> kept = new ArrayList<>();
            if (rm != null && rm.getItems() != null) {
                for (NdlbRemixItem it : rm.getItems()) {
                    // The endpoint is a text search, so it returns other artists' songs that
                    // merely share the words. The admission rule is NdlbText.remixMatches
                    // (unit-tested) and takes the FULL credit line, while the SEARCH above gets
                    // only the primary credit (audit M1, 2026-12-21: using the reduced string on
                    // both sides admitted any same-artist title that merely starts with ours).
                    if (NdlbText.remixMatches(artist, title, it.getTitle(), it.getArtist())) {
                        kept.add(it);
                    }
                }
            }
            if (kept.isEmpty()) {
                // The bridge is still fanning out: NOT "no remixes". Re-ask until it answers or
                // the tries run out (owner, 2026-12-22: "Man On The Run shows absolutely nothing").
                if (rm != null && Boolean.TRUE.equals(rm.getPending())) {
                    if (attempt < PENDING_TRIES) {
                        attempt++;
                        showPending();
                        MAIN.postDelayed(() -> load(false), PENDING_RETRY_MS);
                        return;
                    }
                    // Still pending after 100 s: say so, and point at the reload glyph instead
                    // of claiming there are no remixes.
                    showLine(ctx.getString(R.string.ndlb_remixes_still));
                    return;
                }
                if (rm == null) {
                    showLine(NdlbUi.describe(out));
                    return;
                }
                showLine(ctx.getString(R.string.ndlb_remixes_none));
                return;
            }
            list.removeAllViews();
            for (final NdlbRemixItem it : kept) list.addView(row(it));
        }

        private void showLine(String text) {
            list.removeAllViews();
            TextView t = new TextView(ctx);
            t.setText(text);
            t.setAlpha(0.75f);
            list.addView(t);
        }

        private void showPending() {
            showLine(ctx.getString(R.string.ndlb_remixes_pending));
        }

        private LinearLayout row(final NdlbRemixItem it) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, pad / 2, 0, pad / 2);

            LinearLayout text = new LinearLayout(ctx);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView t = new TextView(ctx);
            t.setText(it.getTitle() == null ? "" : it.getTitle());
            t.setTextSize(14f);
            text.addView(t);
            TextView a = new TextView(ctx);
            StringBuilder sub = new StringBuilder(it.getArtist() == null ? artist : it.getArtist());
            if (it.getDurationMs() != null && it.getDurationMs() > 0) {
                // The length is the one thing that tells an 8:40 club mix from a 3:00 radio
                // edit of the same title (owner, 2026-12-19: "it doesn't look how long is
                // the song").
                int secs = it.getDurationMs() / 1000;
                sub.append(" · ").append(secs / 60).append(":").append(String.format("%02d", secs % 60));
            }
            a.setText(sub.toString());
            a.setTextSize(11f);
            a.setAlpha(0.7f);
            text.addView(a);
            row.addView(text);

            final String rowArtist = it.getArtist() == null ? artist : it.getArtist();
            final String rowTitle = it.getTitle() == null ? "" : it.getTitle();

            // Grey play glyph: audition the variant before fetching it. The bridge's
            // /remixes rows carry deezerId + a signed preview URL like the charts do.
            if (!TextUtils.isEmpty(it.getPreview()) || !TextUtils.isEmpty(it.getDeezerId())) {
                final TextView pv = new TextView(ctx);
                NdlbActions.previewPlay(ctx, pv);
                pv.setOnClickListener(v -> previewer.previewDeezer(ctx, it.getDeezerId(),
                        it.getPreview(), pv));
                row.addView(pv);
            }

            final TextView act = new TextView(ctx);
            act.setTextSize(13f);
            act.setTypeface(act.getTypeface(), Typeface.BOLD);
            final boolean inLib = Boolean.TRUE.equals(it.getOwned())
                    || NdlbFetched.isFetched(ctx, rowArtist, rowTitle);
            final double wantSec = it.getDurationMs() == null || it.getDurationMs() <= 0
                    ? 0.0 : it.getDurationMs() / 1000.0;
            if (inLib) {
                // In the library = plays it (was a dead "In library" label).
                NdlbActions.goldPlay(ctx, act);
                act.setOnClickListener(v -> play(ctx, rowArtist, rowTitle, it.getSongId()));
                row.setOnClickListener(v -> play(ctx, rowArtist, rowTitle, it.getSongId()));
            } else if (attachFetch(ctx, act, row, rowArtist, rowTitle, wantSec)) {
                // in flight: the row shows the lane's live status (NdlbFetches)
            } else if (NdlbSettings.INSTANCE.canPost(ctx)) {
                NdlbActions.dlIcon(ctx, act);
                act.setOnClickListener(v -> fetch(ctx, act, row, rowArtist, rowTitle, wantSec));
            } else {
                NdlbActions.dlIcon(ctx, act);
                act.setAlpha(0.4f);
                act.setEnabled(false);
            }
            row.addView(act);
            return row;
        }
    }

    private static int accentColor(Context ctx) {
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true)) {
            if (tv.resourceId != 0) return androidx.core.content.ContextCompat.getColor(ctx, tv.resourceId);
            return tv.data;
        }
        return 0xFF888888;
    }

    /** Play a variant that is already in the library (by songId when the row carries it). */
    private static void play(final Context ctx, final String artist, final String title,
                             final String songId) {
        if (!TextUtils.isEmpty(songId)) NdlbPlay.playById(ctx, songId, artist, title);
        else NdlbPlay.play(ctx, artist, title);
    }

    /**
     * Paint the row with the live state of an in-flight fetch for (artist,title) and subscribe it
     * to the process-wide registry (NdlbFetches), so the dialog shows the same "Queued…" /
     * "Downloading…" the charts do. Returns false when nothing is in flight.
     */
    private static boolean attachFetch(final Context ctx, final TextView act,
                                       @Nullable final LinearLayout row,
                                       final String artist, final String title,
                                       final double wantSec) {
        NdlbFetches.RowWatch w = new NdlbFetches.RowWatch() {
            @Override
            public void status(@Nullable String status) {
                NdlbActions.fetching(ctx, act, status);
            }

            @Override
            public void landed(NdlbTrackJob job) {
                markPlayable(ctx, act, row, artist, title);
            }

            @Override
            public void failed(@Nullable String reason) {
                NdlbActions.resetDl(ctx, act);
                act.setOnClickListener(v -> fetch(ctx, act, row, artist, title, wantSec));
            }
        };
        return NdlbFetches.attach(ctx, act, artist, title, w);
    }

    /**
     * POST /track for one variant; NdlbFetches owns the poll to a terminal state, the prefs mark
     * and the "landed" notice. A second tap on the same variant joins the running job.
     */
    private static void fetch(final Context ctx, final TextView act,
                              final LinearLayout row,
                              final String rowArtist, final String rowTitle,
                              final double wantSec) {
        NdlbFetches.start(ctx, rowArtist, rowTitle, wantSec, rowArtist, rowTitle);
        attachFetch(ctx, act, row, rowArtist, rowTitle, wantSec);
    }

    /** The row just landed in the library: golden play button, and the row plays too. */
    private static void markPlayable(final Context ctx, final TextView act, final LinearLayout row,
                                     final String artist, final String title) {
        NdlbActions.goldPlay(ctx, act);
        act.setEnabled(true);
        act.setOnClickListener(v -> NdlbPlay.play(ctx, artist, title));
        if (row != null) row.setOnClickListener(v -> NdlbPlay.play(ctx, artist, title));
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
