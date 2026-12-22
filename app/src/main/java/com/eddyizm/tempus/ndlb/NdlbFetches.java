package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * The single-song Fetches that are in flight, for the whole PROCESS — not for one TextView.
 *
 * Why it exists (owner, 2026-12-22: "if you move away from that top chart and come back it shows
 * the simple dl button. It doesn't provide real data on what is happening. It should and it should
 * be the same all around!"): the state of a Fetch lived on the row's own TextView — the download
 * icon turned into "…" — so it died the moment the page was rebuilt. Leave the chart and come back
 * and the row offered the plain download icon again while tracklane was still working, and the poll
 * that finally landed painted a view nobody could see any more. Each screen also carried its own
 * copy of the POST + poll loop (Discover rows, the artist section's top songs, the Remixes dialog),
 * so the same job read "queued" on one and "…" on another.
 *
 * Now: ONE entry per (artist,title) — keyed with NdlbText.fetchKey, the same key the fetched prefs
 * use — ONE POST, ONE poll loop, and every screen that draws a row for that track subscribes with
 * {@link #attach} and shows the lane's own status word ("queued" / "searching" / "downloading").
 * Landing is marked here ({@link NdlbFetched}), so the row is the golden Play button everywhere
 * afterwards.
 *
 * A job that is in flight on the server but unknown to the app (an app restart) is picked up
 * again by the next tap: tracklane dedupes an active job by (artist,title) and answers the SAME
 * job id, so a second POST never starts a second download.
 */
public final class NdlbFetches {
    private static final String TAG = "NdlbFetches";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** A small pool: one hung poll must not hold up the next track's status. */
    private static final ScheduledExecutorService POLLER = Executors.newScheduledThreadPool(3,
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ndlb-fetch");
                    t.setDaemon(true);
                    return t;
                }
            });

    /** 2.5 s x 240 = 10 min: tracklane's own job timeout is 600 s, a yt-dlp fallback can outlast it. */
    private static final long POLL_MS = 2500L;
    private static final int POLL_MAX = 240;

    private NdlbFetches() {
    }

    /** A row subscribed to an in-flight Fetch. Every call is on the MAIN thread. */
    public interface RowWatch {
        /** The lane's status changed: repaint the action ("queued" / "searching" / "downloading"). */
        void status(@Nullable String status);

        /** The track landed in the library (prefs are already marked): flip the row to Play. */
        void landed(NdlbTrackJob job);

        /** Terminal failure; {@code reason} is null when the poll ran out (the job still runs). */
        void failed(@Nullable String reason);
    }

    /** The live screen's one notice path: the landed / failed / slow lines (a tappable snackbar). */
    public interface Notice {
        void landed(NdlbTrackJob job, String artist, String title);

        void failed(String reason);

        void slow();
    }

    private static final class Entry {
        final String key;
        final String artist;
        final String title;
        final String markArtist;
        final String markTitle;
        final Context ctx;
        final double wantSec;
        final Map<TextView, RowWatch> watchers = new LinkedHashMap<>();
        /** "" until the POST answers; then the lane's own word. */
        volatile String status = "";
        volatile String jobId;
        volatile boolean finished;

        Entry(String key, String artist, String title, String markArtist, String markTitle,
              Context ctx, double wantSec) {
            this.key = key;
            this.artist = artist;
            this.title = title;
            this.markArtist = markArtist;
            this.markTitle = markTitle;
            this.ctx = ctx;
            this.wantSec = wantSec;
        }
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Entry> LIVE = new LinkedHashMap<>();
    private static volatile Notice notice;

    /** The screen that is alive says where a landing notice goes. Last one wins. */
    public static void setNotice(@Nullable Notice n) {
        if (n != null) notice = n;
    }

    public static void clearNotice(@Nullable Notice n) {
        if (n != null && notice == n) notice = null;
    }

    /* ---------- what a row builder asks ---------- */

    /**
     * The lane's own status word for an in-flight fetch, or null when nothing is in flight.
     * "" means the POST is still unanswered (show the neutral "Fetching…").
     */
    @Nullable
    public static String statusOf(@Nullable String artist, @Nullable String title) {
        Entry e = lookup(artist, title);
        return e == null ? null : e.status;
    }

    public static boolean isActive(@Nullable String artist, @Nullable String title) {
        return lookup(artist, title) != null;
    }

    /**
     * Paint a row's action with the live state of (artist,title) and subscribe the row, so the same
     * status shows on every screen and survives a re-render. Returns false when nothing is in flight
     * (the caller draws its normal download icon).
     */
    public static boolean attach(Context ctx, final TextView act,
                                 @Nullable String artist, @Nullable String title,
                                 @Nullable RowWatch w) {
        if (act == null || ctx == null) return false;
        final Entry e = lookup(artist, title);
        if (e == null) return false;
        NdlbActions.fetching(ctx, act, e.status);
        if (w != null) {
            synchronized (LOCK) {
                e.watchers.put(act, w);
            }
        }
        return true;
    }

    /** The row is gone (recycled / page rebuilt): stop painting it. */
    public static void detach(@Nullable String artist, @Nullable String title, @Nullable TextView act) {
        Entry e = lookup(artist, title);
        if (e == null || act == null) return;
        synchronized (LOCK) {
            e.watchers.remove(act);
        }
    }

    @Nullable
    private static Entry lookup(@Nullable String artist, @Nullable String title) {
        if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) return null;
        synchronized (LOCK) {
            return LIVE.get(NdlbText.fetchKey(artist, title));
        }
    }

    /* ---------- start / poll ---------- */

    /**
     * Start a fetch for (artist,title), or join the one already running — never a second POST for
     * the same track. {@code markArtist}/{@code markTitle} is the pair the landed row is keyed by
     * in the fetched prefs (the artist section keys by its own owner key).
     */
    public static void start(Context ctx, String artist, String title, double wantSec,
                             @Nullable String markArtist, @Nullable String markTitle) {
        if (ctx == null || TextUtils.isEmpty(artist) || TextUtils.isEmpty(title)) return;
        final String key = NdlbText.fetchKey(artist, title);
        final Entry e;
        synchronized (LOCK) {
            if (LIVE.containsKey(key)) return;   // in flight: the row's attach() is all it needs
            e = new Entry(key, artist.trim(), title.trim(),
                    TextUtils.isEmpty(markArtist) ? artist.trim() : markArtist,
                    TextUtils.isEmpty(markTitle) ? title.trim() : markTitle,
                    ctx.getApplicationContext(), wantSec);
            LIVE.put(key, e);
        }
        POLLER.execute(() -> post(e));
    }

    private static void post(final Entry e) {
        final NdlbOutcome<NdlbTrackJob> out;
        try {
            out = NdlbApi.INSTANCE.track(e.ctx, e.artist, e.title, e.wantSec);
        } catch (Throwable t) {   // noqa: the lane must never take the app down with it
            Log.w(TAG, "track POST threw for " + e.key + ": " + t);
            fail(e, String.valueOf(t));
            return;
        }
        final NdlbTrackJob job = valueOf(out);
        if (job != null && (Boolean.TRUE.equals(job.getAlready()) || "done".equals(job.getStatus()))) {
            land(e, job);
            return;
        }
        if (job != null && job.getId() != null && !job.isTerminal()) {
            e.jobId = job.getId();
            setStatus(e, job.getStatus());
            schedulePoll(e, 0);
            return;
        }
        // The lane's own error word beats a generic describe() (an Ok terminal answer that is not
        // "done" describes to "" — audit F9): prefer job.getError(), keep describe() as fallback.
        String why = job != null && job.getError() != null && !job.getError().isEmpty()
                ? job.getError()
                : NdlbUi.describe(out);
        fail(e, why);
    }

    private static void schedulePoll(final Entry e, final int attempt) {
        if (e.finished) return;
        POLLER.schedule(() -> poll(e, attempt), POLL_MS, TimeUnit.MILLISECONDS);
    }

    private static void poll(final Entry e, final int attempt) {
        if (e.finished) return;
        if (attempt >= POLL_MAX) {
            slow(e);
            return;
        }
        final NdlbOutcome<NdlbTrackJob> out;
        try {
            out = NdlbApi.INSTANCE.trackJob(e.ctx, e.jobId == null ? "" : e.jobId);
        } catch (Throwable t) {
            Log.w(TAG, "track-job GET threw for " + e.key + ": " + t);
            schedulePoll(e, attempt + 1);
            return;
        }
        final NdlbTrackJob job = valueOf(out);
        if (job == null) {
            if (NdlbOutcome.isNotFound(out)) {
                fail(e, "job gone");
                return;
            }
            schedulePoll(e, attempt + 1);
            return;
        }
        final String st = job.getStatus() == null ? "" : job.getStatus();
        if ("done".equals(st)) {
            land(e, job);
            return;
        }
        if (job.isTerminal()) {
            fail(e, job.getError() != null ? job.getError() : st);
            return;
        }
        setStatus(e, st);
        schedulePoll(e, attempt + 1);
    }

    private static void setStatus(final Entry e, @Nullable String status) {
        final String st = status == null ? "" : status;
        if (st.equals(e.status)) return;
        e.status = st;
        MAIN.post(() -> {
            for (RowWatch w : liveWatchers(e, false)) w.status(st);
        });
    }

    private static void land(final Entry e, final NdlbTrackJob job) {
        if (!finish(e)) return;
        NdlbFetched.mark(e.ctx, e.markArtist, e.markTitle);
        MAIN.post(() -> {
            for (RowWatch w : liveWatchers(e, true)) w.landed(job);
            Notice n = notice;
            if (n != null) n.landed(job, e.markArtist, e.markTitle);
        });
    }

    private static void fail(final Entry e, @Nullable final String reason) {
        if (!finish(e)) return;
        MAIN.post(() -> {
            for (RowWatch w : liveWatchers(e, true)) w.failed(reason);
            Notice n = notice;
            if (n != null) n.failed(reason == null ? "" : reason);
        });
    }

    /** The poll ran out: the job is usually still running server-side (tracklane keeps it). */
    private static void slow(final Entry e) {
        if (!finish(e)) return;
        MAIN.post(() -> {
            for (RowWatch w : liveWatchers(e, true)) w.failed(null);
            Notice n = notice;
            if (n != null) n.slow();
        });
    }

    /** One winner: the first terminal transition drops the entry, every later one is a no-op. */
    private static boolean finish(final Entry e) {
        synchronized (LOCK) {
            if (e.finished) return false;
            e.finished = true;
            LIVE.remove(e.key);
        }
        return true;
    }

    /**
     * MAIN thread only: drop watchers whose row is gone and hand back the rest. With
     * {@code clear} every watcher is taken (a terminal state: the entry is over).
     */
    private static List<RowWatch> liveWatchers(final Entry e, final boolean clear) {
        List<RowWatch> out = new ArrayList<>();
        synchronized (LOCK) {
            Iterator<Map.Entry<TextView, RowWatch>> it = e.watchers.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<TextView, RowWatch> en = it.next();
                TextView tv = en.getKey();
                boolean attached = tv != null && tv.isAttachedToWindow();
                if (attached) out.add(en.getValue());
                if (clear || !attached) it.remove();
            }
        }
        return out;
    }

    @Nullable
    private static NdlbTrackJob valueOf(@Nullable NdlbOutcome<NdlbTrackJob> out) {
        if (out instanceof NdlbOutcome.Ok) {
            //noinspection unchecked
            return ((NdlbOutcome.Ok<NdlbTrackJob>) out).getValue();
        }
        return null;
    }
}
