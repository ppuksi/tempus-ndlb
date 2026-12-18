package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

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
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String[] GENRES = {
            "all", "trance", "dance", "house", "tech-house", "techno", "electro", "hardstyle",
            "drum-and-bass", "dubstep", "hardcore", "pop", "rock", "rap", "rnb", "alternative"
    };

    private Context ctx;
    private LinearLayout content;
    private EditText query;
    private volatile boolean destroyed;

    @Nullable
    @Override
    public View onCreateView(@NonNull android.view.LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        ctx = requireContext();
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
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
        return scroll;
    }

    @Override
    public void onDestroyView() {
        destroyed = true;
        super.onDestroyView();
    }

    /* ---------- rendering helpers ---------- */

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int accent() {
        return ctx.getTheme().obtainStyledAttributes(new int[]{androidx.appcompat.R.attr.colorAccent})
                .getColor(0, 0xFF4FC3F7);
    }

    private TextView actionText(String label) {
        TextView t = new TextView(ctx);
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
        content.removeAllViews();
    }

    private void toast(String msg) {
        if (ctx != null) Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    private static String failure(@Nullable NdlbOutcome<?> outcome) {
        return outcome instanceof NdlbOutcome.Failed ? ((NdlbOutcome.Failed) outcome).getMessage() : "";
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

    /* ---------- search -> artist detail ---------- */

    private void runSearch() {
        final String q = query.getText().toString().trim();
        if (q.isEmpty()) return;
        clear();
        header(getString(R.string.ndlb_discover_searching));
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbSearchResult> out = NdlbApi.INSTANCE.searchArtists(ctx, q, 8);
            MAIN.post(() -> {
                if (destroyed) return;
                clear();
                NdlbSearchResult res = ok(out);
                if (res == null || res.getArtists() == null || res.getArtists().isEmpty()) {
                    header(failure(out).isEmpty() ? getString(R.string.ndlb_discover_no_hits) : failure(out));
                    return;
                }
                header(getString(R.string.ndlb_discover_artists));
                for (NdlbArtistHit a : res.getArtists()) {
                    StringBuilder sub = new StringBuilder();
                    if (!TextUtils.isEmpty(a.getType())) sub.append(a.getType());
                    if (!TextUtils.isEmpty(a.getCountry())) sub.append(sub.length() > 0 ? " · " : "").append(a.getCountry());
                    if (!TextUtils.isEmpty(a.getDisambiguation())) sub.append(sub.length() > 0 ? " · " : "").append(a.getDisambiguation());
                    LinearLayout r = row(a.getName(), sub.toString(), null);
                    r.setOnClickListener(v -> showArtist(a));
                    content.addView(r);
                }
            });
        });
    }

    private void showArtist(NdlbArtistHit hit) {
        final String mbid = hit.getMbid();
        final String name = hit.getName() == null ? "" : hit.getName();
        if (TextUtils.isEmpty(mbid)) return;
        clear();
        header(name);
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbArtistInfo> artOut = NdlbApi.INSTANCE.artistInfo(ctx, mbid);
            final NdlbOutcome<NdlbTopSongs> topOut = NdlbApi.INSTANCE.topSongs(ctx, mbid, name, 10);
            final NdlbOutcome<NdlbMixes> mixOut = NdlbApi.INSTANCE.mixes(ctx, name, 8);
            MAIN.post(() -> {
                if (destroyed) return;
                renderArtist(mbid, name, artOut, topOut, mixOut);
            });
        });
    }

    private void renderArtist(final String mbid, final String name,
                              NdlbOutcome<NdlbArtistInfo> artOut,
                              NdlbOutcome<NdlbTopSongs> topOut,
                              NdlbOutcome<NdlbMixes> mixOut) {
        NdlbArtistInfo info = ok(artOut);
        if (info == null) {
            // Retryable, per the contract: a 502 from /artist is MusicBrainz, not "no albums".
            TextView note = actionText(failure(artOut).isEmpty()
                    ? getString(R.string.ndlb_discover_partial)
                    : getString(R.string.ndlb_discover_unavailable));
            note.setOnClickListener(v -> showArtist(new NdlbArtistHit(name, mbid, null, null, null, null, null)));
            content.addView(note);
        } else if (info.getDiscography() != null) {
            final List<NdlbDiscoAlbum> albums = info.getDiscography();
            LinearLayout head = row(getString(R.string.ndlb_discover_albums), "", getString(R.string.ndlb_request_all));
            TextView all = actionOf(head);
            if (all != null) all.setOnClickListener(v -> requestAll(mbid, all));
            content.addView(head);
            int shown = 0;
            for (NdlbDiscoAlbum a : albums) {
                if (TextUtils.isEmpty(a.getMbid())) continue;
                boolean owned = Boolean.TRUE.equals(a.getOwned());
                LinearLayout r = row(a.getTitle(), a.getYear() == null ? "" : a.getYear(),
                        owned ? getString(R.string.ndlb_in_library) : getString(R.string.ndlb_request));
                TextView act = actionOf(r);
                if (act != null && !owned) {
                    act.setOnClickListener(v -> requestAlbum(a.getMbid(), act));
                } else if (owned && act != null) {
                    act.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    act.setEnabled(false);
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

        NdlbTopSongs top = ok(topOut);
        if (top != null && top.getSongs() != null && !top.getSongs().isEmpty()) {
            header(getString(R.string.ndlb_top_songs));
            for (NdlbTopSong s : top.getSongs()) {
                LinearLayout r = row(s.getTitle(), s.getAlbum(), null);
                TextView act = actionText(getString(R.string.ndlb_fetch));
                r.addView(act);
                boolean owned = Boolean.TRUE.equals(s.getOwned());
                if (owned) {
                    act.setText(getString(R.string.ndlb_in_library));
                    act.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    act.setEnabled(false);
                } else {
                    act.setOnClickListener(v -> fetchTrack(name, s.getTitle(), act));
                }
                content.addView(r);
            }
        }

        NdlbMixes mixes = ok(mixOut);
        if (mixes != null && mixes.getItems() != null && !mixes.getItems().isEmpty()) {
            renderMixes(mixes.getItems());
        }
    }

    private void requestAlbum(final String albumMbid, final TextView action) {
        action.setEnabled(false);
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRequestResult> out = NdlbApi.INSTANCE.requestAlbum(ctx, albumMbid);
            MAIN.post(() -> {
                if (destroyed) return;
                if (out instanceof NdlbOutcome.Ok) {
                    action.setText(getString(R.string.ndlb_requested));
                    action.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    NdlbRequestResult r = ok(out);
                    toast(getString(R.string.ndlb_request_sent,
                            r != null && r.getRequested() != null ? r.getRequested() : ""));
                } else {
                    action.setEnabled(true);
                    toast(getString(R.string.ndlb_request_failed, failure(out)));
                }
            });
        });
    }

    private void requestAll(final String mbid, final TextView action) {
        action.setEnabled(false);
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbArtistRequestResult> out = NdlbApi.INSTANCE.requestArtist(ctx, mbid);
            MAIN.post(() -> {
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
                    toast(getString(R.string.ndlb_request_failed, failure(out)));
                }
            });
        });
    }

    /* ---------- charts ---------- */

    private void loadChart(final String genre) {
        clear();
        header(getString(R.string.ndlb_charts_loading));
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbChart> out = NdlbApi.INSTANCE.charts(ctx, genre, 50);
            MAIN.post(() -> {
                if (destroyed) return;
                clear();
                NdlbChart chart = ok(out);
                if (chart == null || chart.getItems() == null || chart.getItems().isEmpty()) {
                    header(failure(out).isEmpty() ? getString(R.string.ndlb_charts_loading) : failure(out));
                    return;
                }
                header(chart.getLabel() == null ? genre : chart.getLabel());
                int rank = 0;
                for (NdlbChartItem it : chart.getItems()) {
                    rank++;
                    String sub = (it.getArtist() == null ? "" : it.getArtist()) +
                            (it.getAlbum() == null || it.getAlbum().isEmpty() ? "" : " · " + it.getAlbum());
                    LinearLayout r = row(rank + ". " + (it.getTitle() == null ? "" : it.getTitle()), sub, null);
                    TextView act = actionText(getString(R.string.ndlb_fetch));
                    r.addView(act);
                    final String artist = it.getArtist() == null ? "" : it.getArtist();
                    final String title = it.getTitle() == null ? "" : it.getTitle();
                    act.setOnClickListener(v -> fetchTrack(artist, title, act));
                    content.addView(r);
                }
            });
        });
    }

    /* ---------- mixes (browse only: the mixlane has search, no fetch route yet) ---------- */

    private void renderMixes(List<NdlbMixItem> items) {
        header(getString(R.string.ndlb_mixes));
        for (NdlbMixItem m : items) {
            StringBuilder sub = new StringBuilder(m.getChannel() == null ? "" : m.getChannel());
            if (m.getDurationSec() != null) {
                sub.append(sub.length() > 0 ? " · " : "").append(m.getDurationSec() / 3600).append("h")
                        .append(String.format("%02d", (m.getDurationSec() % 3600) / 60));
            }
            content.addView(row(m.getTitle(), sub.toString(), null));
        }
    }

    /* ---------- single-track Fetch (POST /track -> poll) ---------- */

    private void fetchTrack(final String artist, final String title, final TextView action) {
        action.setEnabled(false);
        action.setText(getString(R.string.ndlb_fetching));
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.track(ctx, artist, title);
            MAIN.post(() -> {
                if (destroyed) return;
                NdlbTrackJob job = ok(out);
                if (job != null && (Boolean.TRUE.equals(job.getAlready()) || "done".equals(job.getStatus()))) {
                    action.setText(getString(R.string.ndlb_fetch_done));
                    action.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                    return;
                }
                if (job != null && job.getId() != null && !job.isTerminal()) {
                    poll(job.getId(), action, 0);
                    return;
                }
                action.setEnabled(true);
                action.setText(getString(R.string.ndlb_fetch));
                toast(getString(R.string.ndlb_request_failed, failure(out)));
            });
        });
    }

    private void poll(final String jobId, final TextView action, final int attempt) {
        if (destroyed || attempt >= 40) {
            if (!destroyed) {
                action.setEnabled(true);
                action.setText(getString(R.string.ndlb_fetch));
            }
            return;
        }
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> out = NdlbApi.INSTANCE.trackJob(ctx, jobId);
            MAIN.post(() -> {
                if (destroyed) return;
                NdlbTrackJob job = ok(out);
                if (job == null) {
                    if (failure(out).contains("404")) {
                        action.setEnabled(true);
                        action.setText(getString(R.string.ndlb_fetch));
                        return;
                    }
                    poll(jobId, action, attempt + 1);
                    return;
                }
                if ("done".equals(job.getStatus())) {
                    action.setText(getString(R.string.ndlb_fetch_done));
                    action.setTextColor(ContextCompat.getColor(ctx, android.R.color.darker_gray));
                } else if (job.isTerminal()) {
                    action.setEnabled(true);
                    action.setText(getString(R.string.ndlb_fetch));
                    toast(getString(R.string.ndlb_request_failed,
                            job.getError() != null ? job.getError() : String.valueOf(job.getStatus())));
                } else {
                    String st = job.getStatus() == null ? "" : job.getStatus();
                    action.setText(st.isEmpty() ? getString(R.string.ndlb_fetching)
                            : (st.substring(0, 1).toUpperCase() + st.substring(1) + "…"));
                    poll(jobId, action, attempt + 1);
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
