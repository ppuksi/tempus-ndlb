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
        setsOut = sets;
        latestOut = latest;
        gigsOut = gigs;
        gigsLoc = gigsLocOf(ctx);
        railsAt = System.currentTimeMillis();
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
        simSeed = seedId;
        simOut = out;
        simAt = System.currentTimeMillis();
    }

    /** The similar-songs answer for this seed, or null when it is another artist's or stale. */
    @Nullable
    public static NdlbOutcome<NdlbSimilarSongs> similarFor(@Nullable String seedId) {
        if (seedId == null || seedId.isEmpty()) return null;
        if (!fresh(simAt) || !seedId.equals(simSeed)) return null;
        return simOut;
    }
}
