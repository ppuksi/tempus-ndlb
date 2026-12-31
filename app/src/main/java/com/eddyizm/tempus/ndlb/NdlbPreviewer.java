package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.TextView;

import com.eddyizm.tempus.R;

/**
 * The 30 s Deezer preview: ONE audio at a time in the WHOLE app, a grey play/pause toggle on the
 * row, and the app's own playback paused while it sounds.
 *
 * Shared by the Discover tab, the artist page and the Remixes dialog (three row sites that each
 * build their own instance), so the rules live here and "one audio" is enforced by a process-wide
 * owner (ACTIVE) rather than per instance:
 *  - the player is claimed BEFORE prepareAsync(): a field assigned inside onPrepared cannot stop a
 *    still-preparing first player, so a second tap used to start a second audio it could not track;
 *  - starting a preview stops whichever OTHER previewer is sounding (audit H1, 2026-12-21: the
 *    Discover rows kept sounding while the Remixes dialog started its own);
 *  - the app's media session is paused in both directions: here before a preview starts, and from
 *    the player's own onIsPlayingChanged (PlayerControllerFragment) plus every ndlb play path
 *    (`stopActive()`), so pressing Play anywhere silences a sounding preview (audit H2);
 *  - a payload's signed preview URL expires in ~15 min, so a fresh one is minted per play from
 *    `GET /preview?deezerId=` and the embedded URL is only the fallback for a real answer;
 *  - a CANCELLED fresh-preview read (the page moved on -> `NdlbOutcome.local("superseded")`) aborts
 *    instead of falling back: the row is gone and its glyph detached, so the old code played a
 *    phantom preview nobody could stop (audit H3);
 *  - release() on the view's destruction releases whatever is left.
 */
public final class NdlbPreviewer {
    private static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** The previewer that currently owns the audio path (null when silent). */
    private static final java.util.concurrent.atomic.AtomicReference<NdlbPreviewer> ACTIVE =
            new java.util.concurrent.atomic.AtomicReference<>();
    /**
     * Bumped whenever the APP starts playing (`stopActive()`). A preview fetch that was already in
     * flight when that happened must not start its preview afterwards and pause the playback the
     * user just started (audit N4, 2026-12-21 — the instance is not ACTIVE while fetching).
     */
    private static final java.util.concurrent.atomic.AtomicLong PLAYBACK_EPOCH =
            new java.util.concurrent.atomic.AtomicLong();
    /**
     * True when a preview paused the APP's playback that was actually sounding; the player is
     * started again when the preview ends or is stopped by hand (owner, 2026-12-21: "when the
     * preview ends or is stopped the normal playback doesn't come back").
     */
    private static final java.util.concurrent.atomic.AtomicBoolean RESUME_AFTER_PREVIEW =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** The activity a preview paused, so the resume goes through the same MediaBrowser. */
    private static final java.util.concurrent.atomic.AtomicReference<Context> PAUSED_CTX =
            new java.util.concurrent.atomic.AtomicReference<>();

    private final Context appContext;
    private MediaPlayer preview;
    private String previewUrl;
    private TextView now;
    /** Bumped by stop()/release(): an in-flight fresh-preview reply for an older epoch is dropped. */
    private volatile int epoch;
    private volatile boolean released;

    public NdlbPreviewer(Context ctx) {
        this.appContext = ctx.getApplicationContext();
    }

    /**
     * Stop whichever preview is sounding, from anywhere the app's own playback is (re)starting.
     * Safe from any thread: the view work hops to the main looper.
     */
    public static void stopActive() {
        final NdlbPreviewer a = ACTIVE.get();
        PLAYBACK_EPOCH.incrementAndGet();   // invalidates any preview fetch still in flight
        if (a != null) MAIN.post(a::stop);
    }

    /** Stop whatever is playing or preparing and put the row's grey play glyph back. */
    public void stop() {
        stop(true, true);
    }

    private void stop(boolean restore) {
        stop(restore, !restore);
    }

    /**
     * @param restore put the row's play glyph back
     * @param resume  give the app's own playback back when this was the last preview sounding
     *                (false while another preview takes over: toggle() pauses the app right after)
     */
    private void stop(boolean restore, boolean resume) {
        epoch++;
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
        if (restore && now != null) {
            NdlbActions.previewPlay(appContext, now);
        }
        if (restore) now = null;
        ACTIVE.compareAndSet(this, null);
        // The preview ended, errored, or was stopped by hand: the song that was playing before
        // the preview started must come back. Never while another preview is still sounding.
        if (resume && ACTIVE.get() == null) resumeAppPlaybackIfPaused();
    }

    /** The view is gone (fragment's onDestroyView): release the player and refuse later replies. */
    public void release() {
        released = true;
        stop(true);
    }

    /** Toggle for a row that carries a Deezer id and/or the signed preview URL in the payload. */
    public void previewDeezer(final Context ctx, final String deezerId, final String embedded,
                              final TextView action) {
        if (released || action == null) return;
        final String dz = deezerId == null ? "" : deezerId.trim();
        final String emb = embedded == null ? "" : embedded;
        if (TextUtils.isEmpty(dz)) {
            toggle(ctx, emb, emb, action);
            return;
        }
        final String key = "dz:" + dz;
        if (key.equals(previewUrl)) {
            stop();
            return;
        }
        final int want = epoch;
        final long playGen = PLAYBACK_EPOCH.get();
        action.setAlpha(0.4f);
        IO.execute(() -> {
            final NdlbOutcome<NdlbPreview> out = NdlbApi.INSTANCE.freshPreview(appContext, dz);
            MAIN.post(() -> {
                if (released) return;
                // the page moved on (stop/release) or the APP started playing while the fetch was
                // in flight: put the row's grey play back and drop this preview (audit N3/N4)
                if (want != epoch || playGen != PLAYBACK_EPOCH.get()) {
                    NdlbActions.previewPlay(appContext, action);
                    return;
                }
                if (out instanceof NdlbOutcome.Failed
                        && "superseded".equals(((NdlbOutcome.Failed) out).getMessage())) {
                    // cancelled by cancelPageReads(): do NOT fall back to the (expiring) embedded
                    // URL on a row we no longer own — that was a phantom preview (audit H3).
                    NdlbActions.previewPlay(appContext, action);
                    return;
                }
                NdlbPreview pv = null;
                if (out instanceof NdlbOutcome.Ok) pv = ((NdlbOutcome.Ok<NdlbPreview>) out).getValue();
                String url = pv != null && !TextUtils.isEmpty(pv.getPreview()) ? pv.getPreview() : emb;
                if (TextUtils.isEmpty(url)) {
                    NdlbActions.previewPlay(appContext, action);
                    return;
                }
                toggle(ctx, key, url, action);
            });
        });
    }

    private void toggle(final Context ctx, final String key, final String url, final TextView action) {
        if (TextUtils.isEmpty(url) && TextUtils.isEmpty(key)) return;
        if (key != null && key.equals(previewUrl)) {
            stop();
            return;
        }
        // One audio at a time, APP-WIDE: a preview sounding in ANOTHER screen (Discover rows while
        // the Remixes dialog opens over the player) is stopped here, its own glyph restored.
        NdlbPreviewer other = ACTIVE.get();
        if (other != null && other != this) other.stop(true, false);
        if (now != null && now != action) {
            NdlbActions.previewPlay(appContext, now);
        }
        stop(false, false);
        // Owner, 2026-12-19: the preview ran on top of the app's own playback -> two audio feeds.
        pauseAppPlayback(ctx);
        previewUrl = key != null ? key : url;
        now = action;
        ACTIVE.set(this);
        NdlbActions.previewPause(appContext, action);
        final MediaPlayer mp = new MediaPlayer();
        preview = mp;
        try {
            // hardstyle.com's /track_preview/<label>/<uuid> answers 200 audio/mpeg with
            // Content-Length 0 unless the request carries a Range header (a plain GET is an
            // empty body; a Range GET is 206 with the whole 30 s mp3). MediaPlayer's HTTP stack
            // does not send one at prepare, so the header is set here — Deezer's preview URLs
            // honour it too (206), so all preview sources share one path.
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Range", "bytes=0-");
            mp.setDataSource(appContext, Uri.parse(url), headers);
            mp.setOnPreparedListener(pr -> {
                if (released || preview != pr) {
                    try {
                        pr.release();
                    } catch (Exception ignored) {
                    }
                    return;
                }
                pr.start();
            });
            mp.setOnCompletionListener(pr -> stop());
            mp.setOnErrorListener((pr, what, extra) -> {
                stop();
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            stop();
            android.widget.Toast.makeText(appContext,
                    appContext.getString(R.string.ndlb_preview_failed),
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** Pause whatever the app is playing (the MediaBrowser) before a preview starts. */
    private static void pauseAppPlayback(Context ctx) {
        try {
            if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaBrowser> fut =
                        ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                                .getMediaBrowserListenableFuture();
                if (fut != null) {
                    PAUSED_CTX.set(ctx);
                    fut.addListener(() -> {
                        try {
                            if (!fut.isDone()) return;
                            androidx.media3.session.MediaBrowser b = fut.get();
                            // only a playback that was really sounding is ours to give back; if the
                            // user had paused it, a preview must not start it afterwards.
                            if (b.isPlaying()) {
                                RESUME_AFTER_PREVIEW.set(true);
                                b.pause();
                            }
                        } catch (Exception ignored) {
                        }
                    }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
                }
            }
        } catch (Exception ignored) {
            // never block a preview on the player's state
        }
    }

    /** Start the app's own playback again after a preview that paused it (main thread). */
    private static void resumeAppPlaybackIfPaused() {
        if (!RESUME_AFTER_PREVIEW.getAndSet(false)) return;
        final Context ctx = PAUSED_CTX.get();
        if (!(ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity)) return;
        try {
            com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaBrowser> fut =
                    ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                            .getMediaBrowserListenableFuture();
            if (fut == null) return;
            fut.addListener(() -> {
                try {
                    if (!fut.isDone()) return;
                    androidx.media3.session.MediaBrowser b = fut.get();
                    if (!b.isPlaying()) b.play();
                } catch (Exception ignored) {
                }
            }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
        } catch (Exception ignored) {
        }
    }
}
