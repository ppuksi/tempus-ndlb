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
    /** One worker: every tap used to spawn a raw Thread (cassandra D10, 2026-12-20). */
    private static final java.util.concurrent.ExecutorService EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private NdlbPlay() {
    }

    public static void play(final Context ctx, final String artist, final String title) {
        if (ctx == null || TextUtils.isEmpty(title)) return;
        // The app's own playback is about to start: silence any 30 s preview first (audit H2).
        NdlbPreviewer.stopActive();
        final Handler main = new Handler(Looper.getMainLooper());
        EXECUTOR.execute(() -> {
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
                    // The stored keys are lowercased; show the title the way the row does.
                    Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found, NdlbDownloads.pretty(title)),
                            Toast.LENGTH_SHORT).show();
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
        });
    }

    /**
     * Play a library track by its Subsonic id (the Downloads tab's /recent rows carry `songId`).
     * Falls back to the name search when the id is blank or getSong answers nothing.
     */
    public static void playById(final Context ctx, final String songId,
                                final String artist, final String title) {
        if (ctx == null) return;
        if (TextUtils.isEmpty(songId)) {
            play(ctx, artist, title);
            return;
        }
        NdlbPreviewer.stopActive();
        final Handler main = new Handler(Looper.getMainLooper());
        EXECUTOR.execute(() -> {
            com.eddyizm.tempus.subsonic.models.Child found = null;
            try {
                retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                        com.eddyizm.tempus.App.getSubsonicClientInstance(false).getBrowsingClient()
                                .getSong(songId).execute();
                if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null) {
                    found = r.body().getSubsonicResponse().getSong();
                }
            } catch (Exception ignored) {
                // fall through to the name search below
            }
            if (found == null && !TextUtils.isEmpty(title)) {
                // Navidrome needs a moment to index a file that just landed: retry like play() does.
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
            }
            final com.eddyizm.tempus.subsonic.models.Child song = found;
            main.post(() -> {
                if (song == null) {
                    Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found,
                            NdlbDownloads.pretty(title)), Toast.LENGTH_SHORT).show();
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
        });
    }

    /**
     * Open the app's own track menu (SongBottomSheetDialog) for an ndlb row. The sheet wants the
     * library's Child; an ndlb row only carries artist/title (and sometimes a songId), so resolve
     * it by id first and fall back to the same name search play() uses. Without a library copy
     * there is no menu to show: toast, like play does.
     */
    public static void openMenu(final Context ctx, final String songId,
                                final String artist, final String title) {
        if (ctx == null || TextUtils.isEmpty(title)) return;
        final Handler main = new Handler(Looper.getMainLooper());
        EXECUTOR.execute(() -> {
            com.eddyizm.tempus.subsonic.models.Child found = null;
            if (!TextUtils.isEmpty(songId)) {
                try {
                    retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                            com.eddyizm.tempus.App.getSubsonicClientInstance(false).getBrowsingClient()
                                    .getSong(songId).execute();
                    if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null) {
                        found = r.body().getSubsonicResponse().getSong();
                    }
                } catch (Exception ignored) {
                    // fall through to the name search
                }
            }
            if (found == null) found = searchOwnSong(artist == null ? "" : artist, title);
            final com.eddyizm.tempus.subsonic.models.Child song = found;
            main.post(() -> showTrackMenu(ctx, song, artist, title));
        });
    }

    private static void showTrackMenu(Context ctx, com.eddyizm.tempus.subsonic.models.Child song,
                                      String artist, String title) {
        if (song == null) {
            Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found,
                    NdlbDownloads.pretty(title)), Toast.LENGTH_SHORT).show();
            return;
        }
        android.app.Activity act = null;
        Context c = ctx;
        while (c instanceof android.content.ContextWrapper && act == null) {
            if (c instanceof android.app.Activity) act = (android.app.Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        if (act == null) return;
        if (!(act instanceof com.eddyizm.tempus.ui.activity.MainActivity)) return;
        androidx.navigation.NavController nc =
                ((com.eddyizm.tempus.ui.activity.MainActivity) act).navController;
        if (nc == null) return;
        android.os.Bundle b = new android.os.Bundle();
        b.putParcelable(com.eddyizm.tempus.util.Constants.TRACK_OBJECT, song);
        try {
            nc.navigate(R.id.songBottomSheetDialog, b);
        } catch (Exception e) {
            android.util.Log.w("NdlbPlay", "track menu failed: " + e);
        }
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
                    String art = artist == null ? "" : artist.trim().toLowerCase();
                    com.eddyizm.tempus.subsonic.models.Child partial = null;
                    com.eddyizm.tempus.subsonic.models.Child loose = null;
                    for (com.eddyizm.tempus.subsonic.models.Child c : songs) {
                        if (c.getTitle() == null) continue;
                        String t = c.getTitle().trim().toLowerCase();
                        boolean artistOk = art.isEmpty()
                                || (c.getArtist() != null && c.getArtist().toLowerCase().contains(art));
                        if (t.equals(wanted)) {
                            if (artistOk) return c;
                            if (loose == null) loose = c;
                            continue;
                        }
                        if (artistOk && partial == null
                                && NdlbText.baseTitle(c.getTitle()).equals(wantedBase)) partial = c;
                    }
                    return partial != null ? partial : loose;
                }
            }
        } catch (Exception ignored) {
            // silent, like every other read path here
        }
        return null;
    }
}
