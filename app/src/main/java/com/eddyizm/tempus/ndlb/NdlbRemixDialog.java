package com.eddyizm.tempus.ndlb;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.eddyizm.tempus.R;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Remix variants of the track that is playing right now (the owner's spot on the player screen,
 * next to the bitrate chip, 2026-12-19).
 *
 * The bridge's `GET /remixes?title=&artist=` is a Deezer *text* search, so it happily returns
 * other artists' songs that merely share the words ("Nothing But You" -> "Nothing Here but You
 * (Uone & Jamie Stevens Remix)" by Beacon Bloom). Rows are therefore filtered on the BASE title
 * (brackets dropped, lowercased) before they are shown: only actual variants of this track survive.
 * A variant by another remixer is kept (that is what a remix is); a different song is not.
 *
 * Row actions are the shared glyphs (owner, 2026-12-21): grey play = 30 s preview, grey download
 * icon = Fetch, round golden play button = already in the library (plays it).
 */
public final class NdlbRemixDialog {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private NdlbRemixDialog() {
    }

    public static void show(final Context ctx, final String artist, final String title) {
        if (ctx == null || TextUtils.isEmpty(title)) return;
        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 16);
        list.setPadding(pad, pad, pad, pad);

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(list);

        final AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle(R.string.ndlb_remixes)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        final NdlbPreviewer previewer = new NdlbPreviewer(ctx);
        // The rows live in this dialog's own view tree: dismissing it detaches them, and
        // NdlbFetches drops a watcher whose view is gone, so the job keeps running (and still
        // lands, with the screen's own notice) without touching a dead row.
        dialog.setOnDismissListener(d -> previewer.release());
        dialog.show();

        TextView loading = new TextView(ctx);
        loading.setText(R.string.ndlb_discover_searching);
        list.addView(loading);

        EXECUTOR.execute(() -> {
            // Navidrome credit lines are "Artist; Featured": the semicolon-joined string matches
            // nothing in a text search, so the primary credit is what gets sent.
            final String searchArtist = NdlbText.primaryCredit(artist);
            final NdlbOutcome<NdlbRemixes> out = NdlbApi.INSTANCE.remixes(ctx, title, searchArtist, 12);
            MAIN.post(() -> {
                list.removeAllViews();
                NdlbRemixes rm = null;
                if (out instanceof NdlbOutcome.Ok) rm = ((NdlbOutcome.Ok<NdlbRemixes>) out).getValue();
                List<NdlbRemixItem> kept = new ArrayList<>();
                if (rm != null && rm.getItems() != null) {
                    for (NdlbRemixItem it : rm.getItems()) {
                        // The endpoint is a Deezer TEXT search, so it returns other artists' songs
                        // that merely share the words. The admission rule is NdlbText.remixMatches
                        // (unit-tested) and takes the FULL credit line, while the SEARCH above gets
                        // only the primary credit (audit M1, 2026-12-21: using the reduced string on
                        // both sides admitted any same-artist title that merely starts with ours).
                        if (NdlbText.remixMatches(artist, title, it.getTitle(), it.getArtist())) {
                            kept.add(it);
                        }
                    }
                }
                if (kept.isEmpty()) {
                    TextView none = new TextView(ctx);
                    none.setText(R.string.ndlb_remixes_none);
                    none.setAlpha(0.7f);
                    list.addView(none);
                    return;
                }
                for (final NdlbRemixItem it : kept) {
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
                    list.addView(row);
                }
            });
        });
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
                                       @androidx.annotation.Nullable final LinearLayout row,
                                       final String artist, final String title,
                                       final double wantSec) {
        NdlbFetches.RowWatch w = new NdlbFetches.RowWatch() {
            @Override
            public void status(@androidx.annotation.Nullable String status) {
                NdlbActions.fetching(ctx, act, status);
            }

            @Override
            public void landed(NdlbTrackJob job) {
                markPlayable(ctx, act, row, artist, title);
            }

            @Override
            public void failed(@androidx.annotation.Nullable String reason) {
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
