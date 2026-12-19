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
)

/** `GET /top-songs?mbid=&name=&limit=` — Deezer top tracks. */
data class NdlbTopSongs(
    val songs: List<NdlbTopSong>? = null,
    val count: Int? = null,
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
)

data class NdlbChart(
    val genre: String? = null,
    val label: String? = null,
    val source: String? = null,
    val items: List<NdlbChartItem>? = null,
)

/** `GET /remixes?title=&artist=` — remix variants of one track (Deezer). */
data class NdlbRemixItem(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Int? = null,
    val owned: Boolean? = null,
)

data class NdlbRemixes(
    val title: String? = null,
    val artist: String? = null,
    val items: List<NdlbRemixItem>? = null,
    val count: Int? = null,
)

/** `GET /mixes?q=` — full-length sets from the host mixlane (yt-dlp search). */
data class NdlbMixItem(
    val title: String? = null,
    val id: String? = null,
    val url: String? = null,
    val durationSec: Int? = null,
    val channel: String? = null,
    val thumbnail: String? = null,
    val views: Long? = null,
)

data class NdlbMixes(
    val query: String? = null,
    val items: List<NdlbMixItem>? = null,
)

/** `GET /release-group?mbid=` — album detail + tracklist (the 6.5 album page). */
data class NdlbRGTrack(
    val position: String? = null,
    val title: String? = null,
    val lengthMs: Int? = null,
    val owned: Boolean? = null,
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
