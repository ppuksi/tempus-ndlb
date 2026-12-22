package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaMetadata;

import com.eddyizm.tempus.util.Constants;

/**
 * What is playing right now, as far as the fork needs it: the artist's Navidrome id and name.
 *
 * The Discover landing's "More like …" rail is built against the artist that is playing (owner,
 * 2026-12-22: "it fetches against current artist that is playing … should sit on top on the
 * discover landing page"), and the bridge's `/similar-songs?artist=<nd artist id>` wants that
 * Navidrome id. The player's MediaMetadata extras already carry it (`artistId`, `artist`), so both
 * player fragments hand it here on every metadata change, and the last one is kept in prefs: on a
 * cold start (nothing has played yet this process) the rail still has a seed instead of vanishing.
 */
public final class NdlbNowPlaying {
    private static final String PREFS = "ndlb_seed";
    private static final String KEY_ID = "artist_id";
    private static final String KEY_NAME = "artist_name";
    private static final String KEY_TITLE = "track_title";

    private static volatile String artistId = "";
    private static volatile String artistName = "";
    private static volatile String trackTitle = "";

    private NdlbNowPlaying() {
    }

    /** Called from the player on every metadata change (music only; radio/podcasts are skipped). */
    public static void observe(@Nullable Context ctx, @Nullable MediaMetadata md) {
        if (md == null || ctx == null) return;
        if (md.extras != null) {
            String type = md.extras.getString("type");
            if (type != null && !Constants.MEDIA_TYPE_MUSIC.equals(type)) return;
            String id = md.extras.getString("artistId");
            String name = md.extras.getString("artist");
            if (TextUtils.isEmpty(name) && md.artist != null) name = String.valueOf(md.artist);
            String title = md.extras.getString("title");
            if (TextUtils.isEmpty(title) && md.title != null) title = String.valueOf(md.title);
            if (TextUtils.isEmpty(id)) return;
            final String tr = title == null ? "" : title;
            boolean unchanged = id.equals(artistId) && artistName.equals(name == null ? "" : name)
                    && tr.equals(trackTitle);
            artistId = id;
            artistName = name == null ? "" : name;
            trackTitle = tr;
            if (!unchanged) {
                try {
                    SharedPreferences p = ctx.getApplicationContext()
                            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                    p.edit().putString(KEY_ID, artistId).putString(KEY_NAME, artistName)
                            .putString(KEY_TITLE, trackTitle).apply();
                } catch (Exception ignored) {
                    // a failed prefs write must never break playback
                }
            }
            // Every music metadata change (an artist's next track too) re-arms the +5 s warm-up:
            // the landing's payloads, the similar rail for this artist, the remixes of this track.
            NdlbPrefetch.onTrack(ctx, artistId, artistName, title == null ? "" : title);
        }
    }

    /** The seed artist id: what is playing, else the last one that played. "" when never. */
    public static String artistId(@Nullable Context ctx) {
        if (!TextUtils.isEmpty(artistId)) return artistId;
        if (ctx == null) return "";
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ID, "");
    }

    public static String artistName(@Nullable Context ctx) {
        if (!TextUtils.isEmpty(artistName)) return artistName;
        if (ctx == null) return "";
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_NAME, "");
    }

    /** The title of the track that is playing (or the last one): the +1 s warm needs it too. */
    public static String trackTitle(@Nullable Context ctx) {
        if (!TextUtils.isEmpty(trackTitle)) return trackTitle;
        if (ctx == null) return "";
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_TITLE, "");
    }
}
