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
 * The 30 s Deezer preview: ONE audio at a time, a grey play/pause toggle on the row, and the app's
 * own playback paused while it sounds.
 *
 * Shared by the Discover tab and the artist page (both show /top-songs rows), so the two cannot
 * drift apart the way a copied helper did on this fork before. The rules it encodes (all learned
 * the hard way):
 *  - the player is claimed BEFORE prepareAsync(): a field assigned inside onPrepared cannot stop a
 *    still-preparing first player, so a second tap used to start a second audio it could not track;
 *  - a tap on another row restores the previous row's glyph first;
 *  - the app's media session is paused in both directions (preview over playback = two tracks);
 *  - a payload's signed preview URL expires in ~15 min, so a fresh one is minted per play from
 *    `GET /preview?deezerId=` and the embedded URL is only the fallback;
 *  - release() on the view's destruction releases whatever is left.
 */
public final class NdlbPreviewer {
    private static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context appContext;
    private MediaPlayer preview;
    private String previewUrl;
    private TextView now;
    private volatile boolean released;

    public NdlbPreviewer(Context ctx) {
        this.appContext = ctx.getApplicationContext();
    }

    /** Stop whatever is playing or preparing and put the row's grey play glyph back. */
    public void stop() {
        stop(true);
    }

    private void stop(boolean restore) {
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
        action.setAlpha(0.4f);
        IO.execute(() -> {
            final NdlbOutcome<NdlbPreview> out = NdlbApi.INSTANCE.freshPreview(appContext, dz);
            MAIN.post(() -> {
                if (released) return;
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
        if (now != null && now != action) {
            NdlbActions.previewPlay(appContext, now);
        }
        stop(false);
        // Owner, 2026-12-19: the preview ran on top of the app's own playback -> two audio feeds.
        pauseAppPlayback(ctx);
        previewUrl = key != null ? key : url;
        now = action;
        NdlbActions.previewPause(appContext, action);
        final MediaPlayer mp = new MediaPlayer();
        preview = mp;
        try {
            mp.setDataSource(appContext, Uri.parse(url));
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
                    fut.addListener(() -> {
                        try {
                            if (fut.isDone()) fut.get().pause();
                        } catch (Exception ignored) {
                        }
                    }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
                }
            }
        } catch (Exception ignored) {
            // never block a preview on the player's state
        }
    }
}
