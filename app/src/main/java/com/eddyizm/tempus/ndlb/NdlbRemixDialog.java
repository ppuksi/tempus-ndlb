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
import android.widget.Toast;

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
        // The rows live in this dialog's own view tree: once it is dismissed the poll chains must
        // stop touching them (audit M2, 2026-12-21: a poll could Toast ~100 s after the dialog closed).
        final java.util.concurrent.atomic.AtomicBoolean alive =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        dialog.setOnDismissListener(d -> {
            alive.set(false);
            previewer.release();
        });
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
                    if (inLib) {
                        // In the library = plays it (was a dead "In library" label).
                        NdlbActions.goldPlay(ctx, act);
                        act.setOnClickListener(v -> play(ctx, rowArtist, rowTitle, it.getSongId()));
                        row.setOnClickListener(v -> play(ctx, rowArtist, rowTitle, it.getSongId()));
                    } else if (NdlbSettings.INSTANCE.canPost(ctx)) {
                        NdlbActions.dlIcon(ctx, act);
                        act.setOnClickListener(v -> fetch(ctx, it, act, row, alive, rowArtist, rowTitle));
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

    private static void fetch(final Context ctx, final NdlbRemixItem it, final TextView act,
                              final LinearLayout row,
                              final java.util.concurrent.atomic.AtomicBoolean alive,
                              final String rowArtist, final String rowTitle) {
        act.setEnabled(false);
        NdlbActions.fetching(ctx, act);
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        final double wantSec = it.getDurationMs() == null || it.getDurationMs() <= 0
                ? 0.0 : it.getDurationMs() / 1000.0;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.track(ctx, artist, title, wantSec);
            MAIN.post(() -> {
                if (!alive.get()) return;
                NdlbTrackJob job = null;
                if (out instanceof NdlbOutcome.Ok) job = ((NdlbOutcome.Ok<NdlbTrackJob>) out).getValue();
                if (job != null && (Boolean.TRUE.equals(job.getAlready()) || "done".equals(job.getStatus()))) {
                    // keyed with the ROW's artist/title — the same pair the ownership check reads
                    // (audit N6: an artist-less item was marked under "" and re-offered Download)
                    NdlbFetched.mark(ctx, rowArtist, rowTitle);
                    markPlayable(ctx, act, row, rowArtist, rowTitle);
                    Toast.makeText(ctx, landed(job), Toast.LENGTH_LONG).show();
                } else if (job != null && job.getId() != null && !job.isTerminal()) {
                    // 202: a real job. Poll it like every other Fetch site does — the dialog used to
                    // stamp "Added" on the accepted response and never learn the outcome.
                    poll(ctx, job.getId(), act, row, 0, alive, rowArtist, rowTitle);
                } else {
                    NdlbActions.resetDl(ctx, act);
                    String why = NdlbUi.describe(out);
                    Toast.makeText(ctx, why.isEmpty() ? ctx.getString(R.string.ndlb_discover_no_hits) : why,
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /** The row just landed in the library: golden play button, and the row plays too. */
    private static void markPlayable(final Context ctx, final TextView act, final LinearLayout row,
                                     final String artist, final String title) {
        NdlbActions.goldPlay(ctx, act);
        act.setEnabled(true);
        act.setOnClickListener(v -> NdlbPlay.play(ctx, artist, title));
        if (row != null) row.setOnClickListener(v -> NdlbPlay.play(ctx, artist, title));
    }

    /** Poll GET /track/<id> (2.5 s x 40) to a terminal state; toast what landed. */
    private static void poll(final Context ctx, final String jobId,
                             final TextView act, final LinearLayout row, final int attempt,
                             final java.util.concurrent.atomic.AtomicBoolean alive,
                             final String rowArtist, final String rowTitle) {
        if (!alive.get()) return;
        if (attempt >= 40) {
            NdlbActions.resetDl(ctx, act);
            Toast.makeText(ctx, ctx.getString(R.string.ndlb_remix_fetch_slow), Toast.LENGTH_SHORT).show();
            return;
        }
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.trackJob(ctx, jobId);
            MAIN.post(() -> {
                if (!alive.get()) return;
                NdlbTrackJob job = null;
                if (out instanceof NdlbOutcome.Ok) job = ((NdlbOutcome.Ok<NdlbTrackJob>) out).getValue();
                if (job == null) {
                    if (NdlbOutcome.isNotFound(out)) {
                        NdlbActions.resetDl(ctx, act);
                        return;
                    }
                    poll(ctx, jobId, act, row, attempt + 1, alive, rowArtist, rowTitle);
                    return;
                }
                if ("done".equals(job.getStatus())) {
                    // NdlbFetched.mark / markPlayable use the ROW's artist/title (the ownership
                    // check's pair), never the job's echo (audit M2/N6).
                    NdlbFetched.mark(ctx, rowArtist, rowTitle);
                    markPlayable(ctx, act, row, rowArtist, rowTitle);
                    Toast.makeText(ctx, landed(job), Toast.LENGTH_LONG).show();
                } else if (job.isTerminal()) {
                    NdlbActions.resetDl(ctx, act);
                    String why = job.getError() != null ? job.getError() : NdlbUi.describe(out);
                    Toast.makeText(ctx, why.isEmpty() ? ctx.getString(R.string.ndlb_discover_no_hits) : why,
                            Toast.LENGTH_SHORT).show();
                } else {
                    NdlbActions.fetching(ctx, act);   // glyph only, no text label (audit M2)
                    poll(ctx, jobId, act, row, attempt + 1, alive, rowArtist, rowTitle);
                }
            });
        }), 2500);
    }

    private static String landed(NdlbTrackJob job) {
        String p = job.getPath();
        if (TextUtils.isEmpty(p)) return "done";
        int i = p.lastIndexOf('/');
        return "Landed: " + (i >= 0 ? p.substring(i + 1) : p);
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
