package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.text.TextUtils;
import android.widget.ImageView;

import com.bumptech.glide.Glide;
import com.eddyizm.tempus.glide.CustomGlideRequest;

/**
 * One cover loader for the ndlb screens (owner, 2026-12-21: "on track page I have album art but
 * on bigger view the image doesn't load ... it is all over the player").
 *
 * The ndlb grids used to wrap every non-http id in the app's AlbumArtContentProvider and hand that
 * content:// URI to Glide. Inside the provider Glide runs a SECOND, synchronous Glide request
 * (openFile -> Glide.with(ctx).asFile().load(url).submit().get()), so the four Glide source threads
 * end up all parked in the provider waiting for a source thread that never comes free: a deadlock,
 * measured in a thread dump (glide-source-thread-0..3 all in RequestFutureTarget.get at
 * AlbumArtContentProvider.openFile). Every cover loaded through the provider stayed blank while
 * covers loaded with CustomGlideRequest (album page, mini player) worked.
 *
 * So: http(s) URLs are loaded as-is; library ids ("al-...", "ar-...", or a bare Navidrome album id,
 * which Navidrome also answers for getCoverArt) go straight through CustomGlideRequest, which
 * builds the getCoverArt URL itself: no content provider, no nested Glide, no deadlock.
 */
final class NdlbImages {

    private NdlbImages() {
    }

    static void load(Context ctx, ImageView iv, String idOrUrl) {
        if (ctx == null || iv == null || TextUtils.isEmpty(idOrUrl)) {
            return;
        }
        if (idOrUrl.startsWith("http")) {
            Glide.with(ctx).load(idOrUrl).into(iv);
        } else {
            CustomGlideRequest.Builder
                    .from(ctx, idOrUrl, CustomGlideRequest.ResourceType.Album)
                    .build()
                    .into(iv);
        }
    }

    /** True when the cause chain carries an HTTP 404: the archive simply has no art for it. */
    private static boolean is404(@androidx.annotation.Nullable Throwable e) {
        Throwable t = e;
        for (int depth = 0; t != null && depth < 8; depth++) {
            if (t instanceof com.bumptech.glide.load.HttpException
                    && ((com.bumptech.glide.load.HttpException) t).getStatusCode() == 404) {
                return true;
            }
            // The app's own fetcher (IPv6StringLoader$IPv6StreamFetcher) reports it as a plain
            // IOException — "Request failed with status code: 404" — so the class check alone
            // never fired and the 404 rows stayed on screen (measured on the AVD, ndlb.74).
            final String m = t.getMessage();
            if (m != null && m.contains("status code: 404")) return true;
            t = t.getCause();
        }
        return false;
    }

    /**
     * Same load, plus "it answered nothing": a Cover Art Archive URL for a release group with no
     * art is a 404, and the row then showed the grey disc placeholder (owner, 2026-12-22: "some
     * are missing images … if album info is missing it shouldnt show"). `onFail` runs on the main
     * thread when the load really failed, so the row can be taken out of the list.
     */
    static void loadOrFail(Context ctx, ImageView iv, String idOrUrl, final Runnable onFail) {
        if (ctx == null || iv == null) return;
        if (TextUtils.isEmpty(idOrUrl)) {
            if (onFail != null) onFail.run();
            return;
        }
        if (!idOrUrl.startsWith("http")) {
            load(ctx, iv, idOrUrl);
            return;
        }
        Glide.with(ctx).load(idOrUrl).listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
            @Override
            public boolean onLoadFailed(@androidx.annotation.Nullable com.bumptech.glide.load.engine.GlideException e,
                                        Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target,
                                        boolean isFirstResource) {
                // Only a cover the archive does not have (404) takes the row out. Any other failure
                // is this device (offline, timeout) and must not empty the whole rail (audit
                // ndlb.73 MEDIUM 5).
                if (onFail != null && is404(e)) onFail.run();
                return false;
            }

            @Override
            public boolean onResourceReady(android.graphics.drawable.Drawable resource, Object model,
                                           com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target,
                                           com.bumptech.glide.load.DataSource dataSource, boolean isFirstResource) {
                return false;
            }
        }).into(iv);
    }
}
