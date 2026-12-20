# FORK-NOTES — tempus-ndlb

## Identity

| | |
|---|---|
| upstream | eddyizm/tempus, tag `v4.34.0` (upstream `main` HEAD at fork time) |
| branch | `ndlb` |
| delta | 46 commits, 26 files, +6,595 lines, -1 for the source change (`ndlb-tempus.patch`,
6,866 lines, 26 file headers, `git diff v4.34.0..b702e472`; the docs commit on top is not
in the patch) |
| licence | GPL-3.0, upstream's, unchanged |
| new code | `app/src/main/java/com/eddyizm/tempus/ndlb/` — 9 files, about 5,700 lines |

## What the diff touches

New package `com.eddyizm.tempus.ndlb`: `NdlbDiscoverFragment.java` (the tab host: Discover, Top
Lists, DJ Sets, Gigs & Festivals), `NdlbSection.java`, `NdlbDownloads.java` (Downloads tab bridge
section, fetch flow), `NdlbPlay.java`, `NdlbRemixDialog.java`, and the Kotlin pieces
`NdlbApi.kt` (bridge client), `NdlbModels.kt`, `NdlbSettings.kt`, `NdlbText.kt`. Unit tests for
the models and text helpers are new files too (`Ndlb*Test.kt`, 35 tests, all green).

Upstream edits: the artist page (fragment + layout sector), `strings.xml`, `global_preferences.xml`
(the `ndlb` settings category), manifest/build wiring. `UPSTREAM.md` sits in the clone's
`.git/info/exclude` and is not part of the patch.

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
