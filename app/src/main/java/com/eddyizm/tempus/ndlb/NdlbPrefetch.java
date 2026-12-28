package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Background warm-up for the Discover landing (owner, 2026-12-22: "can it load on background so
 * that discover page is instant? ... let's say +5s so it doesn't start background things
 * accidentally on fast song changes").
 *
 * Five seconds after the playing track settles — a new track cancels the pending run, so skipping
 * through a queue does nothing — one worker warms what the app will show next:
 *   1. the landing's own reads (two charts, the DJ-set rail, the newest albums, the gigs rail) into
 *      {@link NdlbLandingCache}, so the Discover tab paints in one frame even on a cold start;
 *   2. the similar-songs rail for the artist that is playing;
 *   3. the remix fan-out for the playing track (the R chip and the track menu's Remixes row then
 *      answer at once instead of saying "still searching").
 *
 * Everything goes through the bridge, which caches each answer itself, so a warm here is cheap and
 * the user's later tap is a cache hit even when the app was killed in between. Requests are
 * sequential on one thread: no burst against the bridge, and a newer track's run supersedes an
 * older one mid-way.
 */
public final class NdlbPrefetch {
    private static final String TAG = "NdlbPrefetch";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** The owner's "+5 s": fast track changes must not start background work. */
    private static final long DELAY_MS = 5000L;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ndlb-prefetch");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static Runnable pending;
    /** Bumped by every track change: a worker run for an older track stops at the next step. */
    private static volatile int token;
    /** The track the timer is armed for: the same track re-observed never re-arms (see below). */
    private static volatile String lastKey = "";
    /** When the timer for `lastKey` was armed: lets a long-playing track re-warm once the
     *  landing cache has gone stale (audit F4, 2026-12-22). */
    private static volatile long lastWarmAt = 0L;

    private NdlbPrefetch() {
    }

    /** Called when the bridge base URL changes: the next track observation must arm again. */
    public static void reset() {
        lastKey = "";
        lastWarmAt = 0L;
        // An in-flight warm belonged to the OLD bridge: without the bump it finished after the
        // caches were cleared and wrote the old charts/similar back in (audit ndlb.73 LOW 8).
        token++;
        if (pending != null) MAIN.removeCallbacks(pending);
        pending = null;
    }

    /** Called on every metadata change of a music track (see NdlbNowPlaying.observe). */
    public static void onTrack(Context ctx, String artistId, String artist, String title) {
        if (ctx == null) return;
        final String id = artistId == null ? "" : artistId;
        final String name = artist == null ? "" : artist;
        final String tr = title == null ? "" : title;
        // The player re-emits its metadata for reasons that are not a track change (play/pause, a
        // notification update). Re-arming on those would push the 5 s timer forward forever, so
        // the same track never re-arms inside the landing TTL — but once that cache has gone stale
        // the same track DOES re-warm (a track that plays for an hour must not leave Discover
        // cold), and a different track always arms.
        final String key = id + "|" + tr + "|" + name;
        final long now = System.currentTimeMillis();
        if (key.equals(lastKey) && now - lastWarmAt < NdlbLandingCache.TTL_MS) return;
        lastKey = key;
        lastWarmAt = now;
        final Context app = ctx.getApplicationContext();
        final int mine = ++token;
        if (pending != null) MAIN.removeCallbacks(pending);
        pending = () -> WORKER.execute(() -> warm(app, mine, id, name, tr));
        MAIN.postDelayed(pending, DELAY_MS);
    }

    /**
     * Called when the app process starts (MainActivity.onCreate): the landing and the "More like
     * …" rail are warmed before the owner ever opens the tab, so Discover paints from memory on
     * the first visit and the rail is the same one he left (owner, 2026-12-22: "should load on
     * background so it is ready to use when land on discover page. And keep it constant").
     * A cold start has no track change to hang the +5 s rule on, so this arms after 1 s.
     */
    public static void onAppStart(final Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        // Every process start: the gigs service is a bridge module now, so a gigs address left by
        // an older build is dropped (never read), and the module gate is asked once so the Gigs
        // tab is already decided when the owner first opens Discover.
        NdlbSettings.INSTANCE.dropStaleGigsUrl(app);
        NdlbModules.refresh(app);
        final String id = NdlbNowPlaying.artistId(app);
        final String name = NdlbNowPlaying.artistName(app);
        final String tr = NdlbNowPlaying.trackTitle(app);
        if (TextUtils.isEmpty(id)) return;
        NdlbOutcome<NdlbSimilarSongs> have = NdlbLandingCache.similarFor(id);
        if (have instanceof NdlbOutcome.Ok && NdlbLandingCache.railsFresh()
                && NdlbLandingCache.charts() != null) {
            return;   // already warm
        }
        // The SAME key shape as onTrack: a restored track's first metadata emission then matches
        // and does nothing. With its own "start|id" key it re-armed, bumped the token and aborted
        // the 1 s warm mid-flight, only to start the same reads again at +5 s (audit ndlb.73
        // MEDIUM 7) — and with title "" the remix warm was skipped too.
        final String key = id + "|" + tr + "|" + name;
        if (key.equals(lastKey) && System.currentTimeMillis() - lastWarmAt < NdlbLandingCache.TTL_MS) {
            return;
        }
        lastKey = key;
        lastWarmAt = System.currentTimeMillis();
        final int mine = ++token;
        if (pending != null) MAIN.removeCallbacks(pending);
        pending = () -> WORKER.execute(() -> warm(app, mine, id, name, tr));
        MAIN.postDelayed(pending, 1000L);
    }

    private static boolean superseded(int mine) {
        return mine != token;
    }

    private static void warm(Context app, int mine, String artistId, String artist, String title) {
        try {
            if (!NdlbSettings.INSTANCE.isConfigured(app)) return;
            Log.i(TAG, "warming landing + similar + remixes for " + artist + " / " + title);

            // 0. the chart table (GET /chart-catalog): 11 KB of bridge data, cached for its TTL, so
            //    the Top Lists page opens on the bridge's own groups instead of the built-in table
            if (superseded(mine)) return;
            NdlbCharts.ensure(app);

            // 1. the landing payloads
            LinkedHashMap<String, NdlbChart> charts = new LinkedHashMap<>();
            for (String g : new String[]{"all", "trance"}) {
                if (superseded(mine)) return;
                NdlbChart c = value(NdlbApi.INSTANCE.charts(app, g, 10));
                if (c != null && c.getItems() != null && !c.getItems().isEmpty()) charts.put(g, c);
            }
            if (superseded(mine)) return;
            NdlbLandingCache.putCharts(charts);
            NdlbOutcome<NdlbDjSets> setsOut = NdlbApi.INSTANCE.djSets(app, 12);
            if (superseded(mine)) return;
            NdlbOutcome<NdlbLatest> latestOut = NdlbApi.INSTANCE.latest(app, 18);
            if (superseded(mine)) return;
            // The gigs rail is a gigs-module surface: refresh the module gate (worker form) and
            // make no gigs read while the bridge says the module is not ready.
            NdlbOutcome<NdlbGigsResponse> gigsOut = NdlbModules.ensureGigsReady(app)
                    ? NdlbApi.INSTANCE.gigsEvents(app, isoDay(0), isoDay(120), "date",
                    null, null, null, false, 6, 0, NdlbSettings.INSTANCE.gigsLoc(app))
                    : null;
            if (superseded(mine)) return;
            NdlbLandingCache.putRails(app, setsOut, latestOut, gigsOut);

            // 2. the similar rail for the artist that is playing — only when there is nothing for
            //    this seed yet: a warm re-fetch answered a slightly different neighbour set and
            //    reshuffled the rail the owner was reading ("keep it constant", 2026-12-22).
            if (!TextUtils.isEmpty(artistId)) {
                if (superseded(mine)) return;
                NdlbOutcome<NdlbSimilarSongs> have = NdlbLandingCache.similarFor(artistId);
                if (have == null || !(have instanceof NdlbOutcome.Ok)) {
                    NdlbLandingCache.putSimilar(artistId,
                            NdlbApi.INSTANCE.similarSongs(app, artistId, 12, false));
                }
            }

            // 3. the remix fan-out for the playing track (bridge-side cache; answer discarded)
            String credit = NdlbText.firstArtist(artist);
            if (!TextUtils.isEmpty(title) && !TextUtils.isEmpty(credit)) {
                if (superseded(mine)) return;
                NdlbApi.INSTANCE.remixes(app, title, credit, 12, false);
            }

            // 4. the artist page of the artist that is playing (owner, 2026-12-22: only this one):
            //    the name -> MusicBrainz id resolve, the discography, the top songs (both limits the
            //    two screens ask for) and the library missing-albums answer, so "Go to artist" and
            //    the Discover artist page open from NdlbArtistCache / the seeded section cache.
            if (!TextUtils.isEmpty(credit)) {
                if (superseded(mine)) return;
                String mbid = NdlbArtistCache.mbid(credit);
                if (mbid == null) {
                    NdlbSearchResult res = value(NdlbApi.INSTANCE.searchArtists(app, credit, 5));
                    NdlbArtistHit hit = res == null ? null : NdlbText.exactArtist(res.getArtists(), credit);
                    if (hit != null && !TextUtils.isEmpty(hit.getMbid())) {
                        mbid = hit.getMbid();
                        NdlbArtistCache.putMbid(credit, mbid);
                    }
                }
                if (mbid != null && !TextUtils.isEmpty(mbid)) {
                    if (superseded(mine)) return;
                    NdlbArtistCache.putInfo(mbid, NdlbApi.INSTANCE.artistInfo(app, mbid, false));
                    if (superseded(mine)) return;
                    NdlbArtistCache.putTopSongs(mbid, 20,
                            NdlbApi.INSTANCE.topSongs(app, mbid, credit, 20));
                    if (superseded(mine)) return;
                    NdlbArtistCache.putTopSongs(mbid, 10,
                            NdlbApi.INSTANCE.topSongs(app, mbid, credit, 10));
                }
                if (!TextUtils.isEmpty(artistId)) {
                    if (superseded(mine)) return;
                    // the library artist page's missing-albums section (/missing?id=<nd artist id>):
                    // seeding its cache makes that page render before any read
                    NdlbMissing missing = value(NdlbApi.INSTANCE.missing(app, artistId, false));
                    if (missing != null) NdlbSection.seedCache(artistId, missing);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "warm-up failed: " + t);
        }
    }

    private static <T> T value(NdlbOutcome<T> out) {
        if (out instanceof NdlbOutcome.Ok) {
            //noinspection unchecked
            return ((NdlbOutcome.Ok<T>) out).getValue();
        }
        return null;
    }

    private static String isoDay(int plusDays) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date(System.currentTimeMillis() + plusDays * 86400000L));
    }
}
