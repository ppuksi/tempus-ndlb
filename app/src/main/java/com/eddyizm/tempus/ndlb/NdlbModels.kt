package com.eddyizm.tempus.ndlb

/**
 * Wire models for the navidrome-lidarr-bridge (`/missing`, `/request`, `/request-discography`).
 *
 * Contract: docs/API-CONTRACT.md in the tempus-ndlb project. Two things about it are easy to get
 * wrong and are why every field here is nullable:
 *
 *  - `/missing` has TWO envelope shapes. A monitored artist returns artist, monitored, owned,
 *    artistMbid, lidarrArtistId, discogsPressingsHidden, missing[] and held[]. An artist Lidarr has
 *    not imported returns `{artist, monitored:false, owned, missing:[], hint}` with those four keys
 *    ABSENT. In a 594-artist library where Lidarr monitors a handful, the second shape is the common
 *    one. Non-null Kotlin primitives would throw on it.
 *  - `year` is a STRING and can be empty (`""`), never an int (the bridge does
 *    `(releaseDate or "")[:4]`). A Discogs row also carries `id: null` and `requestable: false`.
 */
data class NdlbAlbum(
    val id: Int? = null,
    val title: String? = null,
    val year: String? = null,
    val type: String? = null,
    val requestable: Boolean? = null,
    val mbid: String? = null,
    val requested: Boolean? = null,
    val cover: String? = null,
    val ndId: String? = null,
) {
    /** A row the user can actually request: the bridge gave us a MusicBrainz id and said yes. */
    val isRequestable: Boolean
        get() = requestable == true && !mbid.isNullOrBlank() && requested != true
}

data class NdlbMissing(
    val artist: String? = null,
    val monitored: Boolean? = null,
    val owned: Int? = null,
    val hint: String? = null,
    val missing: List<NdlbAlbum>? = null,
    val held: List<NdlbAlbum>? = null,
    val artistMbid: String? = null,
    val lidarrArtistId: Int? = null,
    val discogsPressingsHidden: Int? = null,
) {
    /** Rows the app should draw. Never `held`: v1 ignores it (ADR-10). */
    val rows: List<NdlbAlbum>
        get() = missing.orEmpty()

    /** True when there is nothing to show and no explanation either. */
    val isEmpty: Boolean
        get() = rows.isEmpty() && hint.isNullOrBlank()
}

/** `POST /request` -> {"requested": "<title>", "albumId": <int>} (+ "alreadyOwned": true). */
data class NdlbRequestResult(
    val requested: String? = null,
    val albumId: Int? = null,
    val alreadyOwned: Boolean? = null,
)

/** `POST /request-discography` -> artist, requested[], skipped[], failed[], count. */
data class NdlbDiscographyResult(
    val artist: String? = null,
    val requested: List<String>? = null,
    val skipped: List<String>? = null,
    val failed: List<NdlbFailure>? = null,
    val count: Int? = null,
)

data class NdlbFailure(
    val title: String? = null,
    val error: String? = null,
)

/* ---------- Discover half (docs/DISCOVER-CONTRACT.md) ---------- */

/** `artist` object as /discover and /artist return it. `id` is the Navidrome id, `mbid` the MB id. */
data class NdlbArtistRef(
    val id: String? = null,
    val name: String? = null,
    val mbid: String? = null,
)

/** One row of `GET /discover` -> similar[]. */
data class NdlbSimilarArtist(
    val mbid: String? = null,
    val name: String? = null,
    val score: Int? = null,
    val owned: Boolean? = null,
    val artistId: String? = null,
    val albumCount: Int? = null,
    val matchedBy: String? = null,
)

/** `GET /discover?artist=<navidrome artist id>` — similar artists (ListenBrainz). */
data class NdlbDiscover(
    val artist: NdlbArtistRef? = null,
    val similar: List<NdlbSimilarArtist>? = null,
    val source: String? = null,
)

/** One release-group row of `GET /artist` -> discography[] (with fresh ownership flags). */
data class NdlbDiscoAlbum(
    val mbid: String? = null,
    val title: String? = null,
    val year: String? = null,
    val cover: String? = null,
    val owned: Boolean? = null,
    val albumId: String? = null,
)

/** `GET /artist?mbid=` — MusicBrainz/Wikipedia/Deezer detail + discography. */
data class NdlbArtistInfo(
    val artist: NdlbArtistRef? = null,
    val discographySource: String? = null,   // "musicbrainz" | "deezer" (lumi's fallback)
    val partial: Boolean? = null,
    val discography: List<NdlbDiscoAlbum>? = null,
    val owned: Boolean? = null,
    val artistId: String? = null,
    val albumCount: Int? = null,
    val discographyError: Boolean? = null,
)

data class NdlbTopSong(
    val title: String? = null,
    val album: String? = null,
    val cover: String? = null,
    val durationMs: Int? = null,
    val owned: Boolean? = null,
    /** Deezer track id: `GET /preview?deezerId=` mints a fresh 30 s preview for the row. */
    val deezerId: String? = null,
    /** Signed preview URL inside the payload; expires in ~15 min, so mint fresh at play time. */
    val preview: String? = null,
    /** Subsonic id of the library copy, when the bridge sends one (row menu shortcut). */
    val songId: String? = null,
)

/** `GET /top-songs?mbid=&name=&limit=` — Deezer top tracks. */
data class NdlbTopSongs(
    val songs: List<NdlbTopSong>? = null,
    val count: Int? = null,
)

/**
 * One row of `GET /similar-songs?artist=<nd artist id>`: a fresh track from one of the seed
 * artist's neighbours (the bridge drops what the library already holds). The artist differs per
 * row, which is why this is not a NdlbTopSong.
 */
data class NdlbSimilarItem(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val cover: String? = null,
    val preview: String? = null,
    val deezerId: String? = null,
    val durationMs: Int? = null,
    val owned: Boolean? = null,
    val source: String? = null,
    /** the neighbour this row comes from ("Culture Club" for a Wham! seed) */
    val similarTo: String? = null,
)

data class NdlbSimilarSongs(
    val artist: NdlbArtistRef? = null,
    /** the neighbours the bridge walked (names), oldest-first */
    val neighbours: List<String>? = null,
    val items: List<NdlbSimilarItem>? = null,
    val count: Int? = null,
    val cached: Boolean? = null,
    /** true while the bridge is still resolving the seed / its neighbours */
    val pending: Boolean? = null,
)

/** `POST /request-artist` -> artist, lidarrArtistId, requested[], skipped[], failed[], count. */
data class NdlbArtistRequestResult(
    val artist: String? = null,
    val lidarrArtistId: Int? = null,
    val requested: List<String>? = null,
    val skipped: List<String>? = null,
    val failed: List<NdlbFailure>? = null,
    val count: Int? = null,
)

/** `POST /track` and `GET /track/<id>` -> the tracklane job (fields are allowlisted server-side). */
data class NdlbTrackJob(
    val id: String? = null,
    val artist: String? = null,
    val title: String? = null,
    val status: String? = null,
    val path: String? = null,
    val already: Boolean? = null,
    val error: String? = null,
) {
    /** Terminal in the lane: done/done-ish or failed. Anything else is still in flight. */
    val isTerminal: Boolean
        get() = status in setOf("done", "failed", "not_found", "lane_unhealthy", "error", "cancelled")
}

/* ---------- Discover tab: search, charts, remixes, mixes (bridge 3659-line snapshot) ---------- */

/** `GET /search?q=<artist name>` — MusicBrainz artist search (name -> mbid). */
data class NdlbArtistHit(
    val name: String? = null,
    val mbid: String? = null,
    val disambiguation: String? = null,
    val type: String? = null,
    val country: String? = null,
    val area: String? = null,
    val score: Int? = null,
)

data class NdlbSearchResult(
    val query: String? = null,
    val artists: List<NdlbArtistHit>? = null,
    val cached: Boolean? = null,
)

/** One row of `GET /charts?genre=<key>` (Deezer chart / Top-100 playlist). */
data class NdlbChartItem(
    val owned: Boolean? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val cover: String? = null,
    val preview: String? = null,
    val durationMs: Int? = null,
    val deezerId: String? = null,
    val rank: Int? = null,
    /** Subsonic id of the library copy: the row's 3-dot menu resolves the track straight from it. */
    val songId: String? = null,
)

data class NdlbChart(
    val genre: String? = null,
    val label: String? = null,
    val source: String? = null,
    val items: List<NdlbChartItem>? = null,
    /** true while the bridge is still fetching a cold chart: an empty list is not "no songs". */
    val pending: Boolean? = null,
)

/** `GET /remixes?title=&artist=` — remix variants of one track (Deezer). */
data class NdlbRemixItem(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Int? = null,
    val owned: Boolean? = null,
    /** Deezer track id + signed preview URL: the dialog's grey play glyph auditions the variant. */
    val deezerId: String? = null,
    val preview: String? = null,
    val songId: String? = null,
)

data class NdlbRemixes(
    val title: String? = null,
    val artist: String? = null,
    val items: List<NdlbRemixItem>? = null,
    val count: Int? = null,
    /** true while the bridge is still fanning its sources out: an empty list is NOT "no remixes". */
    val pending: Boolean? = null,
    val cached: Boolean? = null,
    /** per-source row counts (itunes / deezer / musicbrainz / mixlane / soundcloud / beatport / discogs) */
    val sources: Map<String, Int>? = null,
)

/** `GET /mixes?q=` — full-length sets (mixlane, Mixcloud, podcast RSS, Apple Podcasts,
 *  hearthis.at, NTS, House-Mixes; `mixed` = the bridge's fused mixed bag).
 *  Everything after `views` is additive (contract UPDATE 2026-12-20 ~16:45). */
data class NdlbMixItem(
    val title: String? = null,
    val id: String? = null,
    val url: String? = null,
    val durationSec: Int? = null,
    val channel: String? = null,
    val thumbnail: String? = null,
    val views: Long? = null,
    val source: String? = null,
    val sources: List<String>? = null,
    /** yt-dlp source URL for rows whose id is not a YouTube id (house-mixes stream) */
    val downloadUrl: String? = null,
    /** direct audio URL: podcast/Apple rows and the NTS SoundCloud mirror -> Listen */
    val audioUrl: String? = null,
    val uploadDate: String? = null,
    val created: String? = null,
    val inLibrary: Boolean? = null,
    val libraryAlbumId: String? = null,
    val tags: List<String>? = null,
    val feed: String? = null,
) {
    companion object {
        /** Java-friendly factory (the weekly-shows row built the 7-field shape positionally
         *  before v39; a secondary constructor delegating to the primary is a delegation cycle). */
        @JvmStatic
        fun of(title: String?, id: String?, url: String?, durationSec: Int?, channel: String?,
               thumbnail: String?, views: Long?): NdlbMixItem =
            NdlbMixItem(title = title, id = id, url = url, durationSec = durationSec,
                channel = channel, thumbnail = thumbnail, views = views)
    }
}

data class NdlbMixes(
    val query: String? = null,
    val items: List<NdlbMixItem>? = null,
    val count: Int? = null,
    /** whole fused pool on a mixed answer (not just the page); null on single-engine answers */
    val total: Int? = null,
    val source: String? = null,
    /** mixed answers only: engine id -> ok | empty | error */
    val engines: Map<String, String>? = null,
    val asked: List<String>? = null,
    val perSource: Int? = null,
)

/** `GET /mix-engines` — what the bridge can search. */
data class NdlbMixEngines(
    val engines: List<String>? = null,
    val perSource: Int? = null,
)

/** `GET /release-group?mbid=` — album detail + tracklist (the 6.5 album page). */
data class NdlbRGTrack(
    val position: String? = null,
    val title: String? = null,
    val lengthMs: Int? = null,
    val owned: Boolean? = null,
    /** Subsonic id of the library copy, when the bridge sends one (row 3-dot menu). */
    val songId: String? = null,
)

data class NdlbRGAlbum(
    val mbid: String? = null,
    val title: String? = null,
    val year: String? = null,
    val date: String? = null,
    val type: String? = null,
    val label: String? = null,
    val cover: String? = null,
    val trackCount: Int? = null,
    val lengthMs: Int? = null,
    val owned: Boolean? = null,
    val tracks: List<NdlbRGTrack>? = null,
)

data class NdlbReleaseGroup(
    val album: NdlbRGAlbum? = null,
    val artist: NdlbArtistRef? = null,
    val owned: Boolean? = null,
    val albumId: String? = null,
    val partial: Boolean? = null,
    /** The bridge is still warming a cold MusicBrainz answer: `{partial:true, pending:true}`. */
    val pending: Boolean? = null,
)

/** `GET /status` — the bridge's own health line (settings page's "Test connection"). */
data class NdlbStatus(
    val healthy: Boolean? = null,
    val artists: Int? = null,
    val last_sync: String? = null,
    val last_error: String? = null,
)

/** `GET /preview?deezerId=` — a FRESH 30 s preview URL (the signed ones inside /charts expire ~15 min). */
data class NdlbPreview(
    val deezerId: String? = null,
    val preview: String? = null,
)

/** `GET /search-tracks?q=` — Deezer track search (title search), same row shape as chart items. */
data class NdlbTrackSearch(
    val query: String? = null,
    val items: List<NdlbChartItem>? = null,
    val count: Int? = null,
)

/** `GET /mix-meta?id=` — one DJ set's real metadata (the search payload has no upload date). */
data class NdlbMixMeta(
    val id: String? = null,
    val title: String? = null,
    val channel: String? = null,
    val uploadDate: String? = null,
    val durationSec: Long? = null,
    val views: Long? = null,
    val thumbnail: String? = null,
    val description: String? = null,
)

/** `GET /mix-job?id=` — state of a mix download. */
data class NdlbMixJob(
    val id: String? = null,
    val status: String? = null,
    val path: String? = null,
    val error: String? = null,
)

/** `GET /lib-mixes?artist=` — DJ sets already in the Navidrome library for this artist. */
data class NdlbLibMix(
    val albumId: String? = null,
    val name: String? = null,
    val year: Int? = null,
    val songCount: Int? = null,
    val durationSec: Long? = null,
    val cover: String? = null,
)

data class NdlbLibMixes(
    val artist: String? = null,
    val items: List<NdlbLibMix>? = null,
    val count: Int? = null,
)

/* ---------- Gigs & Festivals (the gigs service, its own base URL) ---------- */

data class NdlbGigVenue(
    val name: String? = null,
    val city: String? = null,
    val country: String? = null,
    val address: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
) {
    /** "Stidilä · Helsinki · FI" — whatever of the three the service filled in. */
    val label: String
        get() = listOfNotNull(name, city, country).filter { it.isNotBlank() }.joinToString(" · ")
}

data class NdlbGigLineup(
    val name: String? = null,
    val owned: Boolean? = null,
    val adjacent: Boolean? = null,
    val artistId: String? = null,
    val mbid: String? = null,
)

data class NdlbGigTicket(
    val url: String? = null,
    val vendor: String? = null,
    val priceMin: Double? = null,
    val priceMax: Double? = null,
    val currency: String? = null,
    val soldOut: Boolean? = null,
)

data class NdlbGigLinks(
    val event: String? = null,
    val site: String? = null,
    val tickets: List<NdlbGigTicket>? = null,
)

data class NdlbGigMatch(
    val owned: List<String>? = null,
    val adjacent: List<String>? = null,
    val genres: List<String>? = null,
    val score: Double? = null,
)

data class NdlbGigSource(
    val source: String? = null,
    val url: String? = null,
)

data class NdlbGigEvent(
    val id: String? = null,
    val title: String? = null,
    val start: String? = null,
    val end: String? = null,
    val allDay: Boolean? = null,
    val kind: String? = null,
    val distanceKm: Double? = null,
    val venue: NdlbGigVenue? = null,
    val lineup: List<NdlbGigLineup>? = null,
    val lineupCount: Int? = null,
    val links: NdlbGigLinks? = null,
    val match: NdlbGigMatch? = null,
    val image: String? = null,
    val description: String? = null,
    val saleStart: String? = null,
    val sources: List<NdlbGigSource>? = null,
)

data class NdlbGigSections(
    val soon: List<String>? = null,
    val festivals: List<String>? = null,
    val onSaleSoon: List<String>? = null,
)

data class NdlbGigsHome(
    val label: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class NdlbGigsResponse(
    val events: List<NdlbGigEvent>? = null,
    val total: Int? = null,
    val count: Int? = null,
    val pending: Boolean? = null,
    val cached: Boolean? = null,
    val sections: NdlbGigSections? = null,
    val home: NdlbGigsHome? = null,
    val error: String? = null,
)

/* ---------- DJ sets, weekly shows, new & fresh, recent (bridge) ---------- */

data class NdlbShowLatest(
    val episode: Int? = null,
    val id: String? = null,
    val url: String? = null,
    val title: String? = null,
    val uploadDate: String? = null,
    val durationSec: Long? = null,
    val views: Long? = null,
    val channel: String? = null,
)

data class NdlbShow(
    val key: String? = null,
    val label: String? = null,
    val query: String? = null,
    val user: Boolean? = null,
    val latest: NdlbShowLatest? = null,
    val ownedMax: Int? = null,
    val behind: Int? = null,
)

data class NdlbShows(
    val items: List<NdlbShow>? = null,
    val cached: Boolean? = null,
    /** true while the bridge is still fetching a cold /shows answer. */
    val pending: Boolean? = null,
    /** Labels of built-in shows the owner dropped (POST /follow {"remove": ...}). */
    val hidden: List<String>? = null,
)

data class NdlbDjSet(
    val albumId: String? = null,
    val name: String? = null,
    val artist: String? = null,
    val year: Int? = null,
    val created: String? = null,
    val songCount: Int? = null,
    val durationSec: Long? = null,
    val cover: String? = null,
    val why: String? = null,
)

data class NdlbDjSets(
    val items: List<NdlbDjSet>? = null,
    val total: Int? = null,
    val count: Int? = null,
    /** true while the bridge is still fetching a cold /dj-sets answer. */
    val pending: Boolean? = null,
)

data class NdlbLatestArtist(
    val mbid: String? = null,
    val name: String? = null,
    val country: String? = null,
    val image: String? = null,
    val owned: Boolean? = null,
    val artistId: String? = null,
)

data class NdlbLatestAlbum(
    val mbid: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artistMbid: String? = null,
    val date: String? = null,
    val cover: String? = null,
)

data class NdlbLatestSong(
    val title: String? = null,
    val artist: String? = null,
    val genre: String? = null,
    val link: String? = null,
    val published: String? = null,
    val source: String? = null,
    val deezerId: String? = null,
    val preview: String? = null,
)

data class NdlbLatest(
    val artists: List<NdlbLatestArtist>? = null,
    val albums: List<NdlbLatestAlbum>? = null,
    val songs: List<NdlbLatestSong>? = null,
)

data class NdlbRecentAlbum(
    val albumId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    /** cover art id from the bridge (`al-...`) - the grid used to pass albumId and had no art field */
    val cover: String? = null,
    val songCount: Int? = null,
    val duration: Long? = null,
    val year: Int? = null,
    val created: String? = null,
)

/**
 * One row of `GET /recent`'s `tracks` array: the library track that was actually added.
 *
 * The album list alone read as "album name only" on the phone (owner, 2026-12-21): a run of
 * single-track releases all carried the same album title. `tracks` carries the real track names.
 */
data class NdlbRecentTrack(
    val songId: String? = null,
    val cover: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Int? = null,
    val owned: Boolean? = null,
)

data class NdlbRecent(
    val albums: List<NdlbRecentAlbum>? = null,
    val tracks: List<NdlbRecentTrack>? = null,
)

/* ---------- bridge modules (GET /modules — module contract v1 §5) ---------- */

/**
 * One row of `GET <bridge>/modules` → `modules.<id>` (contract §5). Clients MUST ignore unknown
 * keys, which Gson does by default; every field is optional for the same reason.
 */
data class NdlbModule(
    val configured: Boolean? = null,
    val available: Boolean? = null,
    val contract: Int? = null,
    val prefix: String? = null,
    val capabilities: List<String>? = null,
    val last_probe_ms: Int? = null,
    val probe_age_s: Int? = null,
    /** Present only when the health probe failed: `timeout` | `refused` | `http_<status>`. */
    val detail: String? = null,
)

/** `GET <bridge>/modules` — the bridge's module map/envelope. A missing module id is normal (§5). */
data class NdlbModuleMap(
    val api_version: Int? = null,
    val modules: Map<String, NdlbModule>? = null,
)

/* ---------- gigs locations + weekly-show follow (gigs service / bridge) ---------- */

/** One saved search location of `GET /gigs/locations`. */
data class NdlbGigLocation(
    val id: Int? = null,
    val label: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

/** `GET /gigs/locations` — the service's home plus the saved search locations. */
data class NdlbGigsLocations(
    val home: NdlbGigsHome? = null,
    val locations: List<NdlbGigLocation>? = null,
)

/** `POST /gigs/locations` → the added row plus the refreshed list. */
data class NdlbGigsLocationAdd(
    val added: NdlbGigLocation? = null,
    val error: String? = null,
    val locations: List<NdlbGigLocation>? = null,
)

/** One city-centre row of `GET /gigs/cities` (the "add a location" picker). */
data class NdlbGigCity(
    val name: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class NdlbGigsCities(
    val cities: List<NdlbGigCity>? = null,
)

/** One followed weekly show of `POST /follow` → shows[]. */
data class NdlbFollowShow(
    val key: String? = null,
    val label: String? = null,
    val query: String? = null,
)

/** `POST /follow` → ok / error and the whole followed list. */
data class NdlbFollowResult(
    val ok: Boolean? = null,
    val error: String? = null,
    val shows: List<NdlbFollowShow>? = null,
)

/* ---------- `GET /chart-catalog` (the Top Lists picker's table, read by NdlbCharts) ---------- */

/** One chart of `charts[]`: a real `/charts?genre=<key>` lane with the bridge's own wording. */
data class NdlbChartRef(
    val key: String? = null,
    val label: String? = null,
    /** `chart` | `beatport` | `beatport-releases` | `hardstyle-com` | `traxsource` | `playlist` | `kworb`. */
    val kind: String? = null,
)

/** One item of a picker group (`groups[].items[]`) — the chip's key and its label. */
data class NdlbChartGroupItem(
    val key: String? = null,
    val label: String? = null,
)

/** One picker group of `groups[]` (the `tracking` group's `__movers__` item is not a chart lane). */
data class NdlbChartGroup(
    val key: String? = null,
    val label: String? = null,
    val items: List<NdlbChartGroupItem>? = null,
)

/**
 * `GET /chart-catalog` — every chart the bridge serves, plus the bridge's own grouping of them.
 * `tag_lanes` / `tag_aliases` are also in the answer and are the genre-dive lane's; this client
 * has no genre dive, so Gson simply ignores them. Every field is nullable-with-default: a shape
 * where `groups` or `charts` is absent parses to null instead of failing (Gson injects null into
 * a non-null Kotlin property).
 */
data class NdlbChartCatalog(
    val charts: List<NdlbChartRef>? = null,
    val default: String? = null,
    val groups: List<NdlbChartGroup>? = null,
)
