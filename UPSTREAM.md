# UPSTREAM — the pinned Tempus base

| what | value |
|---|---|
| repo | https://github.com/eddyizm/tempus |
| license | GPL-3.0 |
| pinned tag | **v4.34.0** (`a173e4b5`, 2026-12-09 21:19:46 -0800) |
| clone | `/home/pasip/work/music-lane/tempus-ndlb/tempus` |
| required flavor | `tempus` (the only one with Android Auto + Cast; ADR-8) |

Upstream ships often (v4.34.0 on 2026-12-10, commits the same week). `git pull` before anything else
and re-run `scripts/build.sh`; if the tree still builds, rebase our branch on the new tag.

## Our branch

- `ndlb` — our work. New code goes in its own package
  `app/src/main/java/com/eddyizm/tempus/ndlb/`; edits to upstream files are limited to the artist
  page, the artist view model, the settings screen, the manifest and strings (ADR-5).
- `main` / the tag stay pristine: the diff against the tag is exported with

  ```bash
  git diff v4.34.0..ndlb > ../ndlb-tempus.patch
  ```

  which is the artifact `README.md` names as `ndlb-tempus.patch`.

## Rebase check after an upstream release

1. `git fetch --tags origin`
2. `git log --oneline v4.34.0..origin/main` — see what moved
3. `git rebase <newtag> ndlb` — conflicts are expected only in the 5 files ADR-5 allows us to touch
4. `scripts/build.sh` then install and re-do the phase 3 gate on the phone

## Build facts measured on this box (2026-12-18)

- JDK 21 (`/usr/lib/jvm/java-21-openjdk-amd64`), Gradle 9.8.0 via wrapper, AGP 9.2.1.
- SDK at `/home/pasip/work/android-sdk` (NOT `~/Android/Sdk`; the home-top-guard forbids new top-level
  entries in `$HOME`). `scripts/env.sh` exports `ANDROID_HOME`/`JAVA_HOME`/`PATH`.
- `platforms;android-37.0` + `build-tools;36.1.0` + `platform-tools` (adb 1.0.41 / 37.0.3).
- `./gradlew assembleTempusDebug` -> **BUILD SUCCESSFUL in 1m 32s** from a cold clone (Gradle 9.8.0
  and all dependencies downloaded in that window).
- APK: `app/build/outputs/apk/tempus/debug/app-tempus-debug.apk`, 30,935,543 B,
  applicationId `com.eddyizm.tempus.debug`, versionCode 55, versionName `4.34.0`,
  compileSdk 37 / minSdk 24 / targetSdk 37, signed with the AGP debug keystore.
  Verified in the built manifest: `com.google.android.gms.car.application` and the
  `androidx.media3.cast.DefaultCastOptionsProvider` entries are present (the `tempus` flavor is
  really what got built).
