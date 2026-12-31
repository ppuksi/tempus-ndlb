# Fork changelog — tempus-ndlb

Fork builds add the `-ndlb.N` suffix to the upstream `versionName` (`4.35.0-ndlb.75` = upstream
v4.35.0 + fork build 75). `versionCode` stays upstream's. This file lists the fork's own changes;
upstream's `CHANGELOG.md` is left exactly as upstream ships it.

## ndlb.80 — 2026-12-31

`4.35.0-ndlb.80` · 62 ndlb unit tests, 507 in the whole suite · **previews play on the sources
that need a Range request, the gigs price sits on the row's right edge, and a merged gig shows
its other listings.**

- **`NdlbPreviewer`**: the preview `MediaPlayer` now gets `Range: bytes=0-` as a request header.
  hardstyle.com's `/track_preview/<label>/<uuid>` answers `200 audio/mpeg` with Content-Length 0
  to a plain GET and `206` with the whole 30 s mp3 to a Range GET, so the Hardstyle.com Top 100 and
  Hardcore Top 100 (site preview URL, no Deezer id) were silent. Deezer preview URLs honour the
  header too, so every source keeps one code path.
- **`gigRow`**: the ticket price is the row's trailing column (right-aligned beside the
  title/venue/in-library text) instead of its own line under the thumbnail.
- **`gigDetail`**: a second/third source for the same event — the gigs service now folds
  cross-source duplicates — is listed as `Other listings (N)` with a tap-to-open link each, so the
  other listings are one tap away from the single event page.

## ndlb.79 — 2026-12-28

`4.35.0-ndlb.79` · 62 ndlb unit tests (61 → 62) · **the Top Lists cold open takes the bridge's own
default chart** (`chart-catalog.default`), so the app keeps no chart key of its own.

- **`NdlbCharts.defaultOf(outcome)`**: the catalog's `default` field (`all` today), null when there
  is no answer, no field, or a blank one.
- **`resolve(groups, groupKey, chartKey, defaultKey)`** (new optional fourth argument, `@JvmOverloads`
  so the Java callers and the old 3-argument form keep working): a stored/asked chart still wins;
  with no chart the catalog's default is looked up in whichever group owns it; only then does the
  old rule apply (the asked group, else the first group's first chart). A default the table does
  not know is ignored, never drawn as an empty chip.
- **`NdlbDiscoverFragment`**: `toplistsGroup` / `toplistsChart` start null (and the saved-instance-state
  restore defaults to null), and `renderTopLists()` passes `NdlbCharts.defaultOf(cat)` to the
  resolver. The hardcoded `"deezer"` / `"all"` are gone from the fragment: a bridge that picks
  another default (or a chart the app has never seen) is followed without a client build.
  On the cold path (built-in table drawn while the first catalog answer is in flight) the resolver
  fills the position from the table exactly as before (`deezer` / `all`), which the new test pins.
- **`NdlbChartsTest.aColdOpenLandsOnTheCatalogsDefaultChart`**: the live catalog's default, a
  catalog whose default sits in a non-first group, a stored chart beating the default, a failed /
  blank / missing default, an unknown default, and the built-in table's cold open.
- AVD (headless `ndlb`, 4.35.0-ndlb.79 over .78): `NdlbCharts: chart-catalog answer: ok, charts=45,
  groups=7, picker=deezer:8+edm:8+hardstyle:2+beatport:13+traxsource:2+spotify:4+bridge:8`;
  Discover → Top Lists opens on **Deezer → Global Top** (the bridge's `default`), chips are the
  bridge's grouping, body loads (Dracula (with JENNIE) first). A50 `install -r` → 4.35.0-ndlb.79.

## ndlb.78 — 2026-12-28

`4.35.0-ndlb.78` · 61 ndlb unit tests (55 → 61) · **the Top Lists picker reads the bridge's own chart
table** (`GET /chart-catalog`): the static `TL_GROUPS` / `TL_KEYS` / `TL_LABELS` arrays are gone from
the fragment.

- **`NdlbCharts.kt`** (`object`, one answer per process, TTL 10 min, `refresh()` from the page /
  `ensure()` from the prefetch warm, `clear()` on a base-URL change): `GET /chart-catalog` →
  `NdlbChartCatalog` (`charts[]`, `groups[]`, `default`). A chart the bridge adds to its
  CHART_GENRES now shows up in the picker with no client release, and so does a group it renames.
- **`groupsOf()` is the rule that turns the answer into chips**: a group item that is not in
  `charts[]` is dropped (the `tracking` group's `__movers__` is a movers lane, `/charts?genre=
  __movers__` answers 400, so the whole group goes), a chart listed twice is drawn once, and the
  charts that sit in no group (`jazz, metal, soul, blues, folk, reggae, classical, latin`) become a
  trailing **Bridge** group, exactly like the desktop fork's picker.
- **`resolve()` / `labelOf()`** replace `groupOfChart()` / `labelOfChart()`: a remembered chart
  keeps itself and pulls its group with it (validated against the CATALOG when there is one, never
  against the built-in arrays), an unknown chart lands on the group's first, labels are the bridge's
  wording (e.g. "Beatport Hype Top 100").
- **The built-in table is only the fallback**: `NdlbCharts.FALLBACK` is the old 6-group / 45-chart
  table (same 45 keys as the live `charts[]`), drawn while the first answer is in flight, and after a
  refusal with the line `Chart list: built-in (<bridge reason>) — tap to ask the bridge again`
  (a failed answer is fresh for the TTL, so the page never loops against a dead bridge).
- **Also**: `NdlbPrefetch` warms the catalog (step 0 of the +5 s warm), `NdlbSettings.setBaseUrl`
  clears it, `NdlbApi.chartCatalog()` is a plain open GET (`pageScoped = false`, it is cached).
- **The chip rows keep their scroll.** A chip tap redraws the whole page; the group row (now
  carrying `Spotify`, then `Bridge`) and the chart row are put back where they were instead of
  jumping to the first chip, so the chip you just picked stays in view. The offset is read from
  each row's own scroll listener, so a manual swipe survives the redraw an arriving catalog
  triggers too, and the posted restore only scrolls a row that is still attached.
- **Audit** (cassandra, glm-5.3-flash, `~/.hermes/profiles/cassandra/reports/AUDIT_tempus_ndlb78_20261228.md`):
  **SHIP FIRST**, 2 MEDIUM + 4 LOW, all closed in this build:
  - M1 `clear()` raced an in-flight fetch: the old bridge's answer could be stored with
    `fetchedAt = now` and read as fresh for the full TTL after a base-URL switch. `NdlbCharts` now
    carries a generation bumped by `clear()`; `accept()` drops an answer from another generation
    (and leaves `inFlight` to the new bridge's own read).
  - M2 the README/FORK-NOTES "62 files" delta is the count with `ndlb-tempus.patch` and
    `docs/screenshots/` excluded (the bare range counts the fork's own 14k-line patch file and the
    8 screenshots, so it reads 71 files / +28,001). Both docs now say so and quote the git range
    they mean.
  - L1 a read throwing an unchecked error could wedge `inFlight` forever: `read()` folds any
    Throwable into a local `Failed`.
  - L2/L3 manual chip-row scroll was lost on the answer-arrival redraw, and the posted restore
    could run on a detached row: scroll listener + `isAttachedToWindow()` guard.
  - L4 `default` / `tag_aliases` / `tag_lanes` are deliberately unread by this client (stated in
    `FORK-NOTES.md`).
- **`NdlbChartsTest.kt`** (6 tests, 55 → 61): the live shape (7 groups in, 7 out: tracking gone,
  Bridge appended, Deezer keeps the bridge's 2→8 items), the bridge labels, `resolve()` on every
  start state, the absent-key shapes (`{}`, groups-only, keys-only items, a group with no key), one
  chart = one chip, and the built-in table (6 groups, 16/8/2/13/2/4 keys, 45 unique, no key in two
  groups).
- 506 total unit tests (61 ndlb, 64 classes), 0 failures; bridge contract section in
  `docs/DISCOVER-CONTRACT.md` (UPDATE 2026-12-28).
- Verified on the `ndlb` AVD (`4.35.0-ndlb.78`, installed -r over .77, data kept): `logcat` line
  `NdlbCharts: chart-catalog answer: ok, charts=45, groups=7,
  picker=deezer:8+edm:8+hardstyle:2+beatport:13+traxsource:2+spotify:4+bridge:8`; the group row
  shows `Deezer, EDM Top 100, Hardstyle.com, Beatport, Traxsource, Spotify, Bridge`; Deezer's chart
  row ends at `Alternative` (the bridge's 8, not the built-in 16); tapping `Bridge` keeps the row
  scrolled on it and loads `Jazz` (Samara Joy, Laufey, …); with the base URL pointed at a dead
  port the page draws the built-in table and the line `Chart list: built-in (bridge not answering)
  — tap to ask the bridge again` (body: `Global Top unavailable: bridge not answering — tap to
  retry`), and the catalog is back as soon as the URL is restored. Also installed on the A50
  (`4.35.0-ndlb.78`, `adb install -r`); the same build is on `dist/LATEST.apk`.

## ndlb.77 — 2026-12-27

`4.35.0-ndlb.77` · 55 ndlb unit tests · **the Discover tab's view registry** (`NdlbViews`): one table
adds a page.

- **`NdlbViews.kt`** — `NdlbView(id, labelRes, landing, gate, render)`, one row per tab in
  `NdlbViews.ALL`: Discover, Top Lists, DJ Sets, Gigs & Festivals. `byId`, `visible()` (the table
  filtered by each gate), `landingId()` and `isLanding()` are the only things the fragment reads.
- **The fragment reads the table instead of four hard-coded strings.** The tab strip
  (`fillTabBar`) is built from `NdlbViews.visible()`; the page dispatch in `openPage` and in
  `onCreateView` is the view's own `open(fragment)` hook (four package-private `pageXxx()` hooks
  on the fragment); the search row and the Back callback's enabled state come from
  `NdlbViews.isLanding(page)`; the gate check and its `/modules` retry are the view's `gate()`.
  A new tab is one `pageXxx()` method plus one row in `ALL` — the gate (the gigs bridge module,
  `NdlbModules.gigsReady()`) keeps its old behaviour, including the re-ask on a refused open.
- **`NdlbViewsTest.kt`** — the table's order/ids/labels, exactly one landing page, the gigs gate
  reading the module answer (a cold process hides Gigs & Festivals), and the deep-link ids being
  the registry's own (52 → 55 ndlb tests).
- Verified on the emulator (`ndlb` AVD, `4.35.0-ndlb.77`): four tabs on the landing, Top Lists,
  DJ Sets and Gigs & Festivals each render through the registry, system Back from Gigs returns to
  the landing, the tab strip drops Gigs & Festivals when the bridge answers no module state (dead
  base URL → three tabs, "Charts unavailable") and brings it back once the bridge answers again.

## ndlb.76 — 2026-12-27

`4.35.0-ndlb.76` · 52 ndlb unit tests · **gigs go through the bridge** (plan 1A M3: the gigs service
is a bridge module, `<bridge>/gigs/*`, gated on `GET <bridge>/modules`).

- **Gigs base = bridge base.** The app no longer knows a separate gigs address: every gigs call is
  `<bridge>/gigs/...` (events, event, locations, cities, ics), forwarded by the bridge's module
  proxy. `NdlbSettings.gigsUrl()` returns the bridge base; a `ndlb_gigs_url` pref left on a device by
  an older build is ignored (never used as a URL) and dropped on the next process start.
- **Visibility from `/modules`.** The Gigs & Festivals tab, the landing's gigs rail and the track
  menu's Gigs row exist only while `GET <bridge>/modules` answers `modules.gigs.configured &&
  modules.gigs.available` (module contract v1 §5). One process-wide answer kept 30 s
  (`NdlbModules`), refreshed on the Discover tab's entry, on the settings page and at app start; a
  failed refresh keeps the last good answer. `NdlbApi` passes every `/gigs/` call through the same
  gate, so while the module is not ready no `/gigs/` request leaves the app and the gigs page names
  the reason instead ("gigs module not configured on the bridge — tap to retry").
- **Token on the writes.** `POST /gigs/locations` and `DELETE /gigs/locations?id=` carry the same
  `X-NDLB-Token` header as every other ndlb POST (the bridge's write gate); the GETs send none.
- **Settings**: the "Gigs service URL" field is gone; the Gigs category carries a note that the
  bridge serves `/gigs` and `/modules`, with the module state `/modules` last answered.
- Unit tests: `NdlbModulesTest.kt` pins the `<bridge>/gigs/events` URL shape and the gate rule on
  the §5 envelope (49 → 52).

## ndlb.75 — 2026-12-23

`4.35.0-ndlb.75` · 49 ndlb unit tests + the full suite (494 tests, 61 classes, 0 failures) · **the
fork moves onto upstream v4.35.0** (18 upstream commits, 135 files; the fork's 87 commits replayed on
the new tag, 5 conflict stops). Audit: cassandra, FIX FIRST — fixes in this build.

- **Audit fixes.** Upstream's new "Clear cover art cache" row counted and cleared only Glide's cache
  while the fork's provider writes to `cacheDir/albumart` (the only cover cache in use with the
  experimental pref off): the Glide tick now wipes that directory too and the settings summary
  counts it. Also: the two unused Glide imports are gone from `AlbumArtContentProvider` and a null
  Subsonic client (mid-logout) now throws `FileNotFoundException` instead of an NPE out of
  `openFile`; the empty `actionNdlbSettings()` stub is removed. `scripts/build.sh` runs the whole
  `:app:testTempusDebugUnitTest` task (not only the ndlb filter) and the receipt records both
  counts.

- **Cover art: upstream's new cache lands in front of the fork's deadlock fix.**
  `AlbumArtContentProvider.openFile()` now first asks upstream's experimental cover-art cache
  (`CoverArtCacheManager`, preference default off) and only when that answers nothing falls back to
  the fork's plain-HTTP fetch into `cacheDir/albumart` — upstream's own fallback is still the nested
  `Glide…submit().get()` inside `openFile()` that deadlocks the source pool, so it stays out.
- **The 3-dot track menu follows upstream's new icon rows.** v4.35.0 gave every bottom-sheet row an
  icon; the fork's Remixes (top) and DJ sets / Gigs (bottom) rows are now `BottomSheetIconRow`
  containers with their own glyphs (`ndlb_ic_menu_remixes.xml`, `ndlb_ic_menu_djsets.xml`,
  `ndlb_ic_menu_gigs.xml`), so the menu is one style from top to bottom. The options still scroll.
- **New upstream features come along**: a devices sheet for choosing where music plays (the player's
  bottom row gains a devices button next to the fork's `(R)` Remixes badge; it shows only when UPnP
  or cast is offered), current server information in Settings, the extended offline cover-art cache
  preference, Dutch localization, the Android Auto queue fix and the cast/Yamaha/search fixes.
- **Docs and pin**: `UPSTREAM.md` pinned to `v4.35.0`, README/FORK-NOTES numbers re-derived against
  the new tag (56 files, +12,229/−171), `ndlb-tempus.patch` regenerated from `v4.35.0`.

## ndlb.74 — 2026-12-22

`4.34.0-ndlb.74` · 49 ndlb unit tests · audit fixes for ndlb.73 (cassandra, FIX FIRST).

- **The list sweep cannot freeze the player any more.** `NdlbPlay.playList` runs on its own
  worker, resolves the tapped row first, has one 8 s deadline for the whole list (a row that does
  not answer is dropped), and a newest-tap-wins token so a late sweep can never start its queue on
  top of a newer tap. It also refuses a song with no id.
- **Album Back goes home.** `lastArtist` is cleared when the landing renders or any top-level page
  opens, so an album opened from New & fresh no longer sends Back to whatever artist was visited
  earlier that session; `gigDetailOpen`/`discoverDeep` are cleared with the view so the rebuild
  after a tab switch does not eat the next Back.
- **The "More like" rail can no longer cache a dead answer**: only an Ok answer with rows is kept
  (a Fail or an empty pending used to stick for the session with no retry), and a bridge change now
  cancels an in-flight warm instead of writing the old bridge's charts back into the cleared cache.
- **New & fresh**: the 15-row cap counts rendered rows only (filtered rows used to eat slots), a
  cover is removed only on a real 404 (an offline read no longer empties the rail) and only after
  the row is attached, the whole rail goes when nothing is left under its header, and the dl button
  is only drawn when the session can actually post.
- **The 1 s start-up warm and the +5 s track warm no longer fight**: `NdlbPrefetch` keeps the
  playing track's title too, so both arm under the same key and the restored track's first metadata
  emission is a no-op instead of aborting the start warm.

## ndlb.73 — 2026-12-22

`4.34.0-ndlb.73` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The list you see is the queue; the bottom of every list is reachable; the "More like" rail is
ready and stays put; New & fresh loses the broken rows and gains its dl button**

- **Downloads (Tracks and Bridge): tapping a track plays the whole visible list as the queue.**
  The top row is the first track and the bottom row the last, so previous walks up the list and next
  walks down it. Every row is resolved to its library song in the background (a small pool, so a
  60-row list answers in a fraction of a second); rows that resolve nothing are skipped and the
  tapped row keeps its place.
- **Bottom room for the overlays.** The peek player bar and the bottom navigation bar used to sit on
  top of the last rows: the Downloads list had no bottom padding at all and the Discover reserve was
  ~40 dp short. One shared reserve (`NdlbUi.bottomReserve`: player bar + nav bar + system bars) now
  pads both, so the last row of any list can be scrolled clear of both.
- **"More like <artist>" loads in the background at app start** (not only five seconds after a track
  settles) and **stays constant** for as long as the same artist is the seed: the time-based expiry
  that reshuffled the rail every few minutes is gone, and the +5 s warm no longer re-fetches a rail
  that is already there. The rail's own reload glyph and a new playing artist are the only things
  that change it.
- **Discover → New & fresh**: every album row has its **dl button** on the right (posts the album
  request). Rows the store cannot identify (no real MusicBrainz id, empty title) are not drawn, and
  a row whose cover art 404s is removed instead of showing the grey placeholder.
- **Album page**: a cold MusicBrainz answer (`pending`) now waits and re-fetches itself instead of
  drawing "Album · 0 tracks"; a genuinely empty release group says so instead of showing an album
  with no info; the in-page **‹ Back works everywhere** (it did nothing when the album was opened
  from the landing) and **system Back returns to the Discover landing** instead of leaving the tab
  for whatever tab was open before.

## ndlb.72 — 2026-12-22

`4.34.0-ndlb.72` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The gigs view keeps your place (opened event → Back, month arrows, tab switches) and shows
ticket prices**

- Opening an event and coming back no longer resets the gigs view. Both Back paths (the in-page
  `‹ Back` and system Back) return to the exact List | Calendar state: the month you were reading,
  the day you picked, the rows and the scroll position. Before, closing an event rebuilt the page
  and dropped `gigMonth` / `gigDayPick` / the per-month cache, so the calendar snapped back to its
  first month and every lookup started over.
- Coming back redraws from the rows and months already loaded: no re-fetch, no jump to the top, and
  the pages pulled with "Show more" survive (they used to be wiped).
- List | Calendar toggling and the location chips no longer refetch or clear the other view.
- The calendar month is saved across tab switches and rotation (mode, month, picked day, search
  text), and its grid draws at once from its own month read instead of waiting for — or being
  hidden by — an empty list window.
- A month whose read fails is no longer cached as an empty month: the grid offers a retry line.
- Days without events cannot be picked (they printed the "widen the time range" line).
- Filter and search changes advance the page generation, so a reply still in flight for the
  previous filter is dropped instead of merged; the month-fetch latch is keyed per generation so an
  invalidated read can no longer leave the grid stuck on "Loading events…"; a failed "Show more"
  keeps the loaded rows and retries from there.
- **Ticket prices on the mobile list rows** (and in the event detail), coloured green (cheap) to
  red (dear). Events whose sources carry no price show nothing; a 0 € "price" (Lippu.fi's unknown
  marker) is treated as no price.

## ndlb.70 — 2026-12-22

`4.34.0-ndlb.70` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**Audit fixes (independent audit of ndlb.60–.69; no crash or stuck row was found, the defects were
about what the screen told the truth about)**

- The artist page's name → MusicBrainz id is answered by `/search` again, never from the folded-name
  warm-up hint (two artists sharing a name could show each other's discography for up to 10 min).
- A failed background warm-up is no longer remembered as a fresh answer: only successful rail answers
  are cached, so a bridge hiccup shows the rails error with its retry instead of a chart-only page.
- Changing the bridge URL in Settings drops the process-wide caches (landing, artist page,
  missing-albums) and re-arms the warm-up, so another bridge's data cannot leak across the switch.
- The "+5 s after the track settles" warm-up re-arms for the same track once the landing cache has
  gone stale (a long track no longer leaves Discover cold), while metadata re-emits still do not
  re-arm it.
- A terminal fetch answer that is not "done" reports the lane's own error word.

## ndlb.69 — 2026-12-22

`4.34.0-ndlb.69` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The playing artist's page is warmed in the background too**

- Five seconds after the playing track settles, the same warm-up also resolves that artist's
  MusicBrainz id (exact name hit) and pulls its discography, its top songs (both limits the two
  artist screens ask for) and the library page's missing-albums answer. `NdlbArtistCache` keeps
  them for ten minutes; the missing-albums section's own cache is seeded, so the library artist
  page renders it before any read.
- Both artist screens read the cache first (the Discover artist page paints the discography and
  the top songs synchronously; a tap on the partial/unavailable notice still asks the bridge).

## ndlb.68 — 2026-12-22

`4.34.0-ndlb.68` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The Discover landing paints from cache**

- The landing (two chart top-5s, the DJ-set rail, New & fresh, the gigs rail, the similar rail) is
  kept in memory for five minutes (`NdlbLandingCache`): reopening the tab paints it in one frame
  with no read at all, and only when the cache is missing or stale is the network asked.
- The similar rail is cached per seed artist, so switching back to the tab with the same artist
  playing costs nothing.

**A +5 s background warm-up per track**

- Five seconds after the playing track settles, one worker warms what the app will show next:
  the landing's own reads into the cache, the similar-songs rail for that artist, and the remix
  fan-out for that track (so the R chip and the track menu's Remixes row answer at once).
- Fast track changes do nothing: a new track cancels the pending timer and the timer only re-arms
  for a *different* track (the player re-emits metadata on play/pause, which must not push it
  forward forever). A newer track's warm-up also stops an older one between steps.

## ndlb.66 — 2026-12-22

`4.34.0-ndlb.66` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**"More like <artist>" — a similar-songs rail at the top of the Discover landing**

- The rail is built from the artist that is **playing** (the same thing the desktop Discover page
  does): the bridge's `GET /similar-songs?artist=<nd artist id>` walks that artist's neighbours and
  returns their top tracks with the library-owned rows dropped.
- Rows carry a cover, title, "artist · album", the grey Preview glyph, the grey Fetch glyph (the
  golden Play + 3-dot menu once the track is in the library), the title/subtitle taps (play or
  fetch / open the artist) and the shared pending note.
- A grey refresh glyph in the rail header forces a fresh fan-out (`refresh=1`) with a
  "Searching…" line while it runs.
- Seed handling: `NdlbNowPlaying` keeps the playing artist's Navidrome id + name (from the
  player's MediaMetadata extras, music only) and remembers the last one in prefs, so a cold start
  still has a seed. Nothing has played yet → no rail.

## ndlb.65 — 2026-12-22

`4.34.0-ndlb.65` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The 3-dot track menu is reachable from every in-library row**

- The fork's Discover and Downloads rows showed the golden play button and nothing else, so the
  track menu (with its Remixes / DJ sets / Gigs rows) was unreachable from them. Every row that is
  in the library now carries a **⋮** immediately to the right of the golden play
  (`NdlbActions.menuButton`): Discover charts (landing + Top Lists), search track rows, artist
  top songs, the artist page's album tracklist, the artist-page missing-albums section's top
  songs, and the Downloads tab's **Tracks** and **Bridge** rows.
- Tapping it opens the app's own track menu (`SongBottomSheetDialog`): `NdlbPlay.openMenu`
  resolves the library `Child` (by `songId` when the row has one, else the same name search play
  uses) and navigates to `R.id.songBottomSheetDialog` with it.
- Models read the bridge's `songId` where it is sent: `NdlbChartItem`, `NdlbTopSong`,
  `NdlbRGTrack` (it was already on `NdlbRemixItem` and `NdlbRecentTrack`).
- A row that lands from a Fetch grows its ⋮ too (the landed row is a library row now).
- Not changed: the Remixes dialog's own golden play rows (a modal inside a modal) and the DJ-set
  / mix rows (they are not library tracks).

## ndlb.64 — 2026-12-22 (supersedes .62/.63)

`4.34.0-ndlb.64` · 49 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The track menu (3 dots) gets the fork's rows**

- Three rows in the song bottom sheet: **Remixes** at the top, and **DJ sets** / **Gigs** at the
  bottom. They show only when the bridge is configured (Gigs also needs the gigs service URL).
- Remixes opens the remix variants dialog for that track.
- DJ sets opens the Discover tab's DJ Sets page and searches for the track's **first artist**;
  Gigs does the same on the Gigs & Festivals page. The credit line is reduced to its first artist
  (`NdlbText.firstArtist`, unit-tested: `;`, Navidrome's ` • `, `feat.`, `with` cut; `,` and `&` do
  not, so "Simon & Garfunkel" stays whole).
- The option list now scrolls: eleven rows do not fit a phone and the last row (Gigs) sat under
  the navigation bar with no way to reach it.

**Remixes dialog: `pending` is not "no remixes"**

- The bridge answers `{pending: true, items: []}` while it fans its seven sources out in the
  background. The dialog printed "No remix variants found" on that answer, which is what the owner
  saw for "Man On The Run". It now says it is still searching, re-asks every 4 s for up to 100 s,
  and only then shows an honest "still searching in the background" line.
- The dialog title carries a **reload glyph** that forces a fresh fan-out (`GET /remixes?refresh=1`).
  That needs the bridge to honour `refresh=1` too: `/remixes` then answers with a synchronous
  seven-source fan-out instead of the stored answer (`remixes(force=True)` skips the
  musicdb/stored path).
- The search artist is now the track's first artist as well: the dialog was sending the full
  credit line ("Armin van Buuren • Avalan"), which matched nothing on the bridge and was the
  other reason a track with eight remixes answered "none".

## ndlb.61 — 2026-12-22

`4.34.0-ndlb.61` · 48 ndlb unit tests · source delta `ndlb-tempus.patch`.

**The `ndlb` row on the Settings page looks like every other row**

- It was a bare `<Preference>`: no chevron, a thinner row, no divider, brighter text. It is now a
  childless `ClickablePreferenceCategory` (the same shape the `lan_playback` row uses), so it has
  the chevron on the left, the same row height and the same divider, and it keeps the chevron
  when the Settings search filters the list.
- Tapping it still opens *Music requests & Discover*.

**Settings → Local state → Clear fetched markers**

- The phone keeps a local set of tracks it fetched (`ndlb_fetched` prefs, the key a landed fetch
  marks before the bridge catches up). Nothing ever cleared it, so a file removed by hand left its
  row reading Play. The row now shows how many tracks are marked and wipes them after a confirm;
  rows fall back to the bridge's own `owned` state.

## ndlb.60 — 2026-12-22

`4.34.0-ndlb.60` · 48 ndlb unit tests · source delta `ndlb-tempus.patch`.

**A fetch's state is no longer a view's private business**

- A single-song fetch used to live on the row's own action view (the download icon turned into
  "…"): leave the chart and come back and the row offered the plain download icon again while the
  lane was still working, and the poll that finally landed painted a row nobody could see.
- The in-flight state now lives in ONE process-wide registry (`NdlbFetches`), keyed like the
  fetched prefs, with one POST and one poll loop shared by the Discover rows, the artist page's
  top songs and the Remixes dialog. A row rebuilt by a re-render, or another screen showing the
  same track, draws the live state instead of a fresh button.
- The row shows the lane's own status word beside the download icon — **Queued…**, **Searching…**,
  **Downloading…** — through one renderer (`NdlbActions.fetching`), so every screen reads the same.
- Tapping a track that is already in flight joins the running job instead of POSTing again; when
  the job lands the row flips to the golden Play button wherever it is visible and the fetched
  prefs are marked once, in the registry (the landed / failed / slow notice goes to the screen that
  is alive).

## ndlb.52 — 2026-12-21

`4.34.0-ndlb.52` · 48 ndlb unit tests · APK on the `ndlb.52` release · source delta
`ndlb-tempus.patch` (35 files, +8,417 / -1 vs v4.34.0).

**Downloads — four sub-tabs**

- The Downloads tab now has four sub-tabs: **Bridge** (tracks fetched for you), **Tracks** (the
  newest library additions, track name + artist · album), **Albums** (the newest library albums
  as a cover grid) and **DJ sets** (the library's DJ sets as a cover grid).
- Tapping an album icon opens the album's own library page; tapping a DJ set opens its album page
  too. The Tracks tab keeps the golden play button per row.

**Library cover art**

- Library cover ids (`al-…`) are not URLs: they now go through the app's cover-art provider, so
  library rows show real artwork. The stray note glyph in front of some DJ-set rows was the song
  placeholder a failed Glide load left behind; it is gone.

**Discover — Gigs & Festivals**

- The Discover landing has a **Gigs & Festivals** rail again (next five events near the chosen
  location, "See all" opens the tab).
- **Gigs locations** in the app settings: add a location from the city list, pick one of several,
  remove one. The picked location is sent as `loc=` on every gigs query, so distances and the
  "nearby" filter follow that place instead of only the service's configured home. The Gigs tab
  shows the locations as chips.

**DJ Sets page**

- Library stats line ("47 sets · 104.0 hours · 13 artists"), a **Set of the day** row, sort chips
  (Newest / Longest / A–Z / Artist) and category chips (All / Radio shows / Live sets / Other)
  beside the existing filter box.

**Settings**

- The fork's settings entry is a bare **ndlb** row at the bottom of Settings.
- **Weekly shows** dialog: lists the tracked shows, tap one to drop it (built-in shows are hidden
  on the bridge), tap a dropped show to follow it again, "Add show" follows a new one
  (`POST /follow`). Works with the bridge's `hidden` list from `GET /shows`.

**Fixes**

- The Downloads tab's bridge reads are no longer page-scoped: a page change elsewhere in the app
  used to cancel the in-flight `/recent` and `/dj-sets` calls and the tab came up empty.

## ndlb.51 — 2026-12-21

`4.34.0-ndlb.51` · 48 ndlb unit tests · APK on the `ndlb.51` release · source delta
`ndlb-tempus.patch` (35 files, +7,565 / -1 vs v4.34.0).

**Hardening of the ndlb.48-50 changes after an independent audit**

- A 30-second preview is now one audio app-wide: starting a preview on one screen stops the preview
  sounding on another (charts, artist page's Top songs, the Remixes dialog).
- Starting playback anywhere silences a sounding preview, and a preview fetch that is still in
  flight when playback starts is cancelled instead of pausing the playback afterwards.
- A preview fetch cancelled because the page moved on no longer falls back to an expired link.
- Remix admission is a unit-tested pure rule: the search sends the primary artist credit,
  the filter checks the full credit line and wants a word boundary after the base title.
- The Remixes dialog's fetch poll shows a glyph-only progress state, toasts when the fetch is slow,
  stops when the dialog closes, and records the landed variant under the row's own artist/title.
- The fork's settings screen no longer writes a default DJ-set source just by being opened.
- Downloads skips empty rows before its row cap; "play by id" retries the name search like the
  other play paths do.

## ndlb.50 — 2026-12-21

`4.34.0-ndlb.50` · 47 ndlb unit tests.

Audit fixes for ndlb.48/.49: one preview owner app-wide, app playback silences previews on every
path, cancelled preview reads abort, the remix admission rule became a tested helper, dialog poll
clean-ups, settings lifecycle fixes, two dead strings removed, Downloads cap/credits fixes.

## ndlb.49 — 2026-12-21

`4.34.0-ndlb.49` · 43 ndlb unit tests.

- The Remixes dialog now searches with the primary artist credit only. Navidrome writes
  multi-artist lines as `Artist; Featured`, and that whole string matched no remix rows at all.

## ndlb.48 — 2026-12-21

`4.34.0-ndlb.48` · 43 ndlb unit tests.

- **Downloads → "Latest tracks" shows track names** instead of only album titles: it renders the
  bridge's `GET /recent` `tracks[]` rows (song title, `artist, album`, play button), falling back
  to the album list when a bridge sends no tracks.
- **Row actions are one shared glyph set** (golden play button when owned/fetched, small grey
  download icon for a fetch, grey play/pause for the 30-second preview) used by every row site.
- **Discover preview is a grey play glyph** with no "Preview"/"Stop" text, on charts, search
  results, top songs, artist-page top songs and remix rows.
- **Remixes dialog**: grey download icon instead of "Fetch", golden play button for variants already
  in the library (and it plays them), a grey preview toggle per row, and the fetch polls to a
  terminal state.
- **Own settings page** in the app: Settings → *Music requests & Discover* (bridge URL and token,
  gigs service URL, default DJ-set source, rows per engine, mixed-bag engines, Test connection).

## ndlb.47 — 2026-12-20

First public cut of the fork (branch `ndlb`, upstream tag v4.34.0, 46 commits / 26 files). Adds the
ndlb tabs to Tempus (Discover, Top Lists, DJ Sets, Gigs & Festivals), the Remixes dialog, the
track fetch flow and the artist-page missing-albums section. 35 unit tests.
