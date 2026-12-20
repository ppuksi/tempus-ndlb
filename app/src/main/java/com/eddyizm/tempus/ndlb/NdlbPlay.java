package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import com.eddyizm.tempus.R;

/**
 * "Play this artist/title through the app's own player".
 *
 * Same rule the Discover tab has used since ndlb.9: exact title first, else the same BASE title
 * (brackets dropped, so a Deezer "Mixed" matches a library "Original Mix"), never a first-result
 * guess, a short retry because Navidrome needs a moment to index a file that just landed, and a
 * toast when the library really has nothing. Shared so the Downloads tab plays a fetched track
 * exactly the way the row that fetched it does.
 */
public final class NdlbPlay {
    private NdlbPlay() {
    }

    public static void play(final Context ctx, final String artist, final String title) {
        if (ctx == null || TextUtils.isEmpty(title)) return;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            com.eddyizm.tempus.subsonic.models.Child found = null;
            for (int attempt = 0; attempt < 3 && found == null; attempt++) {
                if (attempt > 0) {
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                found = searchOwnSong(artist == null ? "" : artist, title);
            }
            final com.eddyizm.tempus.subsonic.models.Child song = found;
            main.post(() -> {
                if (song == null) {
                    Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found, title), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                    com.eddyizm.tempus.service.MediaManager.startQueue(
                            ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                                    .getMediaBrowserListenableFuture(), song);
                    if (ctx instanceof com.eddyizm.tempus.ui.activity.MainActivity) {
                        ((com.eddyizm.tempus.ui.activity.MainActivity) ctx).setBottomSheetInPeek(true);
                    }
                }
            });
        }).start();
    }

    /** One Navidrome search for a library copy of (artist, title); null when nothing matches. */
    private static com.eddyizm.tempus.subsonic.models.Child searchOwnSong(String artist, String title) {
        try {
            retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                    com.eddyizm.tempus.App.getSubsonicClientInstance(false).getSearchingClient()
                            .search3((artist + " " + NdlbText.baseTitle(title)).trim(), 10, 0, 0, 0, 0, 0).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null
                    && r.body().getSubsonicResponse().getSearchResult3() != null) {
                java.util.List<com.eddyizm.tempus.subsonic.models.Child> songs =
                        r.body().getSubsonicResponse().getSearchResult3().getSongs();
                if (songs != null) {
                    String wanted = title.trim().toLowerCase();
                    String wantedBase = NdlbText.baseTitle(title);
                    com.eddyizm.tempus.subsonic.models.Child partial = null;
                    for (com.eddyizm.tempus.subsonic.models.Child c : songs) {
                        if (c.getTitle() == null) continue;
                        String t = c.getTitle().trim().toLowerCase();
                        if (t.equals(wanted)) return c;
                        if (partial == null && NdlbText.baseTitle(c.getTitle()).equals(wantedBase)) partial = c;
                    }
                    return partial;
                }
            }
        } catch (Exception ignored) {
            // silent, like every other read path here
        }
        return null;
    }
}
