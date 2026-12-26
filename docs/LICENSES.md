# Licences

HardVPN is published by KAZEMIOM ENTERPRISES INC. It is a modified version of [v2rayNG](https://github.com/2dust/v2rayNG), changed since
November 2026, and is distributed under the GNU GPL version 3 (`LICENSE`). This file is
documentation, not legal advice.

The notices shown in the app (About > Open-source licenses) are the files in
`V2rayNG/app/src/main/assets/licenses`; `index.json` lists the components and the texts of each.
More detail: `AMNEZIAWG_LICENSES.md`, `OPENVPN_LICENSES.md`.

## What every published build needs

1. The complete source of that exact version, public, with all submodules. Tag the commit each
   release is built from (for example `v2.4.0`) before publishing. **The app has no source link
   yet.** Before anyone outside the project gets the app, publish the source page and link it on
   the About page.
2. `index.json` and its texts matching what the APK contains (see below).
3. The About page notices: copyright, "modified version of v2rayNG", GPLv3, no warranty.
4. No closed-source library. Every library in the current release build is open source. AdMob
   (`play-services-ads`) and Play Billing (`billing`) are published under the Android SDK licence,
   which is not GPL-compatible, so adding either needs a legal decision first.

## Updating the notices

- Go modules inside `libgojni.so` and `libwg-go.so`: `go version -m <file>` lists the exact
  versions. Update `xray_go_modules_NOTICE.txt` and `amneziawg_go_NOTICE.txt` from the licence
  files of those versions whenever Xray or AmneziaWG is upgraded.
- Android libraries: `./gradlew :app:licensePlaystoreReleaseReport` writes a report to
  `app/build/reports/licenses`. A new library needs an entry in `index.json`.
- `geoip.dat` contains GeoLite2 data; its MaxMind attribution must stay visible.
