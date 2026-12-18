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
