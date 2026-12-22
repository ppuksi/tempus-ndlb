package com.eddyizm.tempus.ndlb;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The playing artist's page payloads in memory (owner, 2026-12-22: warm only the artist page of
 * the artist that is playing, so "Go to artist" opens at once).
 *
 * Three answers make the artist page slow and none of them change within minutes: the MusicBrainz
 * id resolved from the artist's NAME (used by the library page's missing-albums section), the
 * discography (`GET /artist?mbid=`) and the top songs (`GET /top-songs`). {@link NdlbPrefetch}
 * fills them five seconds after a track settles; both artist screens read them here first.
 *
 * Static and process-wide; the prefetch writes from a worker thread, the pages read on the main
 * thread, so every access goes through the synchronized maps.
 */
public final class NdlbArtistCache {
    /** The bridge caches these for days; ten minutes of memory keeps a page visit instant. */
    public static final long TTL_MS = 10 * 60 * 1000L;

    private static final class Entry<T> {
        final T value;
        final long at;

        Entry(T value) {
            this.value = value;
            this.at = System.currentTimeMillis();
        }

        boolean fresh() {
            return System.currentTimeMillis() - at < TTL_MS;
        }
    }

    private static final Map<String, Entry<String>> MBIDS =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Entry<NdlbOutcome<NdlbArtistInfo>>> INFOS =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Entry<NdlbOutcome<NdlbTopSongs>>> TOPS =
            Collections.synchronizedMap(new LinkedHashMap<>());

    private NdlbArtistCache() {
    }

    /** Drop everything: called when the bridge base URL changes (audit F3, 2026-12-22). */
    public static void clear() {
        synchronized (MBIDS) {
            MBIDS.clear();
        }
        synchronized (INFOS) {
            INFOS.clear();
        }
        synchronized (TOPS) {
            TOPS.clear();
        }
    }

    /** Names are compared folded: "Armin van Buuren" and "armin van buuren" are one artist. */
    private static String key(@Nullable String name) {
        return name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /* ---------- name -> MusicBrainz id ---------- */

    /**
     * A WARM-UP HINT only: the prefetch uses it to avoid re-resolving the playing artist. It is
     * keyed by folded NAME, so two artists sharing a name collide — never answer a page from it
     * (audit F1, 2026-12-22: `NdlbSection.resolveMbidByName` must use the /search exact hit).
     */

    public static void putMbid(@Nullable String name, @Nullable String mbid) {
        if (mbid == null || mbid.isEmpty()) return;
        String k = key(name);
        if (k.isEmpty()) return;
        synchronized (MBIDS) {
            MBIDS.put(k, new Entry<>(mbid));
        }
    }

    @Nullable
    public static String mbid(@Nullable String name) {
        String k = key(name);
        if (k.isEmpty()) return null;
        synchronized (MBIDS) {
            Entry<String> e = MBIDS.get(k);
            return e != null && e.fresh() ? e.value : null;
        }
    }

    /* ---------- discography ---------- */

    public static void putInfo(@Nullable String mbid, @Nullable NdlbOutcome<NdlbArtistInfo> out) {
        if (mbid == null || mbid.isEmpty() || out == null) return;
        synchronized (INFOS) {
            INFOS.put(mbid, new Entry<>(out));
        }
    }

    @Nullable
    public static NdlbOutcome<NdlbArtistInfo> info(@Nullable String mbid) {
        if (mbid == null || mbid.isEmpty()) return null;
        synchronized (INFOS) {
            Entry<NdlbOutcome<NdlbArtistInfo>> e = INFOS.get(mbid);
            return e != null && e.fresh() ? e.value : null;
        }
    }

    /* ---------- top songs (per limit: the artist page asks 20, the section asks 10) ---------- */

    public static void putTopSongs(@Nullable String mbid, int limit, @Nullable NdlbOutcome<NdlbTopSongs> out) {
        if (mbid == null || out == null) return;
        synchronized (TOPS) {
            TOPS.put(mbid + "|" + limit, new Entry<>(out));
        }
    }

    @Nullable
    public static NdlbOutcome<NdlbTopSongs> topSongs(@Nullable String mbid, int limit) {
        if (mbid == null || mbid.isEmpty()) return null;
        synchronized (TOPS) {
            Entry<NdlbOutcome<NdlbTopSongs>> e = TOPS.get(mbid + "|" + limit);
            return e != null && e.fresh() ? e.value : null;
        }
    }
}
