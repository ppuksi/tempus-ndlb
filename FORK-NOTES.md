# FORK-NOTES — tempus-ndlb

## Chart table from the bridge (ndlb.78)

The Top Lists picker no longer carries a chart list: `GET <bridge>/chart-catalog` answers the
bridge's own grouping (`groups[{key,label,items[{key,label}]}]`, `charts[{key,label,kind}]`,
`default`) and `NdlbCharts.kt` is the one reader — one answer per process (TTL 10 min), warmed by
`NdlbPrefetch` (step 0), cleared by `NdlbSettings.setBaseUrl`.

- `NdlbCharts.groupsOf(outcome)` is the whole rule, pure and unit-tested: a group item that is not
  in `charts[]` is dropped (the `tracking` group's `__movers__` is a movers lane and
  `/charts?genre=__movers__` answers 400, so the group goes with it), a chart listed twice is
  drawn once, and the charts sitting in no group (`jazz, metal, soul, blues, folk, reggae, classical,
  latin`) become the trailing **Bridge** group — the desktop fork's picker does the same.
- `NdlbCharts.resolve(groups, group, chart)` is the state rule: a known chart keeps itself and
  pulls its group with it, an unknown chart lands on the asked group's first, and a stored id is
  validated against the CATALOG when there is one (never against the built-in arrays).
- `NdlbCharts.FALLBACK` is the old `TL_GROUPS` / `TL_KEYS` / `TL_LABELS` table (6 groups, 45 keys —
  the same 45 keys as the live `charts[]`), drawn only while the first answer is in flight, and
  after a refusal together with `Chart list: built-in (<reason>) — tap to ask the bridge again`.
  A failed answer is fresh for the TTL, so the page does not loop against a dead bridge.
- The two chip rows keep their horizontal scroll across the redraw a chip tap causes (the group
  row runs past the screen edge once Bridge is there).

## Discover tab views registry (ndlb.77)

The Discover tab's pages are a table now: `app/src/main/java/com/eddyizm/tempus/ndlb/NdlbViews.kt`
holds `NdlbView(id, labelRes, landing, gate, render)` and `NdlbViews.ALL` = Discover, Top Lists,
DJ Sets, Gigs & Festivals. The fragment (`NdlbDiscoverFragment`) reads it and nothing else:

- the tab strip (`fillTabBar`) is `NdlbViews.visible()` — the table filtered by each `gate()`, so
  the gigs bridge-module gate (`NdlbModules.gigsReady()`) hides and shows the tab as before;
- `openPage(id)` looks the view up (`byId`), refuses a shut gate (asking `/modules` once more and
  re-opening when the bridge says yes), then calls `view.open(this)`; `onCreateView` restores
  `page` and calls the same hook;
- the render hooks are four package-private fragment methods `pageDiscover()` / `pageTopLists()` /
  `pageDjSets()` / `pageGigs()` (the gigs one carries the state resets that used to sit in
  `openPage`);
- the search row and the Back callback read `NdlbViews.isLanding(page)`; `landingId()` is the
  saved-state default and what Back returns to.

Adding a page = one `pageXxx()` method + one row in `ALL`. `NdlbViewsTest.kt` pins the table
(ids/order/labels, one landing, the gigs gate on the module answer, the deep-link ids).

## Gigs through the bridge (plan 1A M3, ndlb.76)

The bridge is the only address the client knows. The gigs service is a bridge module
(`GET <bridge>/modules` → `modules.gigs`, prefix `/gigs/`, module contract v1), so the app has no
gigs address of its own: `NdlbSettings.gigsUrl()` is the bridge base, `NdlbApi` sends every gigs
call to `<bridge>/gigs/...`, and the two writes (`POST`/`DELETE /gigs/locations`) carry
`X-NDLB-Token` like the other ndlb POSTs. `NdlbModules.kt` keeps one process-wide `/modules`
answer for 30 s and gates the Gigs & Festivals tab, the landing's gigs rail and the track menu's
Gigs row on `configured && available`; `NdlbApi.gigsBase` applies the same gate to every
`/gigs/` call, so a hidden module also means no request. A stale `ndlb_gigs_url` pref from an older
build is ignored and removed at the next process start.

## Identity

| | |
|---|---|
| upstream | eddyizm/tempus, tag `v4.35.0` (upstream `main` HEAD at rebase time, 2026-12-23) |
| branch | `ndlb` |
| delta | 62 files, +13,532 lines, -171 against the tag at build `ndlb.78` (`ndlb-tempus.patch` = `git diff v4.35.0..<source commit>` of that build, 14,345 lines, 62 file headers; the docs commit that carries the patch sits on top of it and is not in it; the patch file itself and `docs/screenshots/` are excluded) |
| licence | GPL-3.0, upstream's, unchanged |
| new code | `app/src/main/java/com/eddyizm/tempus/ndlb/` — 23 files, about 10,800 lines |

## What the diff touches

The module map (what to change for a new tab, a new bridge call, a new row action, a new cached
payload, a new setting) is the "Code layout" table in `README.md` — one row per concept, and the
Discover tabs are a registry (`NdlbViews.ALL`), not four branches in the fragment.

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
`NdlbModules.kt` (the bridge module map and the gigs gate), `NdlbViews.kt` (the Discover tab's
view registry), `NdlbCharts.kt` (the bridge's chart table and the picker rules), `NdlbSettingsActivity.kt` + `NdlbSettingsFragment.kt` (the fork's own settings
page, `res/xml/ndlb_preferences.xml`). Unit tests for the models, the text helpers, the module
gate and the view registry are new files too (`Ndlb*Test.kt`, 61 tests, all green).

Upstream edits: the artist page (fragment + layout sector), the player controller (the Remixes
badge, next to the devices button upstream added in v4.35.0) and the player bottom sheet (the
playing-artist hand-off), the 3-dot track menu (`SongBottomSheetDialog` + its layout — the fork's
Remixes / DJ sets / Gigs rows sit in upstream's icon-row layout, each with its own vector drawable:
`res/drawable/ndlb_ic_menu_remixes.xml`, `ndlb_ic_menu_djsets.xml`, `ndlb_ic_menu_gigs.xml`), the
downloads fragment + its layout (the fork's section), `AlbumArtContentProvider` (the cover-art
deadlock fix, kept in front of upstream's own experimental cover-art cache branch), `MainActivity`
/ `NavigationHelper` / `nav_graph.xml` and `bottom_nav_menu.xml` (the Discover destination),
`SettingsContainerFragment` + `global_preferences.xml` (one row that opens the ndlb settings page),
`ClearCoverArtCacheDialog.kt` (upstream's clear-cache dialog wipes the fork's `cacheDir/albumart`
alongside Glide's, and upstream's settings summary counts it),
`strings.xml` and `arrays.xml`, the manifest and build wiring, and `.gitattributes`. `UPSTREAM.md`
sits in the clone's `.git/info/exclude` and is not part of the patch.

## Rebase recipe

```bash
git fetch upstream --tags
git rebase upstream/v4.35.0   # branch ndlb
./gradlew assembleTempusDebug
```

The upstream Java UI (Views, not Compose) is the moving part: the artist fragment and the
preference XML are where conflicts will land. Upstream v4.35.0 re-shaped the two places the fork
patches most visibly — `AlbumArtContentProvider.openFile()` (an experimental cover-art cache read
added ahead of the old nested-Glide fallback, so the fork's plain-HTTP fetch must stay behind
upstream's branch) and `bottom_sheet_song_dialog.xml` (every menu row became an
`@style/BottomSheetIconRow` container, so the fork's three rows are containers too). Re-run the
app against the bridge before pushing.

This repo is published standalone, not as a GitHub fork: GitHub hides forks from repository search by default.
Push the branch as a normal repo, keep GPL-3.0, credit upstream in the first README line.
