package com.eddyizm.tempus.ndlb;

import android.content.Context;

import androidx.annotation.Nullable;

import java.util.LinkedHashMap;

/**
 * The Discover landing's payloads, kept in memory so the tab opens instantly (owner, 2026-12-22:
 * "can it load on background so that discover page is instant?").
 *
 * The landing is seven bridge reads (two charts, the DJ-set rail, the newest albums, the gigs
 * rail, the similar rail for the playing artist, and the remixes) — a second or two of waiting on
 * every visit. They are the same reads for minutes at a time, so they are cached here: the
 * landing paints from this in one frame, and {@link NdlbPrefetch} refreshes the entries in the
 * background five seconds after the playing track settles, so the cache is warm before the tab is
 * even opened.
 *
 * Static and process-wide (one cache, not one per fragment), volatile fields because the prefetch
 * writes them from a worker thread while the landing reads them on the main thread.
 */
public final class NdlbLandingCache {
    /** How long a remembered landing payload is considered current. */
    public static final long TTL_MS = 5 * 60 * 1000L;

    private static volatile LinkedHashMap<String, NdlbChart> charts;
    private static volatile long chartsAt;

    private static volatile NdlbOutcome<NdlbDjSets> setsOut;
    private static volatile NdlbOutcome<NdlbLatest> latestOut;
    private static volatile NdlbOutcome<NdlbGigsResponse> gigsOut;
    private static volatile String gigsLoc = "";
    private static volatile long railsAt;

    private static volatile NdlbOutcome<NdlbSimilarSongs> simOut;
    private static volatile String simSeed = "";
    private static volatile long simAt;

    private NdlbLandingCache() {
    }

    /* ---------- invalidation ---------- */

    /**
     * Drop everything: called when the bridge base URL changes (audit F3, 2026-12-22). The caches
     * are process-wide and were not keyed by the URL, so the first frame after pointing at another
     * bridge could otherwise paint the previous bridge's charts and rails.
     */
    public static void clear() {
        charts = null;
        chartsAt = 0L;
        setsOut = null;
        latestOut = null;
        gigsOut = null;
        gigsLoc = "";
        railsAt = 0L;
        simOut = null;
        simSeed = "";
        simAt = 0L;
    }

    private static boolean fresh(long at) {
        return at > 0 && System.currentTimeMillis() - at < TTL_MS;
    }

    /* ---------- charts ---------- */

    public static void putCharts(@Nullable LinkedHashMap<String, NdlbChart> loaded) {
        if (loaded == null || loaded.isEmpty()) return;
        charts = loaded;
        chartsAt = System.currentTimeMillis();
    }

    /** The cached chart top-5s (genre -> chart), or null when absent or stale. */
    @Nullable
    public static LinkedHashMap<String, NdlbChart> charts() {
        return fresh(chartsAt) ? charts : null;
    }

    /* ---------- the rails (DJ sets / newest albums / gigs) ---------- */

    public static void putRails(@Nullable Context ctx,
                                @Nullable NdlbOutcome<NdlbDjSets> sets,
                                @Nullable NdlbOutcome<NdlbLatest> latest,
                                @Nullable NdlbOutcome<NdlbGigsResponse> gigs) {
        // Only an Ok answer is worth remembering: a failed one stored as "fresh" made the landing
        // fast path keep an empty rail for the whole TTL with no retry (audit F2, 2026-12-22).
        setsOut = okOnly(sets);
        latestOut = okOnly(latest);
        gigsOut = okOnly(gigs);
        gigsLoc = gigsLocOf(ctx);
        if (setsOut != null || latestOut != null || gigsOut != null) {
            railsAt = System.currentTimeMillis();
        }
    }

    @Nullable
    private static <T> NdlbOutcome<T> okOnly(@Nullable NdlbOutcome<T> out) {
        return out instanceof NdlbOutcome.Ok ? out : null;
    }

    public static boolean railsFresh() {
        return fresh(railsAt);
    }

    @Nullable
    public static NdlbOutcome<NdlbDjSets> setsOut() {
        return fresh(railsAt) ? setsOut : null;
    }

    @Nullable
    public static NdlbOutcome<NdlbLatest> latestOut() {
        return fresh(railsAt) ? latestOut : null;
    }

    /** The cached gigs rail, only when it was fetched for the same saved location. */
    @Nullable
    public static NdlbOutcome<NdlbGigsResponse> gigsOut(@Nullable Context ctx) {
        if (!fresh(railsAt)) return null;
        if (!gigsLocOf(ctx).equals(gigsLoc)) return null;
        return gigsOut;
    }

    @Nullable
    private static String gigsLocOf(@Nullable Context ctx) {
        if (ctx == null) return "";
        String loc = NdlbSettings.INSTANCE.gigsLoc(ctx);
        return loc == null ? "" : loc;
    }

    /* ---------- the similar rail (per seed artist) ---------- */

    public static void putSimilar(@Nullable String seedId, @Nullable NdlbOutcome<NdlbSimilarSongs> out) {
        if (seedId == null || seedId.isEmpty() || out == null) return;
        // Only a usable answer is remembered. A Fail or a pending answer with nothing in it used
        // to be cached here and came back non-null on every landing open: the rail was invisible
        // on a Fail and stuck on "still fetching" on a pending, and the prefetch counted it as
        // warm, so nothing ever retried it (audit ndlb.73 MEDIUM 3). Not caching it means the next
        // landing open simply asks again.
        if (!(out instanceof NdlbOutcome.Ok)) return;
        final NdlbSimilarSongs sim = ((NdlbOutcome.Ok<NdlbSimilarSongs>) out).getValue();
        if ((sim.getItems() == null || sim.getItems().isEmpty())
                && Boolean.TRUE.equals(sim.getPending())) {
            return;
        }
        simSeed = seedId;
        simOut = out;
        simAt = System.currentTimeMillis();
    }

    /**
     * The similar-songs answer for this seed, or null when it belongs to another artist.
     *
     * No TTL while the seed is the same (owner, 2026-12-22: "keep it constant"): the bridge's
     * neighbour walk answers a slightly different set on every call, so a time-based expiry
     * reshuffled the rail under the owner every few minutes. The rail stays as it was for as long
     * as the same artist is the seed; the reload glyph (refresh=1) and a new seed are the only
     * things that change it.
     */
    @Nullable
    public static NdlbOutcome<NdlbSimilarSongs> similarFor(@Nullable String seedId) {
        if (seedId == null || seedId.isEmpty()) return null;
        if (!seedId.equals(simSeed)) return null;
        return simOut;
    }
}
