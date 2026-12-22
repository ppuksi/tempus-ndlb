package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.Nullable;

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
    /**
     * The list sweep runs on its OWN worker: it resolves up to a full screen of rows, and it must
     * never sit in front of play()/playById()/openMenu() on EXECUTOR — one hung row used to freeze
     * every tap for the 30 s read timeout (audit ndlb.73 HIGH 1).
     */
    private static final java.util.concurrent.ExecutorService SWEEP =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    /** Newest list tap wins: an older sweep finishing late must not start its queue on top. */
    private static final java.util.concurrent.atomic.AtomicInteger PLAY_GEN =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Hard ceiling for the whole sweep (the tapped row first), so a dead row cannot stall it. */
    private static final long ROW_WAIT_MS = 8000L;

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
     * One row of a playable list (the Downloads tab's Tracks and Bridge views). The list IS the
     * queue: the top row is the first track, the bottom row the last, so the player's previous
     * goes up the list and next goes down it (owner, 2026-12-22: "when you click song it should
     * make a automatic list … basicly top song is left most and bottom is right most").
     */
    public static final class Row {
        public final String songId;
        public final String artist;
        public final String title;

        public Row(@Nullable String songId, @Nullable String artist, @Nullable String title) {
            this.songId = songId;
            this.artist = artist;
            this.title = title;
        }
    }

    /**
     * Play a whole list: every row is resolved to its library song (its own id first, then the
     * name search, one attempt each), in a small pool so a 60-row list does not take seconds.
     * Rows that resolve nothing are dropped and the tapped row keeps its place in what is left;
     * when the tapped row itself cannot be found, the old single-track toast appears instead of
     * starting the wrong song.
     */
    public static void playList(final Context ctx, final java.util.List<Row> rows, final int index) {
        if (ctx == null || rows == null || rows.isEmpty()) return;
        NdlbPreviewer.stopActive();
        final int tapped = Math.max(0, Math.min(index, rows.size() - 1));
        final int mine = PLAY_GEN.incrementAndGet();
        final Handler main = new Handler(Looper.getMainLooper());
        SWEEP.execute(() -> {
            final int n = rows.size();
            final com.eddyizm.tempus.subsonic.models.Child[] got =
                    new com.eddyizm.tempus.subsonic.models.Child[n];
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(Math.min(6, Math.max(1, n)));
            // the tapped row goes to the pool first so its answer is never queued behind the rest
            final int[] order = new int[n];
            int k = 0;
            order[k++] = tapped;
            for (int i = 0; i < n; i++) {
                if (i != tapped) order[k++] = i;
            }
            final java.util.concurrent.Future<?>[] futures =
                    new java.util.concurrent.Future<?>[n];
            for (int j = 0; j < n; j++) {
                final int at = order[j];
                futures[at] = pool.submit(() -> got[at] = resolveRow(rows.get(at)));
            }
            // one deadline for the whole sweep: a row that never answers has no place in the queue
            final long deadline = System.nanoTime() + ROW_WAIT_MS * 1_000_000L;
            for (int j = 0; j < n; j++) {
                final int at = order[j];
                try {
                    final long left = (deadline - System.nanoTime()) / 1_000_000L;
                    futures[at].get(Math.max(1L, left), java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    futures[at].cancel(true);
                }
            }
            pool.shutdownNow();
            final java.util.List<com.eddyizm.tempus.subsonic.models.Child> songs =
                    new java.util.ArrayList<>();
            int start = -1;
            for (int i = 0; i < n; i++) {
                if (got[i] == null) continue;
                if (i == tapped) start = songs.size();
                songs.add(got[i]);
            }
            final int startIndex = start;
            final String tappedTitle = rows.get(tapped).title == null ? "" : rows.get(tapped).title;
            main.post(() -> {
                if (mine != PLAY_GEN.get()) return;   // a newer tap owns the player now
                if (startIndex < 0 || songs.isEmpty()) {
                    Toast.makeText(ctx, ctx.getString(R.string.ndlb_play_not_found,
                            NdlbDownloads.pretty(tappedTitle)), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (ctx instanceof com.eddyizm.tempus.ui.activity.base.BaseActivity) {
                    com.eddyizm.tempus.service.MediaManager.startQueue(
                            ((com.eddyizm.tempus.ui.activity.base.BaseActivity) ctx)
                                    .getMediaBrowserListenableFuture(), songs, startIndex);
                    if (ctx instanceof com.eddyizm.tempus.ui.activity.MainActivity) {
                        ((com.eddyizm.tempus.ui.activity.MainActivity) ctx).setBottomSheetInPeek(true);
                    }
                }
            });
        });
    }

    /** One list row -> its library song: its own id first, then the exact-title name search. */
    private static com.eddyizm.tempus.subsonic.models.Child resolveRow(final Row r) {
        if (r == null) return null;
        com.eddyizm.tempus.subsonic.models.Child found = null;
        if (!TextUtils.isEmpty(r.songId)) found = byId(r.songId);
        if (found == null && !TextUtils.isEmpty(r.title)) {
            found = searchOwnSong(r.artist == null ? "" : r.artist, r.title);
        }
        if (found != null && TextUtils.isEmpty(found.getId())) found = null;
        return found;
    }

    /** getSong(id): null on any failure. */
    private static com.eddyizm.tempus.subsonic.models.Child byId(String songId) {
        try {
            retrofit2.Response<com.eddyizm.tempus.subsonic.base.ApiResponse> r =
                    com.eddyizm.tempus.App.getSubsonicClientInstance(false).getBrowsingClient()
                            .getSong(songId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getSubsonicResponse() != null) {
                return r.body().getSubsonicResponse().getSong();
            }
        } catch (Exception ignored) {
            // silent, like every other read path here
        }
        return null;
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
