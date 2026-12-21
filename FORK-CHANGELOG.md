# Fork changelog — tempus-ndlb

Fork builds add the `-ndlb.N` suffix to the upstream `versionName` (`4.34.0-ndlb.51` = upstream
v4.34.0 + fork build 51). `versionCode` stays upstream's. This file lists the fork's own changes;
upstream's `CHANGELOG.md` is left exactly as upstream ships it.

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
