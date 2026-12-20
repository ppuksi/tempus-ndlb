# tempus-ndlb

Fork of [eddyizm/tempus](https://github.com/eddyizm/tempus) (Android Subsonic/OpenSubsonic player)
with the ndlb tabs added on top of the bridge: Discover, Top Lists, DJ Sets, Gigs & Festivals.

- Upstream base: `v4.34.0`
- Branch: `ndlb` (46 commits, 26 files, +6,595 lines for the source change, `ndlb-tempus.patch`,
  i.e. `git diff v4.34.0..b702e472`; the docs commit on top adds this README, FORK-NOTES,
  `docs/screenshots/` and the patch file itself)
- Licence: GPL-3.0 (upstream's licence, kept)

## What this fork adds

A Discover tab host at the top level with four tabs:

| tab | what it does |
|---|---|
| **Discover** | similar artists and albums, top songs, artist catalogue, missing albums, album detail, artist image, request album / discography / artist |
| **Top Lists** | monthly charts (in-library vs not owned) |
| **DJ Sets** | DJ-set search and fetch for artists you own, with in-library detection |
| **Gigs & Festivals** | gigs and festivals from the optional `gigs` service |

Plus: a remix dialog on a track, a "request a song" (fetch) flow in the Downloads tab, and the
single-track lane hooked to the bridge's `POST /track`.

The new code is the package `com.eddyizm.tempus.ndlb` (nine files, about 5,700 lines):
`NdlbDiscoverFragment.java`, `NdlbSection.java`, `NdlbDownloads.java`, `NdlbPlay.java`,
`NdlbRemixDialog.java`, `NdlbApi.kt`, `NdlbModels.kt`, `NdlbSettings.kt`, `NdlbText.kt`.
Small upstream edits wire the fragment, the layout sector, the strings and the settings
category. Four unit test files (35 tests) sit under `app/src/test/java/com/eddyizm/tempus/ndlb/`.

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

Same bridge as the desktop client (the `ndlb` repo). Field-level contract:
`docs/DISCOVER-CONTRACT.md` in the bridge repo.

## Configuration

In the app: **Settings -> ndlb** (a settings category added by this fork):

| key | what |
|---|---|
| `ndlb_base_url` | the bridge base URL, e.g. `http://your-bridge:8687` |
| `ndlb_token` | the `BRIDGE_TOKEN` value, sent as `X-NDLB-Token` |
| `ndlb_gigs_url` | the optional gigs service base URL |

Without `ndlb_base_url` the Discover tabs hide themselves and the app behaves like upstream
Tempus.

## Build

Toolchain: JDK 21, Android SDK with `platforms;android-37.0` and build-tools 36.1.0, the Gradle
wrapper (9.8.0) fetches itself. Upstream flavors apply unchanged.

```bash
./gradlew assembleTempusDebug          # flavor names come from upstream's app/build.gradle
./gradlew :app:testTempusDebugUnitTest --tests "com.eddyizm.tempus.ndlb.*"   # 35 unit tests
```

`scripts/build.sh` in this repo wraps the build and copies a versioned APK to `dist/`.
See `docs/BUILD.md` for the toolchain detail (SDK/JDK paths, flavor facts, the API 37 trap).

Installable builds are attached to Releases of this repo.

## Reporting

Issues and patches for the ndlb layer go here; player bugs that this diff does not touch belong
upstream. `FORK-NOTES.md` has the diff map and the rebase recipe.
