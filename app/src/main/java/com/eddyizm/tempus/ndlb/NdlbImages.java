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
}
