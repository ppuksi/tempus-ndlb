package com.eddyizm.tempus.ndlb;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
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
        dialog.show();

        TextView loading = new TextView(ctx);
        loading.setText(R.string.ndlb_discover_searching);
        list.addView(loading);

        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRemixes> out = NdlbApi.INSTANCE.remixes(ctx, title, artist, 12);
            MAIN.post(() -> {
                list.removeAllViews();
                NdlbRemixes rm = null;
                if (out instanceof NdlbOutcome.Ok) rm = ((NdlbOutcome.Ok<NdlbRemixes>) out).getValue();
                List<NdlbRemixItem> kept = new ArrayList<>();
                if (rm != null && rm.getItems() != null) {
                    String wantedBase = baseTitle(title);
                    String srcArtist = norm(artist);
                    for (NdlbRemixItem it : rm.getItems()) {
                        String b = baseTitle(it.getTitle());
                        if (b.isEmpty()) continue;
                        // The endpoint is a Deezer TEXT search, so it returns other artists' songs
                        // that merely share the words. Keep a row only when the base title is the
                        // SAME, or when it is the same title plus something (e.g. "For An Angel
                        // 2009 …") AND the artist is the one we searched for. No loose `contains`,
                        // which is what let "Dream for an Angel with Buddha Love" by Atlas Archer
                        // through (cassandra HIGH, 2026-12-19).
                        if (b.equals(wantedBase)) {
                            kept.add(it);
                        } else if (srcArtist.length() > 0 && !srcArtist.isEmpty()
                                && b.startsWith(wantedBase)
                                && norm(it.getArtist()).contains(srcArtist)) {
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

                    final TextView act = new TextView(ctx);
                    act.setText(R.string.ndlb_fetch);
                    act.setTextSize(13f);
                    act.setTypeface(act.getTypeface(), Typeface.BOLD);
                    act.setPadding(pad / 2, pad / 4, pad / 4, pad / 4);
                    if (Boolean.TRUE.equals(it.getOwned())) {
                        act.setText(R.string.ndlb_in_library);
                        act.setAlpha(0.5f);
                        act.setEnabled(false);
                    } else if (NdlbSettings.INSTANCE.canPost(ctx)) {
                        act.setOnClickListener(v -> fetch(ctx, it, act));
                    } else {
                        act.setAlpha(0.4f);
                        act.setEnabled(false);
                    }
                    row.addView(act);
                    list.addView(row);
                }
            });
        });
    }

    private static void fetch(final Context ctx, final NdlbRemixItem it, final TextView act) {
        act.setEnabled(false);
        act.setText(R.string.ndlb_fetching);
        final String artist = it.getArtist() == null ? "" : it.getArtist();
        final String title = it.getTitle() == null ? "" : it.getTitle();
        final double wantSec = it.getDurationMs() == null || it.getDurationMs() <= 0
                ? 0.0 : it.getDurationMs() / 1000.0;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.track(ctx, artist, title, wantSec);
            MAIN.post(() -> {
                NdlbTrackJob job = null;
                if (out instanceof NdlbOutcome.Ok) job = ((NdlbOutcome.Ok<NdlbTrackJob>) out).getValue();
                if (job != null && (Boolean.TRUE.equals(job.getAlready()) || "done".equals(job.getStatus()))) {
                    act.setText(R.string.ndlb_fetch_done);
                    Toast.makeText(ctx, landed(job), Toast.LENGTH_LONG).show();
                } else if (job != null && job.getId() != null && !job.isTerminal()) {
                    // 202: a real job. Poll it like every other Fetch site does — the dialog used to
                    // stamp "Added" on the accepted response and never learn the outcome.
                    poll(ctx, job.getId(), act, 0);
                } else {
                    act.setEnabled(true);
                    act.setText(R.string.ndlb_fetch);
                    Toast.makeText(ctx, R.string.ndlb_discover_no_hits, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /** Poll GET /track/<id> (2.5 s x 40) to a terminal state; toast what landed. */
    private static void poll(final Context ctx, final String jobId, final TextView act, final int attempt) {
        if (attempt >= 40) {
            act.setEnabled(true);
            act.setText(R.string.ndlb_fetch);
            return;
        }
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.trackJob(ctx, jobId);
            MAIN.post(() -> {
                NdlbTrackJob job = null;
                if (out instanceof NdlbOutcome.Ok) job = ((NdlbOutcome.Ok<NdlbTrackJob>) out).getValue();
                if (job == null) {
                    if (out instanceof NdlbOutcome.Failed
                            && String.valueOf(((NdlbOutcome.Failed) out).getMessage()).contains("404")) {
                        act.setEnabled(true);
                        act.setText(R.string.ndlb_fetch);
                        return;
                    }
                    poll(ctx, jobId, act, attempt + 1);
                    return;
                }
                if ("done".equals(job.getStatus())) {
                    act.setText(R.string.ndlb_fetch_done);
                    Toast.makeText(ctx, landed(job), Toast.LENGTH_LONG).show();
                } else if (job.isTerminal()) {
                    act.setEnabled(true);
                    act.setText(R.string.ndlb_fetch);
                    Toast.makeText(ctx, R.string.ndlb_discover_no_hits, Toast.LENGTH_SHORT).show();
                } else {
                    act.setText(R.string.ndlb_fetching);
                    poll(ctx, jobId, act, attempt + 1);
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

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase();
    }

    /** "Title (Mix)" -> "title": the part before the first bracket, lowercased. */
    static String baseTitle(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase();
        int cut = t.indexOf('(');
        if (cut > 0) t = t.substring(0, cut).trim();
        cut = t.indexOf('[');
        if (cut > 0) t = t.substring(0, cut).trim();
        return t;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
