# FORK-NOTES — tempus-ndlb

## Identity

| | |
|---|---|
| upstream | eddyizm/tempus, tag `v4.34.0` (upstream `main` HEAD at fork time) |
| branch | `ndlb` |
| delta | 49 commits, 35 files, +7,565 lines, -1 for the source change (`ndlb-tempus.patch`,
7,917 lines, 35 file headers, `git diff v4.34.0..80b0e435`; the docs commit on top is not
in the patch) |
| licence | GPL-3.0, upstream's, unchanged |
| new code | `app/src/main/java/com/eddyizm/tempus/ndlb/` — 13 files, about 6,300 lines |

## What the diff touches

New package `com.eddyizm.tempus.ndlb`: `NdlbDiscoverFragment.java` (the tab host: Discover, Top
Lists, DJ Sets, Gigs & Festivals), `NdlbSection.java` (artist-page section), `NdlbDownloads.java`
(Downloads tab bridge section, fetch flow, Latest tracks), `NdlbPlay.java`,
`NdlbRemixDialog.java`, `NdlbActions.java` (the shared row glyphs: golden play, grey download,
grey preview play/pause), `NdlbPreviewer.java` (the 30 s preview player), and the Kotlin pieces
`NdlbApi.kt` (bridge client), `NdlbModels.kt`, `NdlbSettings.kt`, `NdlbText.kt`,
`NdlbSettingsActivity.kt` + `NdlbSettingsFragment.kt` (the fork's own settings page,
`res/xml/ndlb_preferences.xml`). Unit tests for the models and text helpers are new files too
(`Ndlb*Test.kt`, 48 tests, all green).

Upstream edits: the artist page (fragment + layout sector), the player controller (the Remixes
badge), `strings.xml`, `global_preferences.xml` (one row that opens the ndlb settings page),
manifest/build wiring. `UPSTREAM.md` sits in the clone's `.git/info/exclude` and is not part of
the patch.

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
