# tempus-ndlb

Fork of [eddyizm/tempus](https://github.com/eddyizm/tempus) (Android Subsonic/OpenSubsonic player)
with the ndlb tabs added on top of the bridge: Discover, Top Lists, DJ Sets, Gigs & Festivals.

- Upstream base: `v4.34.0`
- Branch: `ndlb` — 51 files changed, +11,236/−165 against the tag; `ndlb-tempus.patch` is
  `git diff v4.34.0..HEAD` (about 11,900 lines over 51 file headers; the patch file itself and
  `docs/screenshots/` excluded)
- Licence: GPL-3.0 (upstream's licence, kept)

## What this fork adds

A Discover tab host at the top level with four tabs:

| tab | what it does |
|---|---|
| **Discover** | a **"More like <artist>" rail** built from the artist that is playing, similar artists and albums, top songs, artist catalogue, missing albums, album detail, artist image, request album / discography / artist |
| **Top Lists** | monthly charts (in-library vs not owned) |
| **DJ Sets** | DJ-set search and fetch for artists you own, with in-library detection |
| **Gigs & Festivals** | gigs and festivals from the optional `gigs` service |

Plus: a remix dialog on a track, a "request a song" (fetch) flow in the Downloads tab, and the
single-track lane hooked to the bridge's `POST /track`.

Row actions are glyphs, not words: a small grey download icon for a fetch, the round golden play
button once a track is in the library, and a grey play/pause glyph for the 30-second preview.
Every row that shows the golden play also carries the app's **3-dot track menu** (the same one the
player opens), with the fork's Remixes / DJ sets / Gigs rows on top. A fetch that is in flight
shows the lane's own status word ("Queued…", "Fetching…") on every screen, not just on the row
that started it. Downloads' "Latest tracks" lists the actual tracks the bridge reports as newly
added.

The Discover landing and the artist page **paint from memory**: their payloads are kept in a
short-lived in-memory cache and a background warm-up refreshes them five seconds after the playing
track settles (a fast track change cancels it), so opening the tab or the playing artist's page
takes no read at all.

The new code is the package `com.eddyizm.tempus.ndlb` (twenty files, about 9,180 lines):
`NdlbDiscoverFragment.java`, `NdlbSection.java`, `NdlbDownloads.java`, `NdlbPlay.java`,
`NdlbRemixDialog.java`, `NdlbActions.java`, `NdlbPreviewer.java`, `NdlbFetches.java`,
`NdlbNowPlaying.java`, `NdlbPrefetch.java`, `NdlbLandingCache.java`, `NdlbArtistCache.java`,
`NdlbDeepLink.java`, `NdlbImages.java`, `NdlbApi.kt`, `NdlbModels.kt`, `NdlbSettings.kt`,
`NdlbText.kt`, `NdlbSettingsActivity.kt`, `NdlbSettingsFragment.kt`.
Small upstream edits wire the fragment, the layout sector, the strings, the settings entry, the
track menu and the settings activity. Five unit test files (49 tests) sit under
`app/src/test/java/com/eddyizm/tempus/ndlb/`.

## Screenshots

<p align="center">
  <img src="docs/screenshots/discover.png" width="22%" />
  <img src="docs/screenshots/toplists.png" width="22%" />
  <img src="docs/screenshots/djsets.png" width="22%" />
  <img src="docs/screenshots/gigs.png" width="22%" />
</p>
<p align="center">
  <img src="docs/screenshots/artist-discography.png" width="22%" />
  <img src="docs/screenshots/artist-albums.png" width="22%" />
  <img src="docs/screenshots/remixes.png" width="22%" />
  <img src="docs/screenshots/player.png" width="22%" />
</p>

## It needs the bridge

Same bridge as the desktop client (the `ndlb` repo: https://github.com/ppuksi/ndlb).
Start the bridge first (its README has the install: clone, fill in `.env`, `docker compose up
-d --build`), then set the bridge URL and token below. Field-level contract:
[`docs/DISCOVER-CONTRACT.md`](https://github.com/ppuksi/ndlb/blob/main/docs/DISCOVER-CONTRACT.md) in the bridge repo.

## Configuration

In the app: **Settings -> Music requests & Discover** — one row that opens the fork's own settings
page:

| key | what |
|---|---|
| `ndlb_base_url` | the bridge base URL, e.g. `http://your-bridge:8687` |
| `ndlb_token` | the `BRIDGE_TOKEN` value, sent as `X-NDLB-Token` |
| `ndlb_gigs_url` | the optional gigs service base URL (empty = the Gigs tab hides) |
| `ndlb_gigs_locations` | the location the Gigs rail and the Gigs tab filter on (blank = the service's home) |
| `ndlb_mix_source` | default DJ-set search source (YouTube / Mixcloud / … / Mixed bag) |
| `ndlb_mix_persource` | rows per engine for the mixed bag (0 = bridge default) |
| `ndlb_shows_follow` | the weekly-shows follow list |
| `ndlb_clear_fetched` | drops the local "already fetched" markers (the library keeps the tracks) |

The same page has a **Test connection** row (`GET /status` on the bridge), an **About** row that
names the running fork build, and a line showing which mixed-bag engines are ticked on the DJ
Sets page.

Without `ndlb_base_url` the Discover tabs hide themselves and the app behaves like upstream
Tempus.

## Build

Toolchain: JDK 21, Android SDK with `platforms;android-37.0` and build-tools 36.1.0, the Gradle
wrapper (9.8.0) fetches itself. Upstream flavors apply unchanged.

```bash
./gradlew assembleTempusDebug          # flavor names come from upstream's app/build.gradle
./gradlew :app:testTempusDebugUnitTest --tests "com.eddyizm.tempus.ndlb.*"   # 49 unit tests
```

Installable builds are attached to the Releases of this repo (debug-signed, like upstream's
prerelease builds).

## Versioning and changelog

- `versionName` is the upstream base plus the fork suffix: **`4.34.0-ndlb.70`** = upstream v4.34.0,
  fork build 70. `versionCode` stays upstream's, so a fork build installs over the same upstream
  build and back.
- Every public cut is a tag/release `ndlb.N` (e.g. `ndlb.70`) carrying its APK; the release notes
  name the APK, its sha256 and the test count.
- **`FORK-CHANGELOG.md`** lists what each fork build changed. Upstream's `CHANGELOG.md` is
  untouched and still describes upstream's own releases.
- The whole source delta against the pinned upstream tag is `ndlb-tempus.patch`; `FORK-NOTES.md`
  names the exact commit range and the rebase recipe.

## Reporting

Issues and patches for the ndlb layer go here; player bugs that this diff does not touch belong
upstream. `FORK-NOTES.md` has the diff map and the rebase recipe.
