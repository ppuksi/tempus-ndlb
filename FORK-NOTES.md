# FORK-NOTES — tempus-ndlb

## Identity

| | |
|---|---|
| upstream | eddyizm/tempus, tag `v4.34.0` (upstream `main` HEAD at fork time) |
| branch | `ndlb` |
| delta | 52 files, +12,133 lines, -165 against the tag at build `ndlb.74` (`ndlb-tempus.patch`, about 12,800 lines, 52 file headers, `git diff v4.34.0..HEAD` regenerated at that build's source commit; the patch file itself and `docs/screenshots/` are excluded from it) |
| licence | GPL-3.0, upstream's, unchanged |
| new code | `app/src/main/java/com/eddyizm/tempus/ndlb/` — 20 files, about 9,970 lines |

## What the diff touches

New package `com.eddyizm.tempus.ndlb`: `NdlbDiscoverFragment.java` (the tab host: Discover, Top
Lists, DJ Sets, Gigs & Festivals), `NdlbSection.java` (artist-page section), `NdlbDownloads.java`
(Downloads tab bridge section, fetch flow, Latest tracks), `NdlbPlay.java`,
`NdlbRemixDialog.java`, `NdlbActions.java` (the shared row glyphs: golden play, grey download,
grey preview play/pause), `NdlbPreviewer.java` (the 30 s preview player), `NdlbFetches.java` (the
process-wide in-flight fetch registry: one POST, one poll loop per track, one status word on every
screen), `NdlbNowPlaying.java` (the playing artist, read from the player's MediaMetadata extras
and remembered across starts), `NdlbPrefetch.java` (the +5 s background warm-up after a track
settles), `NdlbLandingCache.java` / `NdlbArtistCache.java` (the Discover landing's and the artist
page's in-memory payloads), `NdlbDeepLink.java`, `NdlbImages.java`, and the Kotlin pieces
`NdlbApi.kt` (bridge client), `NdlbModels.kt`, `NdlbSettings.kt`, `NdlbText.kt`,
`NdlbSettingsActivity.kt` + `NdlbSettingsFragment.kt` (the fork's own settings page,
`res/xml/ndlb_preferences.xml`). Unit tests for the models and text helpers are new files too
(`Ndlb*Test.kt`, 49 tests, all green).

Upstream edits: the artist page (fragment + layout sector), the player controller (the Remixes
badge) and the player bottom sheet (the playing-artist hand-off), the 3-dot track menu
(`SongBottomSheetDialog` + its layout, the fork's Remixes / DJ sets / Gigs rows), the downloads
fragment + its layout (the fork's section), `AlbumArtContentProvider` (the cover-art deadlock
fix), `MainActivity` / `NavigationHelper` / `nav_graph.xml` and `bottom_nav_menu.xml` (the
Discover destination), `SettingsContainerFragment` + `global_preferences.xml` (one row that opens
the ndlb settings page), `strings.xml` and `arrays.xml`, the manifest and build wiring, and
`.gitattributes`. `UPSTREAM.md` sits in the clone's `.git/info/exclude` and is not part of the
patch.

## Rebase recipe

```bash
git fetch upstream --tags
git rebase upstream/v4.34.0   # branch ndlb
./gradlew assembleTempusDebug
```

The upstream Java UI (Views, not Compose) is the moving part: the artist fragment and the
preference XML are where conflicts will land. Re-run the app against the bridge before pushing.

This repo is published standalone, not as a GitHub fork: GitHub hides forks from repository search by default.
Push the branch as a normal repo, keep GPL-3.0, credit upstream in the first README line.
