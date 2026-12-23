package com.eddyizm.tempus.provider;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.eddyizm.tempus.BuildConfig;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.repository.CoverArtCacheManager;
import com.eddyizm.tempus.subsonic.utils.CacheUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.util.RadioCoverArtDownloader;

import java.io.File;
import java.io.FileNotFoundException;

public class AlbumArtContentProvider extends ContentProvider {
    public static final String AUTHORITY = BuildConfig.APPLICATION_ID + ".albumart.provider";
    public static final String ALBUM_ART = "albumArt";

    private static final UriMatcher uriMatcher = new UriMatcher(UriMatcher.NO_MATCH);

    static {
        uriMatcher.addURI(AUTHORITY, "albumArt/*", 1);
    }

    public static Uri contentUri(String artworkId) {
        return new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(AUTHORITY)
                .appendPath(ALBUM_ART)
                .appendPath(artworkId)
                .build();
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Context is null");
        }
        String albumId = uri.getLastPathSegment();
        if (albumId == null) {
            throw new FileNotFoundException("No album ID in URI: " + uri);
        }

        File file = null;
        if (albumId.startsWith("rl_")) {
            File localFile = RadioCoverArtDownloader.getLocalCoverFile(albumId.substring("rl_".length()));
            if (localFile == null) {
                throw new FileNotFoundException("Bad cover id");
            }
            if (localFile.exists()) {
                file = localFile;
            }
        } else {
            if (!albumId.startsWith("ir_") && Preferences.isExperimentalCoverArtCacheEnabled()) {
                String serverId = Preferences.getServerId();
                if (serverId != null) {
                    file = CoverArtCacheManager.getInstance(context).resolveLocalFile(
                            serverId,
                            null,
                            null,
                            albumId,
                            Preferences.getImageSize(),
                            Preferences.isDataSavingMode() || !CacheUtil.isConnected());
                }
            }

            if (file == null) {
                String artworkUrl;
                if (albumId.startsWith("ir_")) {
                    String encodedUrl = albumId.substring("ir_".length());
                    String decodedUrl;
                    try {
                        decodedUrl = new String(Base64.decode(encodedUrl, Base64.URL_SAFE | Base64.NO_WRAP));
                    } catch (IllegalArgumentException e) {
                        throw new FileNotFoundException("Bad cover url");
                    }
                    Uri artworkUri = Uri.parse(decodedUrl);
                    String scheme = artworkUri.getScheme();
                    if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) {
                        throw new FileNotFoundException("Only web cover images allowed");
                    }
                    artworkUrl = decodedUrl;
                } else {
                    // ndlb: createUrl needs the app's Subsonic client, and it can be null for a
                    // moment mid-logout. Callers of openFile (Glide's LocalUriFetcher) expect a
                    // FileNotFoundException, not an NPE out of the provider.
                    try {
                        artworkUrl = CustomGlideRequest.createUrl(albumId, Preferences.getImageSize());
                    } catch (RuntimeException e) {
                        throw new FileNotFoundException("No server client for " + albumId + ": " + e.getMessage());
                    }
                }

                // Plain HTTP fetch into a disk cache, NOT a nested Glide request. openFile() is
                // reached FROM Glide's own source threads (LocalUriFetcher for the content:// URI),
                // so a synchronous Glide submit().get() here parked all four source threads for
                // good: a thread dump showed glide-source-thread-0..3 in RequestFutureTarget.get()
                // at this file and every provider-routed cover stayed blank (owner, 2026-12-21).
                try {
                    file = fetchToCache(context, artworkUrl);
                } catch (FileNotFoundException e) {
                    throw e;
                } catch (Exception e) {
                    throw new FileNotFoundException("Failed to load image for " + uri + ": " + e.getMessage());
                }
                if (file == null) {
                    throw new FileNotFoundException("Not cached (data saving mode): " + uri);
                }
            }
        }

        if (file == null || !file.exists()) {
            throw new FileNotFoundException("Artwork file not found for: " + uri);
        }

        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /**
     * GET a cover URL into {@code cacheDir/albumart/<sha1>} and return the file.
     *
     * Deliberately NOT Glide: this method runs inside the provider's openFile, which Glide itself
     * calls from its source threads, so a nested Glide request deadlocks the pool (see openFile).
     * Data saving mode serves only what is already cached (null when missing).
     */
    @Nullable
    private static File fetchToCache(Context context, String url) throws Exception {
        File dir = new File(context.getCacheDir(), "albumart");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("cannot create " + dir);
        }
        String key = sha1(url);
        File out = new File(dir, key);
        if (out.exists() && out.length() > 0) {
            return out;
        }
        if (Preferences.isDataSavingMode()) {
            return null;
        }
        java.net.HttpURLConnection conn =
                (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "Tempus/1.0");
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code);
            }
            File tmp = new File(dir, key + "." + System.nanoTime() + ".tmp");
            try (java.io.InputStream in = conn.getInputStream();
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            if (!tmp.renameTo(out)) {
                tmp.delete();
                throw new IllegalStateException("cache rename failed");
            }
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private static String sha1(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] strings, @Nullable String s, @Nullable String[] strings1, @Nullable String s1) {
        return null;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return "";
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues contentValues) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String s, @Nullable String[] strings) {
        return 0;
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues contentValues, @Nullable String s, @Nullable String[] strings) {
        return 0;
    }
}
