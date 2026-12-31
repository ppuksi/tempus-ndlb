# tempus-ndlb

Fork of [eddyizm/tempus](https://github.com/eddyizm/tempus) (Android Subsonic/OpenSubsonic player)
with the ndlb tabs added on top of the bridge: Discover, Top Lists, DJ Sets, Gigs & Festivals.

- Upstream base: `v4.35.0`
- Branch: `ndlb` — 62 files changed, +13,856/−171 against the tag at build `ndlb.80`, counted
  with the fork's own `ndlb-tempus.patch` and `docs/screenshots/` excluded
  (`git diff --shortstat v4.35.0..c99667fc -- . ':!ndlb-tempus.patch' ':!docs/screenshots'`); the
  same range without those two exclusions reads 79 files / +28,525 because it counts the
  14.7k-line patch file and the 8 screenshots. `ndlb-tempus.patch` is that build's last code
  commit diffed —
  `git diff v4.35.0..<source commit>` (the docs commit that carries the patch comes after it and is
  not in it; 14,669 lines over 62 file headers)
- Licence: GPL-3.0 (upstream's licence, kept)

## What this fork adds

A Discover tab host at the top level with four tabs:

| tab | what it does |
|---|---|
| **Discover** | a **"More like <artist>" rail** built from the artist that is playing, similar artists and albums, top songs, artist catalogue, missing albums, album detail, artist image, request album / discography / artist |
| **Top Lists** | monthly charts (in-library vs not owned). The source groups and the chart chips inside them come from the bridge (`GET /chart-catalog`), so a chart the bridge adds shows up with no client release; the built-in table is only the fallback |
| **DJ Sets** | DJ-set search and fetch for artists you own, with in-library detection |
| **Gigs & Festivals** | gigs and festivals from the bridge's `gigs` module: list and calendar views, the ticket price at the row's right edge (green to red), an event page that also lists its `Other listings (N)` when several sources carry the same event, and the month, day, rows and scroll position survive opening an event and coming back. The tab exists only while `GET <bridge>/modules` says the module is configured and available |

Plus: a remix dialog on a track, a "request a song" (fetch) flow in the Downloads tab, and the
single-track lane hooked to the bridge's `POST /track`.

Row actions are glyphs, not words: a small grey download icon for a fetch, the round golden play
button once a track is in the library, and a grey play/pause glyph for the 30-second preview
(the preview request carries `Range: bytes=0-`, which is what the sources that serve a preview
only on a range request — hardstyle.com — need).
Every row that shows the golden play also carries the app's **3-dot track menu** (the same one the
player opens), with the fork's Remixes / DJ sets / Gigs rows on top. A fetch that is in flight
shows the lane's own status word ("Queued…", "Fetching…") on every screen, not just on the row
that started it. Downloads' "Latest tracks" lists the actual tracks the bridge reports as newly
added and plays the list as a queue (top row first, bottom last).

The Discover landing and the artist page **paint from memory**: their payloads are kept in a
short-lived in-memory cache and a background warm-up refreshes them five seconds after the playing
track settles (a fast track change cancels it), so opening the tab or the playing artist's page
takes no read at all.

The new code is the package `com.eddyizm.tempus.ndlb`: 23 files, about 10,800 lines, with eight
unit test files (61 tests) under `app/src/test/java/com/eddyizm/tempus/ndlb/`. Outside the package
the fork edits 10 upstream classes and 9 upstream resource files (plus `build.gradle` and the
manifest) and adds its own drawables and `res/xml/ndlb_preferences.xml`.

## Code layout: one table per concept, small seams into upstream

Everything the fork adds lives in the one `ndlb` package, and each concept has exactly one place
to change:

| you want to… | change |
|---|---|
| add a Discover tab | one row in `NdlbViews.ALL` + one `pageXxx()` hook on `NdlbDiscoverFragment` |
| add a bridge endpoint | `NdlbApi` (pure URL/body builders, unit-tested) + a model in `NdlbModels` |
| gate a screen on a bridge module | that view's `gate` lambda (`NdlbModules.ready(...)`) |
| add a row action glyph | `NdlbActions` (the only painter of golden play / download / preview) |
| start a track fetch | `NdlbFetches.attach(...)` (process-wide: one POST, one poll loop, one status word) |
| play a 30 s preview | `NdlbPreviewer` (one app-wide owner, gives the playback back) |
| cache or warm a payload | `NdlbLandingCache` / `NdlbArtistCache` + `NdlbPrefetch` |
| change what the Top Lists picker offers | the bridge's `CHART_GROUPS` / `CHART_GENRES` (`GET /chart-catalog`) — the app draws it through `NdlbCharts`; the built-in table there is only the fallback |
| store a setting | `NdlbSettings` + `NdlbSettingsActivity` / `NdlbSettingsFragment` |

| file | role |
|---|---|
| `NdlbViews.kt` | the Discover tab registry: `NdlbView(id, labelRes, landing, gate, render)` — the tab strip, page dispatch, landing search row and Back rules all read this table |
| `NdlbModules.kt` | the bridge's module map (`GET <bridge>/modules`, 30 s process-wide): the gigs gate every gigs surface reads |
| `NdlbCharts.kt` | the bridge's chart table (`GET <bridge>/chart-catalog`, 10 min process-wide): `groupsOf` (drop non-charts, append the Bridge group), `resolve` (stored chart, else the catalog's `default`, else the asked group's first), `labelOf`, `defaultOf`, and the built-in fallback table |
| `NdlbApi.kt`, `NdlbModels.kt`, `NdlbText.kt` | the bridge client (every request built by a pure, testable function), the response models, the credit/title rules |
| `NdlbDiscoverFragment.java` | the Discover tab host: four pages, their state, the Back ladder |
| `NdlbSection.java`, `NdlbDownloads.java`, `NdlbRemixDialog.java` | the artist-page section, the Downloads tab's bridge section, the remix dialog |
| `NdlbFetches.java`, `NdlbActions.java`, `NdlbPreviewer.java`, `NdlbImages.java`, `NdlbPlay.java` | the shared primitives: fetch registry, row glyphs, preview player, cover loading, playing a library track |
| `NdlbLandingCache.java`, `NdlbArtistCache.java`, `NdlbPrefetch.java`, `NdlbNowPlaying.java`, `NdlbDeepLink.java` | the memory caches, the +5 s warm-up, the playing-artist seed, the cross-screen deep link |
| `NdlbSettings.kt` + the settings activity/fragment | the bridge URL and token and the fork's own settings page |

The bridge is the only address the app knows (the module contract is in the bridge repo,
`docs/DISCOVER-CONTRACT.md`): the gigs service is a bridge **module** served under
`<bridge>/gigs/`, announced by `GET <bridge>/modules`, so there is no second URL in the app and
the Gigs & Festivals tab, the landing rail and the track menu's Gigs row appear only while the
bridge says the module is configured and available.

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

In the app: **Settings -> `ndlb`** — the last row of Tempus Settings opens the fork's own page
(titled "Music requests & Discover"). The preference keys it reads and writes:

| key | what |
|---|---|
| `ndlb_base_url` | the bridge base URL, e.g. `http://your-bridge:8687` |
| `ndlb_token` | the `BRIDGE_TOKEN` value, sent as `X-NDLB-Token` |
| `ndlb_gigs_url` | **ignored since ndlb.76** — the gigs service is a bridge module now (`GET <bridge>/modules`, served under `<bridge>/gigs/`); a pref left by an older build is never used as a URL and is removed at the next start |
| `ndlb_gigs_loc` | the saved location id the Gigs rail and the Gigs tab search from (blank = the service's home); `ndlb_gigs_loc_label` is its display name |
| `ndlb_mix_source` | default DJ-set search source (YouTube / Mixcloud / … / Mixed bag) |
| `ndlb_mix_bag` | the mixed-bag engines ticked on the DJ Sets page (empty = every engine on the bridge) |
| `ndlb_mix_persource` | rows per engine for the mixed bag (0 = bridge default) |

The page also has rows that store nothing locally: **Test connection** (`GET /status` on the
bridge), **Gigs locations** (picks the saved location from the gigs service), **Mixed bag
engines**, **Weekly shows** (the bridge's `/shows` follow list, written with `POST /follow`),
**Clear fetched markers** (drops the local "already fetched" markers; the library keeps the
tracks), and **About**, which names the running fork build.

Without `ndlb_base_url` the Discover tab opens empty and makes no read; the tab itself is a
permanent bottom-nav entry. Everything outside the fork's tabs behaves like upstream Tempus.

## Build

Toolchain: JDK 21, Android SDK with `platforms;android-37.0` and build-tools 36.1.0, the Gradle
wrapper (9.8.0) fetches itself. Upstream flavors apply unchanged.

```bash
./gradlew assembleTempusDebug          # flavor names come from upstream's app/build.gradle
./gradlew :app:testTempusDebugUnitTest --tests "com.eddyizm.tempus.ndlb.*"   # 61 ndlb unit tests
```

Installable builds are attached to the Releases of this repo (debug-signed, like upstream's
prerelease builds).

## Versioning and changelog

- `versionName` is the upstream base plus the fork suffix: **`4.35.0-ndlb.80`** = upstream v4.35.0,
  fork build 80. `versionCode` matches upstream's; the APK is `com.eddyizm.tempus.debug`,
  debug-signed, so it installs alongside an upstream install rather than over it.
- Every public cut is a tag/release `ndlb.N` (e.g. `ndlb.80`) carrying its APK; the release notes
  name the APK, its sha256 and the test count.
- **`FORK-CHANGELOG.md`** lists what each fork build changed. Upstream's `CHANGELOG.md` is
  untouched and still describes upstream's own releases.
- The whole source delta against the pinned upstream tag is `ndlb-tempus.patch`; `FORK-NOTES.md`
  names the exact commit range and the rebase recipe.

## Reporting

Issues and patches for the ndlb layer go here; player bugs that this diff does not touch belong
upstream. `FORK-NOTES.md` has the diff map and the rebase recipe.
