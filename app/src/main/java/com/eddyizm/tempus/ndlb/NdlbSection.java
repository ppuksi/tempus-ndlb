package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.media3.common.util.UnstableApi;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.R;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.subsonic.base.ApiResponse;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.SearchResult3;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.ui.activity.base.BaseActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import retrofit2.Response;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "Missing albums" section of the artist page (the ndlb fork's only UI on a page that
 * otherwise belongs to upstream Tempus).
 *
 * Behaviour, per docs/DECISIONS.md:
 *  - ADR-7: additive and silent. If the bridge is unconfigured, unreachable, slow or returns
 *    nothing, the sector stays GONE and the page looks exactly like upstream Tempus. No dialog,
 *    no spinner that outlives the page.
 *  - ADR-10: `held[]` is ignored in v1. Only `missing[]` is drawn.
 *  - Row states: requestable (button), requested (badge, no button), not requestable (disabled,
 *    no button), plus the `hint` line for an artist Lidarr has not imported.
 *  - After a successful request the list is re-fetched with `?refresh=1` so the badge comes from
 *    the bridge's own state, not from an optimistic local flag (ADR-6).
 */
public final class NdlbSection {
    private static final String TAG = "NdlbSection";
    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;
    /** A small pool: one hung bridge call (callTimeout is 200 s) must not freeze the whole page. */
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Bumped by every render; an extras reply for an older render must not append again. */
    private volatile int pageGen;

    private void onPage(final int gen, final Runnable r) {
        MAIN.post(() -> {
            if (destroyed || gen != pageGen) return;
            r.run();
        });
    }
    /** One artist's last answer, in memory only; the bridge is the state of record. */
    private static final Map<String, CacheEntry> CACHE = new ConcurrentHashMap<>();

    private final Context context;
    private final Context appContext;
    private final String artistId;
    private final View sector;
    private final LinearLayout rowsLayout;
    private final TextView hintView;
    private final TextView grabAllView;
    /** Set from the fragment's onDestroyView: a reply that arrives after it is dropped. */
    private volatile boolean destroyed;
    /** Discover extras (top songs / discover albums) are fetched once per section. */
    private boolean extrasStarted;
    /** Artist name from the last /missing envelope (POST /track needs artist + title). */
    private String artistName;
    /** Last /missing answer + whether albums were requested, so a retry can re-run loadExtras. */
    private NdlbMissing lastData;
    private boolean lastIncludeAlbums;
    private static final int POLL_MAX = 120;   // 120 x 2.5 s = 5 min: one Fetch took 90 s on the emulator, a slower Soulseek search outlasts 100 s

    private static final class CacheEntry {
        final long at;
        final NdlbMissing data;

        CacheEntry(long at, NdlbMissing data) {
            this.at = at;
            this.data = data;
        }
    }

    private NdlbSection(Context context, String artistId, View sector, LinearLayout rowsLayout,
                        TextView hintView, TextView grabAllView) {
        this.context = context;
        this.appContext = context.getApplicationContext();
        this.artistId = artistId;
        this.sector = sector;
        this.rowsLayout = rowsLayout;
        this.hintView = hintView;
        this.grabAllView = grabAllView;
    }

    /** Call from the fragment's onDestroyView: late replies are dropped instead of touching views. */
    public void detach() {
        destroyed = true;
        pageGen++;
        NdlbApi.cancelPageReads();
    }

    /**
     * Returns null when the page should carry no section at all: no sector in the layout, no
     * artist id, or the bridge has no base URL configured.
     */
    @Nullable
    public static NdlbSection attach(@NonNull View root, @Nullable String artistId) {
        View sector = root.findViewById(R.id.ndlb_sector);
        if (sector == null || TextUtils.isEmpty(artistId)) return null;
        Context ctx = root.getContext();
        if (!NdlbSettings.INSTANCE.isConfigured(ctx)) return null;
        LinearLayout rows = root.findViewById(R.id.ndlb_rows_layout);
        TextView hint = root.findViewById(R.id.ndlb_hint_text_view);
        TextView grabAll = root.findViewById(R.id.ndlb_grab_all_text_view);
        NdlbSection section = new NdlbSection(ctx, artistId, sector, rows, hint, grabAll);
        section.load(false);
        return section;
    }

    private void load(final boolean refresh) {
        if (!refresh) {
            CacheEntry entry = CACHE.get(artistId);
            if (entry != null && System.currentTimeMillis() - entry.at < CACHE_TTL_MS) {
                render(entry.data);
                return;
            }
        }
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbMissing> outcome = NdlbApi.INSTANCE.missing(context, artistId, refresh);
            onPage(gen, () -> {
                if (outcome instanceof NdlbOutcome.Ok) {
                    NdlbMissing data = ((NdlbOutcome.Ok<NdlbMissing>) outcome).getValue();
                    if (data != null) CACHE.put(artistId, new CacheEntry(System.currentTimeMillis(), data));
                    render(data);
                } else {
                    render(null);   // silent: the page stays upstream's page
                }
            });
        });
    }

    private void render(@Nullable NdlbMissing data) {
        if (destroyed) return;
        // every render is a new page generation: an extras reply started by the previous render
        // must not append to this one (double Top songs after two quick Requests)
        pageGen++;
        // and reads that were for the previous render are aborted, not left to time out
        NdlbApi.cancelPageReads();
        if (data != null && data.getArtist() != null) artistName = data.getArtist();
        if (data == null) {
            sector.setVisibility(View.GONE);
            return;
        }
        List<NdlbAlbum> rows = data.getRows();
        String hint = data.getHint();
        boolean hide = rows.isEmpty() && TextUtils.isEmpty(hint);
        sector.setVisibility(hide ? View.GONE : View.VISIBLE);
        if (hide) {
            // A monitored artist with no gaps still gets Top songs (cassandra MINOR, 2026-12-19).
            loadExtras(data, false);
            return;
        }

        rowsLayout.removeAllViews();
        // The rows layout holds the Discover extras (Top songs, Discover albums) too, so a
        // re-render after a Request (`load(true)`) wipes them: the extrasStarted guard has to be
        // reset here or the refresh keeps the Missing albums list and silently loses the rest.
        extrasStarted = false;
        if (rows.isEmpty()) {
            hintView.setText(hint);
            hintView.setVisibility(View.VISIBLE);
            grabAllView.setVisibility(View.GONE);
            // Not monitored yet: the bridge cannot diff a discography for an artist Lidarr has never
            // heard of, so fall back to Discover (resolve mbid -> /artist discography + /top-songs).
            loadExtras(data, true);
            return;
        }
        hintView.setVisibility(View.GONE);

        boolean canPost = NdlbSettings.INSTANCE.canPost(context);
        int requestable = 0;
        for (NdlbAlbum album : rows) {
            if (album.isRequestable()) requestable++;
            rowsLayout.addView(buildRow(album, canPost));
        }
        final int count = requestable;
        grabAllView.setVisibility(canPost && count > 1 ? View.VISIBLE : View.GONE);
        grabAllView.setOnClickListener(v -> requestAll(count));
        loadExtras(data, false);
    }

    private View buildRow(NdlbAlbum album, boolean canPost) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(8);
        row.setPadding(0, pad, 0, pad);

        LinearLayout text = new LinearLayout(context);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(context);
        title.setText(album.getTitle() == null ? "" : album.getTitle());
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(15f);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        text.addView(title);

        String sub = subtitle(album);
        if (!sub.isEmpty()) {
            TextView subView = new TextView(context);
            subView.setText(sub);
            subView.setTextSize(12f);
            subView.setAlpha(0.7f);
            text.addView(subView);
        }
        row.addView(text);

        TextView action = new TextView(context);
        action.setPadding(dp(12), dp(6), dp(4), dp(6));
        action.setTextSize(14f);
        boolean requestable = album.isRequestable();
        if (requestable && canPost) {
            action.setText(context.getString(R.string.ndlb_request));
            action.setTextColor(accentColor());
            action.setTypeface(action.getTypeface(), Typeface.BOLD);
            action.setOnClickListener(v -> requestOne(album, action));
        } else if (Boolean.TRUE.equals(album.getRequested())) {
            action.setText(context.getString(R.string.ndlb_requested));
            action.setTextColor(ContextCompat.getColor(context, android.R.color.darker_gray));
            action.setEnabled(false);
        } else if (requestable) {
            // Requestable, but the token is not set: say so instead of hiding the row.
            action.setText(context.getString(R.string.ndlb_request));
            action.setAlpha(0.4f);
            action.setEnabled(false);
        } else {
            action.setVisibility(View.GONE);
        }
        row.addView(action);
        return row;
    }

    private String subtitle(NdlbAlbum album) {
        String year = album.getYear() == null ? "" : album.getYear().trim();
        String type = album.getType() == null ? "" : album.getType().trim();
        if (TextUtils.isEmpty(year)) return type;
        if (TextUtils.isEmpty(type)) return year;
        return year + " · " + type;
    }

    private void requestOne(NdlbAlbum album, TextView action) {
        final String mbid = album.getMbid();
        if (TextUtils.isEmpty(mbid)) return;
        action.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRequestResult> outcome = NdlbApi.INSTANCE.requestAlbum(context, mbid);
            final boolean sent = outcome instanceof NdlbOutcome.Ok;
            // The bridge DID record the request: drop the cache entry and refresh the list even if
            // a second Request already re-rendered the page (gen changed), or the row would keep
            // offering Request for up to five minutes (cassandra D2).
            if (sent) CACHE.remove(artistId);
            onPage(gen, () -> {
                if (destroyed) return;
                if (outcome instanceof NdlbOutcome.Ok) {
                    NdlbRequestResult r = ((NdlbOutcome.Ok<NdlbRequestResult>) outcome).getValue();
                    String title = r != null && r.getRequested() != null ? r.getRequested() : album.getTitle();
                    toast(context.getString(R.string.ndlb_request_sent, title == null ? "" : title));
                    load(true);
                } else {
                    action.setEnabled(true);
                    toast(context.getString(R.string.ndlb_request_failed, NdlbUi.describe(outcome)));
                }
            });
            if (sent) MAIN.post(() -> {
                if (!destroyed && gen != pageGen) load(true);
            });
        });
    }

    private void requestAll(int expected) {
        grabAllView.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbDiscographyResult> outcome = NdlbApi.INSTANCE.requestDiscography(context, artistId);
            final boolean sent = outcome instanceof NdlbOutcome.Ok;
            if (sent) CACHE.remove(artistId);   // see requestOne: converge even across a newer render
            onPage(gen, () -> {
                if (destroyed) return;
                grabAllView.setEnabled(true);
                if (outcome instanceof NdlbOutcome.Ok) {
                    NdlbDiscographyResult r = ((NdlbOutcome.Ok<NdlbDiscographyResult>) outcome).getValue();
                    int n = r != null && r.getCount() != null ? r.getCount() : expected;
                    // `failed[]` is not decoration: a bulk grab that half-failed must say so.
                    int failed = r != null && r.getFailed() != null ? r.getFailed().size() : 0;
                    toast(failed > 0
                            ? context.getString(R.string.ndlb_grab_all_partial, n, failed)
                            : context.getString(R.string.ndlb_grab_all_done, n));
                    load(true);
                } else {
                    toast(context.getString(R.string.ndlb_request_failed, NdlbUi.describe(outcome)));
                }
            });
            if (sent) MAIN.post(() -> {
                if (!destroyed && gen != pageGen) load(true);
            });
        });
    }

    private void toast(String text) {
        if (destroyed) return;
        Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show();
    }

    /** The theme's colorPrimary (the app re-themes at runtime), with a plain gray fallback. */
    private int accentColor() {
        android.util.TypedValue tv = new android.util.TypedValue();
        if (context.getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true)) {
            if (tv.resourceId != 0) return ContextCompat.getColor(context, tv.resourceId);
            return tv.data;
        }
        return ContextCompat.getColor(context, android.R.color.darker_gray);
    }

    /* ---------- Discover extras: top songs (Fetch) and, for an unmonitored artist, the albums --- */

    @SuppressWarnings("unchecked")
    @Nullable
    private static <T> T okValue(@Nullable NdlbOutcome<T> outcome) {
        if (outcome instanceof NdlbOutcome.Ok) return ((NdlbOutcome.Ok<T>) outcome).getValue();
        return null;
    }

    /**
     * Resolve the artist's MusicBrainz id (the /missing envelope carries it when the artist is
     * monitored; otherwise ask /discover) and then fetch the Discover extras.
     */
    private void loadExtras(NdlbMissing data, boolean includeAlbums) {
        if (extrasStarted) return;
        extrasStarted = true;
        lastData = data;
        lastIncludeAlbums = includeAlbums;
        final String name = data.getArtist() == null ? "" : data.getArtist();
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            // The Navidrome MBID cannot be trusted: Armin van Buuren's tag points at
            // 89ad4ac3-…, the Various-Artists entity, so /artist answered 300 compilation
            // release-groups ("16 Nederlandse toppers", 1971) instead of his own discography.
            // Resolve by NAME first (MusicBrainz artist search), fall back to the tag, then to
            // /discover.
            // One retry, because MusicBrainz 502s intermittently. If the NAME search still fails we
            // deliberately do NOT fall back to the Navidrome tag: Armin's tag is the Various-Artists
            // entity, and "300 compilation release-groups" is exactly what this fix removed
            // (cassandra, 2026-12-19). With no mbid the page shows top songs by name and a
            // tap-to-retry notice instead of a wrong discography.
            String resolved = resolveMbidByName(name);
            if (resolved == null || resolved.isEmpty()) {
                resolved = resolveMbidByName(name);
            }
            final String mbid = resolved == null ? "" : resolved;
            onPage(gen, () -> {
                if (destroyed) return;
                boolean haveMbid = !mbid.isEmpty();
                // includeAlbums stays true even without an mbid: fetchExtras needs wantAlbums to
                // be true to reach the "no mbid" notice. Gating it on haveMbid made that notice
                // dead code and left a failed MusicBrainz lookup rendering top songs silently
                // (cassandra, audit of ndlb.21).
                fetchExtras(haveMbid ? mbid : "", name, includeAlbums);
            });
        });
    }

    /**
     * MusicBrainz artist search: only an EXACT name hit resolves (accent/case folded), never the
     * top hit — a near-hit is a different artist and would pull its whole discography in
     * (same rule as the Discover tab, NdlbText.exactArtist).
     */
    @Nullable
    private String resolveMbidByName(String name) {
        if (TextUtils.isEmpty(name)) return null;
        try {
            NdlbSearchResult r = okValue(NdlbApi.INSTANCE.searchArtists(context, name, 5));
            if (r == null) return null;
            NdlbArtistHit hit = NdlbText.exactArtist(r.getArtists(), name);
            return hit == null ? null : hit.getMbid();
        } catch (Exception e) {
            Log.w(TAG, "resolveMbidByName failed: " + e.getClass().getSimpleName());
            return null;
        }
    }

    private void fetchExtras(final String mbid, final String name, final boolean includeAlbums) {
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbTopSongs top = okValue(NdlbApi.INSTANCE.topSongs(context, mbid, name, 10));
            if (gen != pageGen) return;   // cancelled by a re-render: do not fire the next read
            final boolean wantAlbums = includeAlbums;
            final boolean haveMbid = !mbid.isEmpty();
            NdlbOutcome<NdlbArtistInfo> infoOutcome =
                    (wantAlbums && haveMbid) ? NdlbApi.INSTANCE.artistInfo(context, mbid) : null;
            NdlbArtistInfo info = okValue(infoOutcome);
            // MusicBrainz answers 200 with discographyError=true and a partial (or empty) list when
            // it is struggling. That answer is CACHED by the bridge, so a plain retry re-reads the
            // same nothing: ask again with refresh=1 (owner, 2026-12-19: "not showing any missing
            // albums" — the page was rendering a cached 503 answer).
            if (wantAlbums && haveMbid && info == null) {
                infoOutcome = NdlbApi.INSTANCE.artistInfo(context, mbid, true);
                info = okValue(infoOutcome);
            } else if (wantAlbums && haveMbid && info != null
                    && Boolean.TRUE.equals(info.getDiscographyError())
                    && (info.getDiscography() == null || info.getDiscography().isEmpty())) {
                infoOutcome = NdlbApi.INSTANCE.artistInfo(context, mbid, true);
                NdlbArtistInfo again = okValue(infoOutcome);
                if (again != null) info = again;
            }
            final NdlbArtistInfo infoFinal = info;
            onPage(gen, () -> {
                if (destroyed) return;
                // The contract (DISCOVER-CONTRACT.md) says a 502 or a partial discography must read
                // as a retryable state, never as "no albums". Cassandra's MAJOR finding, 2026-12-19.
                if (wantAlbums) {
                    if (!haveMbid) {
                        renderExtrasNotice(context.getString(R.string.ndlb_discover_no_mbid), true);
                    } else if (infoFinal == null) {
                        renderExtrasNotice(context.getString(R.string.ndlb_discover_unavailable), true);
                    } else {
                        if (Boolean.TRUE.equals(infoFinal.getDiscographyError())) {
                            renderExtrasNotice(context.getString(R.string.ndlb_discover_partial), true);
                        }
                        if (infoFinal.getDiscography() != null) renderDiscoAlbums(infoFinal.getDiscography(), mbid);
                    }
                }
                if (top != null && top.getSongs() != null) renderTopSongs(top.getSongs());
            });
        });
    }

    /** One quiet line under the header; clickable = tap to retry the Discover fetch. */
    private void renderExtrasNotice(String text, boolean retryable) {
        sector.setVisibility(View.VISIBLE);
        TextView note = new TextView(context);
        note.setText(text);
        note.setTextSize(13f);
        note.setAlpha(retryable ? 0.9f : 0.65f);
        note.setPadding(0, dp(8), 0, dp(2));
        if (retryable) {
            note.setTextColor(accentColor());
            note.setOnClickListener(v -> {
                if (destroyed) return;
                // A full render, not just loadExtras: fetchExtras appends rows and has no
                // "drop what is already here" step, so a retry that only removed the notice left
                // Top songs (and Discover albums) duplicated under the old ones on every tap
                // (cassandra D1).
                if (lastData != null) render(lastData);
            });
        }
        rowsLayout.addView(note);
    }

    private boolean canRequest() {
        return NdlbSettings.INSTANCE.canPost(context);
    }

    private TextView addHeader(String text) {
        sector.setVisibility(View.VISIBLE);
        TextView h = new TextView(context);
        h.setText(text);
        h.setTextSize(16f);
        h.setTypeface(h.getTypeface(), Typeface.BOLD);
        h.setPadding(0, dp(14), 0, dp(4));
        rowsLayout.addView(h);
        return h;
    }


    private static final String PREF_FETCHED = "ndlb_fetched";

    private static String fetchKey(String artist, String title) {
        return NdlbText.fetchKey(artist, title);
    }

    /** Artist name, or the artist id when the /missing envelope had no name (no key collisions). */
    private String ownerKey() {
        return TextUtils.isEmpty(artistName) ? "id:" + artistId : artistName;
    }

    private boolean isFetchedLocally(String artist, String title) {
        if (TextUtils.isEmpty(title)) return false;
        SharedPreferences prefs = appContext.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE);
        Set<String> set = prefs.getStringSet("keys", null);
        return set != null && set.contains(fetchKey(artist, title));
    }

    private void markFetchedLocally(String artist, String title) {
        if (TextUtils.isEmpty(title)) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREF_FETCHED, Context.MODE_PRIVATE);
        Set<String> set = new HashSet<>(prefs.getStringSet("keys", new HashSet<>()));
        set.add(fetchKey(artist, title));
        // copy: SharedPreferences must never be handed a mutated set instance
        prefs.edit().putStringSet("keys", new HashSet<>(set)).apply();
    }

    /** After a Fetch lands: flip the row to Play and remember it (revisit/restart safe). */
    private void markRowPlayable(final NdlbTopSong song, final TextView action,
                                 @Nullable final TextView titleView) {
        markFetchedLocally(ownerKey(), song.getTitle());
        action.setEnabled(true);
        action.setText(context.getString(R.string.ndlb_play));
        action.setTextColor(accentColor());
        action.setTypeface(action.getTypeface(), Typeface.BOLD);
        action.setOnClickListener(v -> playSong(song));
        // the title is a tap target as soon as the row is playable, not only when /top-songs
        // already flagged it owned (a fresh fetch left the title dead until the page was reopened)
        if (titleView != null) titleView.setOnClickListener(v -> playSong(song));
    }

    /**
     * Play a row that is in the library: search Navidrome for the pair, take the best title match,
     * and hand it to the app's own player (MediaManager.startQueue, same path the album sheet uses).
     */
    @UnstableApi
    private void playSong(final NdlbTopSong song) {
        final String title = song.getTitle();
        if (TextUtils.isEmpty(title)) return;
        final String artist = artistNameOf();
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            Child found = null;
            // Navidrome can take a moment to index a freshly fetched file: retry ~1.6 s before
            // telling the user it is not there (owner hit a Play that "did nothing", 2026-12-19).
            for (int attempt = 0; attempt < 3 && found == null; attempt++) {
                if (attempt > 0) {
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                found = ownSong(artist, NdlbText.baseTitle(title), title);
            }
            final Child song2 = found;
            onPage(gen, () -> {
                if (destroyed) return;
                if (song2 == null) {
                    toast(context.getString(R.string.ndlb_play_not_found, title));
                    return;
                }
                if (context instanceof BaseActivity) {
                    MediaManager.startQueue(((BaseActivity) context).getMediaBrowserListenableFuture(), song2);
                }
            });
        });
    }

    /** One Navidrome search for the library copy of (artist, title). */
    private static Child ownSong(String artist, String baseTitle, String fullTitle) {
        try {
            Child found = null;
            Response<ApiResponse> r = App.getSubsonicClientInstance(false).getSearchingClient()
                    .search3((artist + " " + baseTitle).trim(), 10, 0, 0, 0, 0, 0).execute();
            if (r.isSuccessful() && r.body() != null
                    && r.body().getSubsonicResponse() != null
                    && r.body().getSubsonicResponse().getSearchResult3() != null) {
                SearchResult3 res = r.body().getSubsonicResponse().getSearchResult3();
                List<Child> songs = res.getSongs();
                if (songs != null) {
                        // Exact title, else the same base title with the parenthetical dropped
                        // ("Exploration Of Space (Mixed)" vs "... (Original Mix)"). NO "first
                        // result" fallback: playing the wrong recording silently is worse than
                        // saying "not in Navidrome yet" (cassandra, 2026-12-19).
                    String wanted = fullTitle.trim().toLowerCase();
                    String wantedBase = baseTitle;
                    Child partial = null;
                    for (Child c : songs) {
                        if (c.getTitle() == null) continue;
                        String t = c.getTitle().trim().toLowerCase();
                        if (t.equals(wanted)) {
                            found = c;
                            break;
                        }
                        if (partial == null && NdlbText.baseTitle(c.getTitle()).equals(wantedBase)) partial = c;
                    }
                    if (found == null) found = partial;
                }
            }
            return found;
        } catch (Exception e) {
            Log.w(TAG, "ownSong search failed: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /** Discography rows for an artist Lidarr does not hold yet: Request by release-group mbid. */
    private void renderDiscoAlbums(List<NdlbDiscoAlbum> albums, final String mbid) {
        List<NdlbDiscoAlbum> listed = new ArrayList<>();
        for (NdlbDiscoAlbum a : albums) {
            // keep rows without an mbid too: the Deezer fallback list has no release-group ids,
            // and an unrequestable row still tells the owner what exists
            listed.add(a);
        }
        if (listed.isEmpty()) return;
        // Header row: "Discover albums" + "Request all" (POST /request-artist -> the dead code
        // cassandra named, now wired; the desktop Discover's "Grab all").
        LinearLayout head = new LinearLayout(context);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, dp(14), 0, dp(4));
        TextView h = new TextView(context);
        h.setText(context.getString(R.string.ndlb_discover_albums));
        h.setTextSize(16f);
        h.setTypeface(h.getTypeface(), Typeface.BOLD);
        h.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(h);
        TextView all = new TextView(context);
        all.setText(context.getString(R.string.ndlb_request_all));
        all.setTextSize(14f);
        all.setPadding(dp(12), dp(4), dp(4), dp(4));
        if (canRequest() && !TextUtils.isEmpty(mbid)) {
            all.setTextColor(accentColor());
            all.setTypeface(all.getTypeface(), Typeface.BOLD);
            all.setOnClickListener(v -> requestWholeArtist(mbid, all));
        } else {
            all.setAlpha(0.4f);
            all.setEnabled(false);
        }
        head.addView(all);
        sector.setVisibility(View.VISIBLE);
        rowsLayout.addView(head);

        for (NdlbDiscoAlbum a : listed) rowsLayout.addView(buildDiscoRow(a));
    }

    /** POST /request-artist — imports the artist into Lidarr and queues its studio albums. */
    private void requestWholeArtist(final String mbid, final TextView action) {
        action.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbArtistRequestResult> outcome = NdlbApi.INSTANCE.requestArtist(context, mbid);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbArtistRequestResult r = okValue(outcome);
                if (r != null) {
                    int n = r.getCount() != null ? r.getCount()
                            : (r.getRequested() == null ? 0 : r.getRequested().size());
                    int failed = r.getFailed() == null ? 0 : r.getFailed().size();
                    toast(failed > 0 ? context.getString(R.string.ndlb_grab_all_partial, n, failed)
                                     : context.getString(R.string.ndlb_grab_all_done, n));
                    action.setText(failed > 0 ? context.getString(R.string.ndlb_grab_all_partial, n, failed)
                                              : context.getString(R.string.ndlb_requested));
                    action.setTextColor(ContextCompat.getColor(context, android.R.color.darker_gray));
                    // The artist is now in Lidarr: drop the cached /missing answer so the section
                    // re-renders as monitored instead of showing the "not monitored" hint for 5 min.
                    CACHE.remove(artistId);
                    load(true);
                } else {
                    action.setEnabled(true);
                    toast(context.getString(R.string.ndlb_request_failed, NdlbUi.describe(outcome)));
                }
            });
        });
    }

    private View buildDiscoRow(NdlbDiscoAlbum album) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout text = new LinearLayout(context);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(context);
        title.setText(album.getTitle() == null ? "" : album.getTitle());
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(15f);
        text.addView(title);
        if (album.getYear() != null && !album.getYear().isEmpty()) {
            TextView y = new TextView(context);
            y.setText(album.getYear());
            y.setTextSize(12f);
            y.setAlpha(0.7f);
            text.addView(y);
        }
        row.addView(text);

        TextView action = new TextView(context);
        action.setPadding(dp(12), dp(6), dp(4), dp(6));
        action.setTextSize(14f);
        if (Boolean.TRUE.equals(album.getOwned())) {
            // Owned albums stay in the list, greyed: the user asked for the full discography view
            // with "in library" rows rather than a filtered list.
            title.setAlpha(0.6f);
            action.setText(context.getString(R.string.ndlb_in_library));
            action.setTextColor(ContextCompat.getColor(context, android.R.color.darker_gray));
            action.setEnabled(false);
            row.addView(action);
            return row;
        }
        action.setText(context.getString(R.string.ndlb_request));
        if (canRequest()) {
            action.setTextColor(accentColor());
            action.setTypeface(action.getTypeface(), Typeface.BOLD);
            action.setOnClickListener(v -> requestDiscoAlbum(album, action));
        } else {
            action.setAlpha(0.4f);
            action.setEnabled(false);
        }
        row.addView(action);
        return row;
    }

    private void requestDiscoAlbum(final NdlbDiscoAlbum album, final TextView action) {
        final String mbid = album.getMbid();
        if (TextUtils.isEmpty(mbid)) return;
        action.setEnabled(false);
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbRequestResult> outcome = NdlbApi.INSTANCE.requestAlbum(context, mbid);
            onPage(gen, () -> {
                if (destroyed) return;
                if (outcome instanceof NdlbOutcome.Ok) {
                    CACHE.remove(artistId);
                    action.setText(context.getString(R.string.ndlb_requested));
                    action.setTextColor(ContextCompat.getColor(context, android.R.color.darker_gray));
                    NdlbRequestResult r = okValue(outcome);
                    String t = r != null && r.getRequested() != null ? r.getRequested() : album.getTitle();
                    toast(context.getString(R.string.ndlb_request_sent, t == null ? "" : t));
                } else {
                    action.setEnabled(true);
                    toast(context.getString(R.string.ndlb_request_failed, NdlbUi.describe(outcome)));
                }
            });
        });
    }

    /** Deezer top tracks: owned ones read "In library", the rest get one Fetch button each. */
    private void renderTopSongs(List<NdlbTopSong> songs) {
        if (songs.isEmpty()) return;
        addHeader(context.getString(R.string.ndlb_top_songs));
        for (NdlbTopSong song : songs) rowsLayout.addView(buildTopSongRow(song));
    }

    private View buildTopSongRow(NdlbTopSong song) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout text = new LinearLayout(context);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(context);
        title.setText(song.getTitle() == null ? "" : song.getTitle());
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(15f);
        text.addView(title);
        if (song.getAlbum() != null && !song.getAlbum().isEmpty()) {
            TextView alb = new TextView(context);
            alb.setText(song.getAlbum());
            alb.setTextSize(12f);
            alb.setAlpha(0.7f);
            text.addView(alb);
        }
        row.addView(text);

        TextView action = new TextView(context);
        action.setPadding(dp(12), dp(6), dp(4), dp(6));
        action.setTextSize(14f);
        boolean inLibrary = Boolean.TRUE.equals(song.getOwned())
                || isFetchedLocally(ownerKey(), song.getTitle());
        if (inLibrary) {
            // Playable, not dead: a row in the library is one tap from the player (the desktop
            // Discover plays owned rows; the phone had no way in).
            action.setText(context.getString(R.string.ndlb_play));
            action.setTextColor(accentColor());
            action.setTypeface(action.getTypeface(), Typeface.BOLD);
            action.setOnClickListener(v -> playSong(song));
            title.setOnClickListener(v -> playSong(song));
        } else if (canRequest()) {
            action.setText(context.getString(R.string.ndlb_fetch));
            action.setTextColor(accentColor());
            action.setTypeface(action.getTypeface(), Typeface.BOLD);
            action.setOnClickListener(v -> fetchSong(song, action, title));
        } else {
            action.setText(context.getString(R.string.ndlb_fetch));
            action.setAlpha(0.4f);
            action.setEnabled(false);
        }
        row.addView(action);
        return row;
    }

    /** POST /track -> (202 + job id) poll GET /track/<id> to a terminal state. */
    private void fetchSong(final NdlbTopSong song, final TextView action,
                           @Nullable final TextView titleView) {
        final String title = song.getTitle();
        if (TextUtils.isEmpty(title)) return;
        action.setEnabled(false);
        action.setText(context.getString(R.string.ndlb_fetching));
        final int gen = pageGen;
        EXECUTOR.execute(() -> {
            // the fourth Fetch site (cassandra, .22 audit): top songs on the artist page carry
            // durationMs too, and without it a variant request can land as the plain original
            final double wantSec = song.getDurationMs() == null || song.getDurationMs() <= 0
                    ? 0.0 : song.getDurationMs() / 1000.0;
            final NdlbOutcome<NdlbTrackJob> outcome =
                    NdlbApi.INSTANCE.track(context, artistNameOf(), title, wantSec);
            onPage(gen, () -> {
                if (destroyed) return;
                NdlbTrackJob job = okValue(outcome);
                if (job != null && (job.getAlready() != null && job.getAlready()
                        || "done".equals(job.getStatus()))) {
                    markRowPlayable(song, action, titleView);
                    return;
                }
                if (job != null && job.getId() != null && !job.isTerminal()) {
                    pollJob(job.getId(), song, action, titleView, 0);
                    return;
                }
                action.setEnabled(true);
                action.setText(context.getString(R.string.ndlb_fetch));
                toast(context.getString(R.string.ndlb_request_failed, NdlbUi.describe(outcome)));
            });
        });
    }

    private void pollJob(final String jobId, final NdlbTopSong song, final TextView action,
                         @Nullable final TextView titleView, final int attempt) {
        if (destroyed || attempt >= POLL_MAX) {
            if (!destroyed) {
                action.setEnabled(true);
                action.setText(context.getString(R.string.ndlb_fetch));
                // The POST succeeded: the job is still running server-side, so do not claim the
                // download failed just because the poll ran out.
                toast(context.getString(R.string.ndlb_fetch_slow));
            }
            return;
        }
        // A poll belongs to a job, not to a page generation: a render() while the Fetch runs
        // (a Request on another row) must not forget the job — it still lands and still marks
        // the prefs (cassandra D3).
        MAIN.postDelayed(() -> EXECUTOR.execute(() -> {
            final NdlbOutcome<NdlbTrackJob> jobOutcome = NdlbApi.INSTANCE.trackJob(context, jobId);
            final NdlbTrackJob job = okValue(jobOutcome);
            MAIN.post(() -> {
                if (destroyed) return;
                if (job == null) {
                    // A vanished job (404 "no such job", live-probed by cassandra) must not spin the
                    // button for two minutes: it is terminal, reset now.
                    if (NdlbOutcome.isNotFound(jobOutcome)) {
                        action.setEnabled(true);
                        action.setText(context.getString(R.string.ndlb_fetch));
                        toast(context.getString(R.string.ndlb_request_failed, "job gone"));
                        return;
                    }
                    pollJob(jobId, song, action, titleView, attempt + 1);
                    return;
                }
                String st = job.getStatus() == null ? "" : job.getStatus();
                if ("done".equals(st)) {
                    markRowPlayable(song, action, titleView);
                } else if (job.isTerminal()) {
                    action.setEnabled(true);
                    action.setText(context.getString(R.string.ndlb_fetch));
                    toast(context.getString(R.string.ndlb_request_failed,
                            job.getError() != null ? job.getError() : st));
                } else {
                    action.setText(st.isEmpty() ? context.getString(R.string.ndlb_fetching)
                            : (st.substring(0, 1).toUpperCase() + st.substring(1) + "…"));
                    pollJob(jobId, song, action, titleView, attempt + 1);
                }
            });
        }), 2500);
    }

    private String artistNameOf() {
        // The header/hint row's sibling text is not reliable; the artist name comes from the last
        // rendered /missing envelope, kept in artistName.
        return artistName == null ? "" : artistName;
    }

    private int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
