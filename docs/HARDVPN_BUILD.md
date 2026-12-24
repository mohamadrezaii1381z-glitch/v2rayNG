# HardVPN — Build & Upstream Alignment Notes

HardVPN is a UI/product layer on top of the official 2dust/v2rayNG engine.
The VPN engine, Android VpnService, TUN handling, packet forwarding, DNS and
traffic statistics are **not** reimplemented; they are the upstream code.

## Upstream alignment audit (2026-11)

Compared against upstream `2dust/v2rayNG` master:

| Area | Result |
|---|---|
| `service/CoreVpnService.kt` | Identical to upstream — TUN creation, HEV tun2socks, lifecycle unchanged |
| `service/TProxyService.kt` | Identical to upstream — JNI `System.loadLibrary("hev-socks5-tunnel")`, `-DPKGNAME=com/v2ray/ang/service` |
| `core/LauncherManager.kt` | Identical to upstream |
| `core/CoreServiceManager.kt` | Upstream code + one additive HardVPN block: monotonic session traffic totals, `MSG_QUERY_TRAFFIC`/`MSG_TRAFFIC_RESULT`, session-start timestamp. No lifecycle or routing behavior changed |
| `AppConfig.kt` | Upstream constants + HardVPN message/cache constants only |
| HardVPN additions | `ui/hardvpn/**` (UI + thin coordinator), launcher activity, app name, native packaging guard |

The HardVPN connection coordinator is only an orchestration layer: it
serializes connect/disconnect requests from Home / ExploreVPN
and then calls the official `LauncherManager`/`CoreVpnService`. There is one
Android VPN connection at a time, owned by the official service.

## Native libraries

Two distinct artifacts are built from the pinned `hev-socks5-tunnel`
submodule by `compile-hevtun.sh`:

- `libhev-socks5-tunnel.so` — JNI library loaded in-process by `TProxyService`
- `libhevsockstun.so` — standalone executable for the upstream root run mode

Both are gitignored build outputs. They are staged into `libs/<abi>/`
(CI cache) and `V2rayNG/app/libs/<abi>/` (what Gradle packages, see
`jniLibs.srcDirs("libs")`). Gradle's `verifyHevJniLibs` task fails APK
packaging if `libhev-socks5-tunnel.so` is missing for a packaged ABI — never
disable it; a missing library crashes Connect at runtime with
`UnsatisfiedLinkError`.

Supported ABIs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
Redmi Note 12 (Snapdragon 685 / Dimensity 1080 variants) is **arm64-v8a**.

## Windows (Git Bash / MSYS2 UCRT64) build prerequisites

1. JDK 21 (Temurin) and the Android SDK with NDK `30.0.16248370`.
2. `git submodule update --init` (HEV + AndroidLibXrayLite sources).
3. On Windows the script launches the official `ndk-build.cmd` through
   PowerShell (`powershell.exe -NoProfile -Command "& '...ndk-build.cmd' ...; exit $LASTEXITCODE"`),
   which runs it non-interactively through the Windows command interpreter
   and propagates the native exit code. `ndk-build.cmd` sets up its own
   compatible make internally — do **not** run the Unix `build/ndk-build`
   script with the NDK's Windows `make.exe` (it fails with "You are using a
   non-Cygwin compatible Make program"), and no external make or Cygwin/MSYS2
   installation is required. (GNU make is only needed on the Linux/macOS
   Unix-script path.)
4. Export the NDK path (Windows or POSIX form both work):
   `export NDK_HOME="C:\Users\<you>\AppData\Local\Android\Sdk\ndk\30.0.16248370"`
5. `bash compile-hevtun.sh` — detects `build/ndk-build` (or the `.cmd`
   wrappers), builds all ABIs and stages the outputs automatically.
   Developer Mode is **not** required: on Windows the script stages a
   cleaned copy of the HEV sources into the temp build tree — submodule
   `.git` gitfiles (whose relative `gitdir:` pointers are invalid outside
   the checkout) are excluded, and headers that Git checked out as plain
   text symlink placeholders (e.g. `hev-object-atomic.h` containing only
   `../src/lib/object/hev-object-atomic.h`) are replaced with the real
   target file contents taken from the Git index (mode `120000`). The
   upstream checkout is never modified.
6. Build the app from `V2rayNG/` (e.g. `./gradlew assembleFdroidDebug`).

Linux/macOS: same steps; `ndk-build` is detected in `build/` as before and
CI (`.github/workflows/build.yml`, ubuntu + NDK 30) is unchanged.

## Fresh clone / Android Studio setup

No manual native-library copying is needed:

- `libv2ray.aar` (Xray core): the `downloadLibv2ray` Gradle task in
  `V2rayNG/app/build.gradle.kts` automatically downloads the official
  AndroidLibXrayLite release AAR — pinned to **v26.11.9**, the tag of the
  `AndroidLibXrayLite` submodule — into `V2rayNG/app/libs/libv2ray.aar` on
  the first sync/build, exactly like the official v2rayNG workflow's
  "Download libv2ray" step. If the submodule is ever bumped, update the
  `libv2rayVersion` pin to the new submodule tag. An internet connection is
  needed for that one first download; afterwards the file is reused. In CI
  the workflow step downloads it first and the Gradle task skips itself.
- HEV libraries: the `buildHevJniLibs` Gradle task runs
  `bash compile-hevtun.sh` automatically on the first build when the staged
  libraries are missing (on Windows it locates Git Bash itself and passes
  the SDK's NDK as `NDK_HOME`); existing staged libraries are reused.
  Prerequisites: the `hev-socks5-tunnel` submodule, an installed Android
  NDK, and on Windows Git for Windows. Running the script manually is still
  possible but no longer required.
- AmneziaWG tunnel AAR: built automatically by the `buildAwgTunnelAar`
  Gradle task from the pinned submodule on first sync/build. **No Go
  installation is needed**: the submodule's own `libwg-go` Makefile
  downloads its pinned Go toolchain into the Gradle cache and builds
  amneziawg-go with it (internet needed for that one-time download).
  Prerequisites: the submodule checkout plus Android SDK platform 36 and
  NDK 26.1.10909125 (AGP can auto-download them when SDK licenses are
  accepted). A missing or partially installed pinned NDK is repaired
  automatically: the build runs the SDK's own
  `sdkmanager "ndk;26.1.10909125"` — bootstrapping the Android SDK
  Command-line Tools first when the SDK lacks them — and verifies the
  installed tools on disk before continuing; NDK `30.0.16248370` is never
  silently substituted, and SDK licenses are never accepted on your behalf
  (accept them in Android Studio if prompted). On Windows also Git for
  Windows, because the pinned submodule
  ships only the Unix `gradlew` script (no `gradlew.bat`), which Gradle
  runs through Git Bash. `verifyAwgTunnelAar` additionally guards packaging and depends
  on the generation task, so verification never runs before generation.
  Building manually as described below is still possible but not required.

- OpenVPN engine: the `:openvpn` module (`V2rayNG/openvpn`) compiles the OpenVPN 3
  core from the pinned submodules under `V2rayNG/openvpn/third_party` with CMake as
  part of the normal build. Prerequisites: those submodules
  (`git submodule update --init --recursive`), CMake 3.22.1 and NDK 26.1.10909125,
  which AGP downloads when the SDK licenses are accepted. The result is
  `lib/<abi>/libhardvpn_openvpn.so`. Licenses: `docs/OPENVPN_LICENSES.md`.

So: clone (with submodules), open `V2rayNG/` in Android Studio, sync, build.

## Verification status

Native and APK builds require a machine with JDK/Android SDK/NDK. Until a
build has actually run and the APK inspected for
`lib/arm64-v8a/libhev-socks5-tunnel.so`, treat connectivity as **not
device-verified**; final confirmation is a real connection on the Redmi
Note 12.

## AmneziaWG (WireGuard section) engine

The WireGuard tab runs the genuine AmneziaWG engine, not a reimplementation:

- Source: the official `amnezia-vpn/amneziawg-android` repository, included as
  the `amneziawg-android` git submodule pinned at tag `v3.1.20260814`
  (commit `5c16489e2cd9ed3a0a7a27c7445bba5238132f86`), with its nested
  submodules (incl. `tunnel/tools/libwg-go`, i.e. amneziawg-go). Fetch with
  `git submodule update --init --recursive`.
- Build the tunnel library once (requires JDK 17-23, Android SDK platform 36
  and NDK `26.1.10909125` — the versions the upstream project itself pins;
  its Go toolchain is downloaded automatically by the submodule's own
  `libwg-go` Makefile, no Go installation is required). The nested
  submodule build uses Gradle 8.13, which cannot run on JDK 24+ (per
  Gradle's compatibility matrix, running on Java 24 arrived in Gradle 8.14
  and on Java 25 in Gradle 9.1.0); the `buildAwgTunnelAar` Gradle task
  therefore runs it with a JDK 17-23 home — an explicit `AWG_JAVA_HOME`
  Gradle property or environment variable wins first, otherwise this
  daemon's JVM when it is JDK 17-23, then the Android Studio JBR
  (default and JetBrains Toolbox installs), `JAVA_HOME`, and common JDK
  locations — and pins the nested daemon to it with
  `-Dorg.gradle.java.home` so a `gradle.properties` override cannot put
  an incompatible JDK back. If discovery finds nothing (for example a
  fresh Windows clone where Android Studio sits in a custom path), a
  pinned Eclipse Temurin 21 (`jdk-21.0.13.1+2`) is downloaded from the
  official adoptium/temurin21-binaries release, verified against its
  published SHA-256, unpacked under the gitignored `.gradle/hardvpn/jdks/`
  directory, and reused by later builds — the main Gradle daemon's JVM is
  never changed:

  ```bash
  cd amneziawg-android
  ./gradlew :tunnel:assembleRelease
  cp tunnel/build/outputs/aar/tunnel-release.aar ../V2rayNG/app/libs/amneziawg-tunnel.aar
  ```

  The AAR is consumed through the existing `implementation(fileTree(dir=libs))`
  mechanism, exactly like `libv2ray.aar`; Gradle's `verifyAwgTunnelAar` task
  fails packaging with the remediation above when it is missing. In CI
  (`.github/workflows/build.yml`) this AAR build runs automatically before the
  APK build. Never substitute a downloaded or hand-written tunnel binary.
- App-side integration is `ui/hardvpn/data/WireGuardEngine.kt` (thin wrapper
  over `org.amnezia.awg.backend.GoBackend` / `Config.parse`) plus the
  WireGuard section UI. Pasted configurations are validated by the genuine
  AmneziaWG parser and stored **encrypted at rest**: AES-256/GCM ciphertext
  (`files/wireguard/<id>.conf.enc`) under a non-exportable Android
  Keystore key, so private keys never sit in plaintext files, preferences,
  logs or UI state. Plaintext files written by the first WireGuard build
  are migrated to encrypted storage on first load and then deleted.
  License obligations for the AmneziaWG stack are documented in
  `docs/AMNEZIAWG_LICENSES.md`.
- Ownership: Android allows one VPN tunnel at a time. Connecting WireGuard
  first fully stops a running Xray (Home/Explore/Manual) connection through
  the existing coordinator, and vice versa. WARP auto-generation is deferred
  until manual connection is verified on a device.
