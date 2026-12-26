# HardVPN Architecture

> **Status:** Permanent architecture record. This document describes the
> architecture and implementation actually present in this repository at the
> time of writing (branch state including PR #16). It is based on static
> inspection of the source tree, Gradle configuration, manifests, pinned
> submodules and Git history. It does not claim build, test or on-device
> verification that has not been performed.

---

## 1. Fundamental architecture

HardVPN is the original application, built on the v2rayNG codebase
(applicationId `net.hardvpn.app`, code package `com.v2ray.ang`, see `V2rayNG/app/build.gradle.kts`), with its
existing architecture, functionality and Xray-based connection system.

WireGuard is **an additional, separate feature** added to that application.
It is not a replacement for, redesign of, or modification to the original
HardVPN/Xray engine.

The governing decisions are:

- The original HardVPN architecture is preserved.
- The original Xray/v2rayNG engine and its connection lifecycle are
  preserved. They must not be replaced, redesigned, rewritten or
  unnecessarily modified.
- WireGuard uses the **genuine AmneziaWG engine** from the pinned official
  `amnezia-vpn/amneziawg-android` source (see §6). It is not a simulation,
  not a protocol reimplementation, and not a mode of the Xray core.
- WireGuard-specific implementation stays separate from the original Xray
  implementation. Shared components are used only where genuinely necessary
  — concretely: the single Android VPN slot, the shared connection-phase UI
  state, the VPN-permission handshake pattern in the launcher activity, and
  the connection coordinator that arbitrates the VPN slot (§5).
- The Xray path and the WireGuard path have different engines, different
  configuration stores, different profile types and different connection
  lifecycles. They meet only at the arbitration points listed above.

### Repository layout (relevant parts)

| Path | Role |
|---|---|
| `V2rayNG/app/src/main/java/com/v2ray/ang/` | Application code (upstream v2rayNG + HardVPN additions). |
| `.../ui/hardvpn/` | The HardVPN Compose UI layer (all destinations, including WireGuard). |
| `.../ui/hardvpn/data/` | HardVPN data/engine boundary layer. |
| `.../ui/main/`, `.../ui/server/`, `.../ui/subscription/`, … | Upstream v2rayNG UI, retained. |
| `.../service/`, `.../core/`, `.../handler/` | Upstream v2rayNG daemon/engine layer (§3). |
| `V2rayNG/app/libs/` | Flat-file AARs consumed via `fileTree`: `libv2ray.aar`, `amneziawg-tunnel.aar` (both provisioned, §6). |
| `AndroidLibXrayLite/` | Pinned submodule; source of the Xray core AAR. |
| `hev-socks5-tunnel/` | Pinned submodule; tun2socks used by the Xray VPN service. |
| `amneziawg-android/` | Pinned submodule; genuine AmneziaWG tunnel library source. |
| `docs/HARDVPN_BUILD.md` (repository root) | Build/provisioning instructions. |
| `docs/AMNEZIAWG_LICENSES.md` (repository root) | AmneziaWG licensing/attribution. |

---

## 2. Original HardVPN (pre-WireGuard architecture)

The HardVPN layer was introduced in commit `f1850f1` ("Add HardVPN
implementation") and substantially structured in `8028f63`, both before
WireGuard existed (added later in `935cacf`). WireGuard did not redesign it.

### 2.1 Application structure and navigation

- `AngApplication` (`com.v2ray.ang.AngApplication`) is the `Application`
  class, as upstream.
- `ui/hardvpn/HardVpnActivity.kt` is the launcher activity
  (`MAIN`/`LAUNCHER`, `singleTask`, declared in `AndroidManifest.xml`). The
  upstream `ui.main.MainActivity` still exists and remains reachable through
  its quick-settings-tile preferences intent; it was not deleted.
- `ui/hardvpn/HardVpnApp.kt` is the root composable. Navigation is a
  bottom bar over `HardVpnDestination` (`ui/hardvpn/HardVpnModel.kt`):
  **Home**, **ExploreVpn**, **WireGuard**, **ImportConfig**. Premium is
  deliberately *not* a destination; it is a full-screen overlay reached from
  Home (`PremiumScreen.kt`), as are the server picker (`ServerPickerScreen.kt`)
  and the per-domain source managers.
- `HardVpnActivity` owns the Android-specific concerns the Compose UI must
  not know about: the `VpnService.prepare()` permission handshake
  (activity-result launchers), clipboard import, and launching the upstream
  per-protocol profile editors (`ui/server/ServerVlessActivity`,
  `ServerVmessActivity`, `ServerTrojanActivity`, `ServerShadowsocksActivity`,
  `ServerSocksActivity`, `ServerHttpActivity`, `ServerHysteria2Activity`,
  `ServerMasqueActivity`, `ServerProxyChainActivity`, `ServerCustomConfigActivity`,
  `ServerGroupActivity`, and `ServerWireguardActivity` — the latter is
  Xray's *own* WireGuard outbound editor, part of the original engine, and
  is unrelated to the AmneziaWG feature).

### 2.2 Screens (original destinations)

| File | Destination / role |
|---|---|
| `ui/hardvpn/HomeScreen.kt` | Home: connection control, status, session traffic (§3.4). |
| `ui/hardvpn/ExploreVpnScreen.kt` | ExploreVPN domain server list. |
| `ui/hardvpn/ServerPickerScreen.kt` | Server selection overlay per domain. |
| `ui/hardvpn/ImportConfigScreen.kt` | Manual import (paste/clipboard) and manual profile creation via the upstream editors. |
| `ui/hardvpn/PremiumScreen.kt` | Premium/sponsors overlay (presentation only; no payment or entitlement backend exists in the app). |
| `ui/hardvpn/HardVpnComponents.kt`, `HardVpnDesign.kt`, `HardVpnIcons.kt`, `HardVpnConnection.kt` | Shared widgets, theme, icons, connection visuals. |

### 2.3 ViewModel and state management

- `ui/hardvpn/HardVpnViewModel.kt` (`HardVpnViewModel`, an
  `AndroidViewModel`) is the single ViewModel for all HardVPN destinations.
  It exposes one immutable UI state (`HardVpnUiState` in the same file) via
  a state flow, including `phase: ConnectionPhase`, per-domain selections,
  traffic/session fields, banner/error state and the `wireGuard` sub-state.
- `ConnectionPhase` (`HardVpnModel.kt`) is
  `Disconnected / Connecting / Connected / Disconnecting / Error`. For the
  Xray path every value is driven by daemon broadcasts (§3.3); the UI never
  invents a connected state.
- `collectEngineEvents()` consumes `HardVpnEngine.engineEvents`; handlers
  `onEngineRunning()`, `onEngineStarted()`, `onEngineStopped()`,
  `onEngineFailure()` map daemon events onto `ConnectionPhase`. Engine error
  text is sanitized by `sanitizeEngineMessage()` before display.
- `HardVpnConnectionCoordinator` (`data/HardVpnConnectionCoordinator.kt`)
  serializes connection transitions across all sections: a monotonic
  operation id (`nextOperation()`/`isCurrent()`) invalidates stale
  callbacks, and `activeOwner`/`pendingOwner` record which section owns the
  connection (`ConnectionOwner.None/Home/Explore/Manual/WireGuard`).

### 2.4 Data models

`ui/hardvpn/HardVpnModel.kt` defines the UI-facing model types:
`HardVpnDestination`, `ConfigDomain`, `ConnectionPhase`, `SafeServer`,
`SourceUi`, `DomainSnapshot`, `RefreshReport`, `ManualImportResult`, and the
WireGuard types `WireGuardUiState`/`WgProfileUi` (§4.2).

`SafeServer` and `SourceUi` are deliberate **safe projections**: they carry
a display name, location, country code, ping and opaque upstream GUIDs —
never a server address, port, protocol credential or subscription URL.
Screens therefore cannot leak credentials by rendering, by dialogs or by
accessibility labels.

### 2.5 Repository, configuration domains and persistence

- `data/HardVpnRepository.kt` (`HardVpnRepository`) is the data boundary for
  the HardVPN layer, built on the upstream MMKV store (`handler/MmkvManager`).
- Three independent **configuration domains** exist (`ConfigDomain`):
  `Home` (`"home"`), `Explore` (`"explore"`) and `Manual` (`"manual"`).
  Each domain owns its own subscription sources, server list, selection and
  auto-select flag, stored under HardVPN-namespaced MMKV keys
  (`sources_<storageTag>`, per-domain selection keys, per-source failure
  flags). Domains share nothing except the Android VPN service.
- Servers themselves remain **upstream v2rayNG profiles** identified by
  GUID; the repository only projects them to `SafeServer`
  (`toSafeServer(...)`). Subscription refresh (`refresh(...)`,
  `refreshSource(...)`) delegates to the upstream subscription machinery; a
  failed source refresh is recorded honestly per source
  (`failedLastRefresh`) and never discards previously imported profiles.
- Manual import (`importManualText(...)`) turns pasted/clipboard text into
  upstream profiles in the Manual domain. Rename/delete operate on upstream
  GUIDs with manual-bucket guards (`isManualProfile(...)`,
  `removeManualProfile(...)`, `renameManualProfile(...)`).
- The repository also holds the WireGuard profile metadata (§4.2), in its
  own MMKV key namespace, fully separate from the domain data above.

### 2.6 Subscription and server management

Covered by §2.5 plus the per-domain source-manager overlays in
`HardVpnApp.kt` (add/rename/remove source → `addSource`, `renameSource`,
`removeSource` in the ViewModel → repository), server selection
(`selectServer`, `setAutoSelect`, `resolveAutoServer` — fastest measured
server via `fastestMeasured(...)` when auto-select is on), and bounded real
ping batches (`pingDomain`, `pingManualServers`, `pingSingle`) executed by
the upstream test service (§3.4).

---

## 3. Original Xray/v2rayNG engine

Everything in this section is upstream v2rayNG code unless explicitly
marked HardVPN-specific. WireGuard changed none of it (see §5.3).

### 3.1 Components

| File | Role |
|---|---|
| `service/CoreVpnService.kt` | `VpnService` implementation (`CoreVpnService : VpnService(), ServiceControl`); builds the TUN interface and runs tun2socks. |
| `service/CoreProxyOnlyService.kt`, `service/CoreRootService.kt`, `service/CoreTestService.kt`, `service/SubscriptionUpdateService.kt`, `service/QSTileService.kt` | Upstream proxy-only/root/test/subscription/tile services. |
| `core/CoreServiceManager.kt` | Daemon controller: owns the `CoreController`, starts/stops the core loop, broadcasts state, answers traffic queries. |
| `core/CoreNativeManager.kt` | Thread-safe wrapper over `libv2ray.Libv2ray` (`initCoreEnv`, `newCoreController`, `measureOutboundDelay`, `checkVersionX`, …). |
| `core/CoreConfigManager.kt`, `core/CoreConfigContextBuilder.kt`, `core/CoreOutboundBuilder.kt` | Turn the selected upstream profile into the Xray JSON configuration. |
| `core/LauncherManager.kt` | Starts/stops/restarts the correct service for the current mode (VPN / proxy-only / root). |
| `handler/SettingsManager.kt`, `handler/MmkvManager.kt`, `handler/AngConfigManager.kt`, `handler/SubscriptionUpdater.kt`, … | Upstream settings, storage, profile and subscription handling. |

### 3.2 Connection lifecycle

1. The user (or auto-select) chooses a profile; the GUID is the engine
   selection (`MmkvManager.getSelectServer()`).
2. `HardVpnViewModel.prepareConnection(domain)` guards against concurrent
   operations, stops any running connection with daemon confirmation
   (`stopEngineAndAwait()`), and returns readiness.
3. `HardVpnActivity` runs the `VpnService.prepare()` permission handshake;
   on grant it calls `viewModel.startEngine()`.
4. `data/HardVpnEngine.kt` (`HardVpnEngine.start()`) first calls
   `prepareGeoAssets()` — upstream `SettingsManager.initAssets(...)`
   installing `geosite.dat`/`geoip.dat` from the APK (HardVPN-specific call,
   upstream mechanism; needed because the HardVPN launcher can bypass
   upstream `MainViewModel.initialize`) — then
   `LauncherManager.startService(app)`.
5. `CoreVpnService.onStartCommand` → `setupVpnService()` (TUN address,
   routes, DNS, per-app rules per settings) → `CoreServiceManager.startCoreLoop(mInterface)`
   → `coreController.startLoop(configJson, tunFd)`. In VPN mode the TUN is
   bridged to Xray's SOCKS inbound by the hev-socks5-tunnel tun2socks
   component (`runTun2socks()` in `CoreVpnService`).
6. Termination: `HardVpnEngine.stop()` → `LauncherManager.stopService(app)`
   → `stopLoop()`, TUN close in `stopAllService()`/`onDestroy`;
   `CoreVpnService.onRevoke()` stops everything when the system revokes VPN
   permission. Restart uses upstream `LauncherManager.restartService(app)`.

### 3.3 Connection state reporting

`CoreServiceManager` broadcasts daemon state
(`MSG_STATE_RUNNING / NOT_RUNNING / START_SUCCESS / START_FAILURE /
STOP_SUCCESS`) on `AppConfig.BROADCAST_ACTION_ACTIVITY`.
`HardVpnEngine` registers a `BroadcastReceiver` for exactly these messages
and re-emits them as `EngineEvent`s
(`Running / NotRunning / StartSuccess / StartFailure / StopSuccess /
Traffic / Ping…`). `coreController.isRunning` is the daemon's own truth
source. The HardVPN UI shows `Connected` only after the corresponding
daemon event — never from a tap, a timer, or a local flag.

One robustness detail lives in `HardVpnEngine.stringContentExtra(...)`:
the shared broadcast also carries non-String payloads for the upstream UI,
so the `content` extra is read type-safely instead of via `getStringExtra`
(which throws on device for those intents).

### 3.4 Traffic statistics and ping (Xray path only)

- `HardVpnEngine.requestTraffic()` sends `MSG_QUERY_TRAFFIC`;
  `CoreServiceManager` answers `MSG_TRAFFIC_RESULT` with the core's
  outbound session totals (the daemon-side totals message pair is the one
  HardVPN-originated daemon addition, from commit `f1850f1`). The ViewModel
  keeps a baseline (`resetTrafficBaseline()`, `onTrafficSample(...)`) and
  renders per-session deltas plus the session start timestamp
  (`CACHE_SESSION_STARTED_AT`).
- Ping: `HardVpnEngine.startPingBatch(...)` sends a `TestServiceMessage`
  (`MSG_MEASURE_CONFIG_START`) to upstream `CoreTestService`; progress,
  finish and cancel arrive as `MSG_MEASURE_CONFIG_NOTIFY / FINISH / CANCEL`
  and results persist in MMKV (`persistedPing(...)`).

> **Product decision (see also §4.7): these statistics belong to the Xray
> path. WireGuard has no equivalent and must not gain one.**

### 3.5 Error handling and reconnection

- Start failures arrive as `StartFailure(message)` with the daemon's own
  message (sanitized before display) and set `ConnectionPhase.Error` plus a
  user-visible banner. Nothing retries silently.
- There is no HardVPN-level auto-reconnect loop for either engine;
  reconnection is user-initiated, matching upstream behavior.
- A stop is only treated as complete after the daemon confirms it
  (`stopEngineAndAwait()`); an unconfirmed stop blocks any new start rather
  than risking a half-open handover (same principle as §5.2).

---

## 4. WireGuard feature (AmneziaWG)

Added in commit `935cacf` ("Replace DNS Gaming with WireGuard section on
genuine AmneziaWG engine") as the fourth destination, replacing the former
DNS Gaming tab at UI level only. All WireGuard-specific code lives in
`WireGuardScreen.kt`, the WireGuard sections of `HardVpnViewModel` /
`HardVpnRepository`, and `data/WireGuard*.kt`.

### 4.1 UI and navigation

- Destination `HardVpnDestination.WireGuard` ("WireGuard") in the bottom
  bar, rendered by `ui/hardvpn/WireGuardScreen.kt` (`WireGuardScreen(...)`),
  wired in `HardVpnApp.kt` with callbacks `onImport`, `onConnect`,
  `onDisconnect`, `onDeleteProfile`.
- The screen shows the profile list (name + peer count + Amnezia badge from
  `WgProfileUi` — never keys, endpoints or config text) and the import form:
  a profile-name field and a **multiline paste field** for the configuration
  text, with Connect/Disconnect/Delete actions per profile.

### 4.2 Independent state and profile management

- UI state: `WireGuardUiState` (`profiles: List<WgProfileUi>`,
  `activeProfileId`, `importing`) inside the shared `HardVpnUiState`;
  `WgProfileUi` (`id`, `name`, `peerCount`, `isAmnezia`) is the only
  WireGuard profile shape the UI ever receives.
- ViewModel API: `refreshWireGuard()`, `importWireGuardConfig(name, text)`,
  `deleteWireGuardProfile(id)` (refuses to delete the currently connected
  profile), `prepareWireGuardConnection(id)`, `startWireGuard()`,
  `disconnectWireGuard()`.
- Persistence (repository, §2.5): profile **metadata** lives in MMKV under
  the WireGuard key namespace (`wireGuardProfiles()` /
  `storeWireGuardProfiles(...)`); the configuration text lives only in the
  encrypted store (§4.4) keyed by profile id. `wireGuardConfigText(id)` is
  marked engine-use-only and is never exposed to screens.

### 4.3 Paste-only configuration import

- The **only** import method is pasting configuration text into the in-app
  multiline field. There is no file picker, no SAF/`OpenDocument`, no
  storage permission, and no file import anywhere in the WireGuard flow.
- Import pipeline (`importWireGuardConfig`):
  1. `WireGuardConfigSupport.summarize(text)` (`data/WireGuardConfigSupport.kt`)
     — a pure, Android-free structural pre-check (sections present,
     PrivateKey/PublicKey/Endpoint present, peer count, presence of the
     AmneziaWG keys `jc/jmin/jmax/s1/s2/h1/h2/h3/h4`). It is *not* the
     validator and reimplements no protocol logic.
  2. Genuine validation by the real engine parser (§4.5) on the IO
     dispatcher; a rejected configuration is not stored, and the user gets
     an error banner ("The AmneziaWG engine rejected this configuration").
  3. Only a configuration the genuine parser accepted is saved
     (`repository.saveWireGuardProfile(...)` → encrypted store).

### 4.4 Encrypted configuration storage

- `data/WireGuardCrypto.kt`: AES-256/GCM (`AES/GCM/NoPadding`, 128-bit
  authentication tag, random IV prepended to the ciphertext) via
  `WireGuardCrypto.encrypt/decrypt`. The key is generated and held by the
  Android Keystore (`AndroidKeystoreKeyProvider`, non-exportable).
- `data/WireGuardConfigStore.kt`: one encrypted file per profile
  (`<id>.conf.enc`) in `filesDir/wireguard`. If a legacy plaintext file is
  found it is migrated to ciphertext on load and the plaintext copy is
  deleted only after the encrypted write succeeds; failure leaves the
  plaintext untouched and retries on next load.
- Plaintext private keys are never written to MMKV, logs, UI state, error
  messages, clipboard or diagnostics. Logs mention only tunnel state
  (`WireGuardEngine` logs `"AmneziaWG tunnel state after connect: …"`).

### 4.5 Configuration parsing (genuine AmneziaWG parser)

- `data/WireGuardEngine.kt` is the single HardVPN ↔ AmneziaWG boundary.
  `parse(configText)` is a direct pass-through to
  `org.amnezia.awg.config.Config.parse(InputStream)` — the engine's own
  wg-quick parser, which understands the AmneziaWG obfuscation parameters
  (Jc/Jmin/Jmax, S1/S2 — and S3/S4 where upstream supports them — and
  H1–H4). No parameter is stripped or reinterpreted by HardVPN code; the
  raw text the user pasted is what is stored and later handed to the
  backend verbatim.

### 4.6 Backend initialization and tunnel lifecycle

- Backend: `org.amnezia.awg.backend.GoBackend` (`WireGuardEngine.backend`,
  created lazily with the application context). Its constructor loads the
  native `wg-go` library; the userspace AmneziaWG implementation
  (amneziawg-go) does the actual protocol work. There is no HardVPN
  protocol code.
- Tunnel: a single fixed `Tunnel` named `hardvpn`
  (`WireGuardEngine.TUNNEL_NAME`, satisfying `Tunnel.NAME_PATTERN`,
  max 15 chars). The `Tunnel.onStateChange` callback is intentionally not
  forwarded; state is always queried explicitly (§4.7).
- Connect (`connect(configText)`): `Config.parse` → `backend.setState(tunnel,
  Tunnel.State.UP, config)` → the **backend-reported** resulting state,
  mapped to the app-owned tri-state. Disconnect mirrors this with
  `Tunnel.State.DOWN` and a null config.
- Inside `GoBackend.setState(...)` (upstream AmneziaWG code), bringing the
  tunnel up checks `VpnService.prepare(context)`, starts the library's own
  `GoBackend$VpnService` (declared in the tunnel library manifest with
  `android.permission.BIND_VPN_SERVICE`, merged into the app manifest),
  builds addresses/routes/DNS from the `Config` via `VpnService.Builder`,
  establishes the TUN file descriptor, and hands it to amneziawg-go.

### 4.7 Connection, disconnection, state — and the traffic decision

- `startWireGuard()` runs `connect(...)` on `Dispatchers.IO` with an
  explicitly typed `Result<WireGuardEngine.TunnelState>`. The UI enters
  `ConnectionPhase.Connected` **only** when the backend reports `UP`. If
  the operation was superseded while connecting, the tunnel is torn back
  down so a late UP never survives invisibly.
- Disconnection is *verified*: `disconnectWireGuardAndVerify()` issues the
  backend disconnect and polls `state()` until the backend positively
  reports `DOWN` (bounded by `STOP_CONFIRM_TIMEOUT_MS` /
  `STOP_CONFIRM_POLL_MS`). UP or UNKNOWN at the deadline ⇒ `Error`, the
  profile stays marked active, and ownership is retained — the UI never
  claims "Disconnected" without backend confirmation.
- Tri-state (`WireGuardEngine.TunnelState`): `UP`, `DOWN`, `UNKNOWN`. A
  failed state query maps to `UNKNOWN`, never to `DOWN`
  (`resolveState(...)` in the companion object), because "could not ask"
  must never be treated as "the tunnel stopped" (§5.2).
- `lastHandshakeSeconds()` exposes the backend's real last-handshake age
  (`Backend.getLastHandshake`) solely to describe an already-UP tunnel.
- **WireGuard does not need traffic statistics in its UI.** This is an
  intentional product decision, not an unfinished feature: no
  download/upload counters, traffic monitoring, statistics cards or
  traffic-statistics features are to be added for WireGuard. (AmneziaWG's
  `Backend` statistics API is deliberately unused.) The existing Xray
  traffic statistics (§3.4) are unchanged and remain Xray-only.

### 4.8 VPN permission handling

`HardVpnActivity` has a dedicated activity-result launcher for the
WireGuard permission handshake: on grant it calls
`viewModel.startWireGuard()`, on denial `viewModel.cancelPendingConnection()`.
`prepareWireGuardConnection(profileId)` runs before the handshake and
refuses (returns `false`) when another operation is in flight or the same
profile is already connected.

### 4.9 Dependencies and AAR provisioning (WireGuard)

- The app compiles against `V2rayNG/app/libs/amneziawg-tunnel.aar`, consumed
  by the existing `fileTree(dir: "libs", include: ["*.aar", "*.jar"])`
  dependency in `app/build.gradle.kts`. Because a flat-file AAR carries no
  transitive dependencies, the tunnel library's Maven dependencies are
  declared explicitly: `androidx.annotation:annotation:1.7.1` and
  `androidx.collection:collection:1.4.0`.
- There is no official downloadable AmneziaWG AAR and none may be
  substituted. The AAR is **generated from the pinned submodule** (§6):
  the `buildAwgTunnelAar` Gradle task runs the submodule's own wrapper
  (`:tunnel:assembleRelease`), validates the result (`classes.jar` +
  `jni/*.so`, size), installs it as `libs/amneziawg-tunnel.aar`, skips
  itself while a valid AAR is present, and is wired into `preBuild`. The
  `verifyAwgTunnelAar` task guards packaging with an explicit error if the
  AAR is missing.
- `WireGuardEngine.connect()/disconnect()` return the app-owned
  `WireGuardEngine.TunnelState` rather than the AAR's `Tunnel.State`, so
  callers never depend on AAR enum types (this localizes, but does not
  remove, the compile-time dependency on the AAR).

---

## 5. VPN engine separation (Xray ⟂ AmneziaWG)

### 5.1 Two engines, one Android VPN slot

Android permits a single active VPN at a time. The app contains two
independent `VpnService`-based engines:

- **Xray path:** upstream `CoreVpnService` (declared in the app manifest)
  running the Xray core via `libv2ray.aar` + tun2socks.
- **WireGuard path:** the AmneziaWG library's `GoBackend$VpnService`
  (declared in the tunnel library manifest, merged into the app) running
  amneziawg-go via `amneziawg-tunnel.aar`.

Neither engine knows about the other. All coexistence logic lives in the
HardVPN layer, in exactly three places: `HardVpnConnectionCoordinator`
(ownership/sequencing), `HardVpnViewModel` (handover gates), and
`HardVpnActivity` (permission handshakes).

### 5.2 Ownership, handover, confirmed disconnection, UNKNOWN

- `ConnectionOwner` records who owns the connection
  (`None/Home/Explore/Manual/WireGuard`); `markPending`/`markActive`/
  `markIdle` transition it; the monotonic operation id invalidates stale
  callbacks from superseded requests.
- **Xray → WireGuard:** `prepareWireGuardConnection` stops a running Xray
  session via `stopEngineAndAwait()` and proceeds only after the daemon
  confirms the stop (and the operation is still current and not in
  `Error`). Only then may the AmneziaWG tunnel take the VPN slot.
- **WireGuard → Xray:** the symmetric path stops WireGuard via
  `stopWireGuardAndAwait()` (§4.7) and proceeds only on a positively
  confirmed `DOWN`.
- **UNKNOWN handling:** if the AmneziaWG state cannot be queried, the state
  is `UNKNOWN` and is treated as "possibly still holding the VPN slot":
  ownership is retained, no other engine is started, and the UI reports an
  error instead of a false `Disconnected`. This is the core safety
  invariant of the coexistence design.
- A disconnect that cannot be confirmed therefore *blocks* handover rather
  than risking two engines fighting over the TUN interface or silently
  orphaning a live tunnel.

### 5.3 What must not be modified when developing either engine

- When working on WireGuard: do not modify `service/`, `core/`, `handler/`
  (the Xray daemon path), the upstream profile/subscription system, or the
  Xray lifecycle in `HardVpnEngine`. WireGuard changes belong in
  `WireGuardScreen.kt`, the WireGuard sections of the ViewModel/repository,
  and `data/WireGuard*.kt`.
- When working on the Xray path: do not modify the AmneziaWG submodule,
  `WireGuardEngine`, or the WireGuard storage classes; do not make the Xray
  path depend on AmneziaWG types (or vice versa). The app-owned
  `WireGuardEngine.TunnelState` boundary exists precisely to keep AAR types
  from leaking into shared code.
- The shared surfaces — `HardVpnConnectionCoordinator`, the shared
  `ConnectionPhase`, the permission launchers, and the Gradle AAR
  provisioning — may be touched only when a change is genuinely necessary
  for both engines, and must preserve the invariants in §5.2.

---

## 6. Dependency and installation architecture

### 6.1 Pinned versions and submodules

| Component | Pin | Mechanism |
|---|---|---|
| Xray core (`libv2ray.aar`) | `v26.11.9` (`libv2rayVersion` in `app/build.gradle.kts`; matches the `AndroidLibXrayLite` submodule pin `b5a3770`) | **Downloaded automatically** by the `downloadLibv2ray` Gradle task from the official `2dust/AndroidLibXrayLite` GitHub release into `V2rayNG/app/libs/`; validity-gated (readable ZIP with `classes.jar`/`jni/*.so`), skipped when already valid, wired into `preBuild`. |
| AmneziaWG tunnel (`amneziawg-tunnel.aar`) | Submodule `amneziawg-android` @ `5c16489e2cd9ed3a0a7a27c7445bba5238132f86` (tag `v3.1.20260814`), including nested amneziawg-go | **Built automatically** by the `buildAwgTunnelAar` Gradle task from the pinned submodule source (`:tunnel:assembleRelease`), validity-gated, installed into `V2rayNG/app/libs/`, skipped when already valid, wired into `preBuild`. No downloadable AAR exists and none may be substituted. |
| tun2socks | Submodule `hev-socks5-tunnel` @ `c5584feca8f6df70ee53eb2879e034b849a3d15a` | Built as part of the app build (native, via the existing Gradle/CMake wiring). |
| App SDK levels | `compileSdk 37`, `targetSdk 37`, `minSdk 24` (`app/build.gradle.kts`) | Declared in Gradle. |
| Tunnel-library transitive deps | `androidx.annotation:annotation:1.7.1`, `androidx.collection:collection:1.4.0` | Declared explicitly in `app/build.gradle.kts` because the AAR is a flat file. |

### 6.2 Automatically provisioned vs. must already be installed

**Automatically provisioned by Gradle (no manual steps):**

- `libv2ray.aar` — downloaded on first sync/build when missing or invalid
  (requires internet access to `github.com` at that moment).
- `amneziawg-tunnel.aar` — built from the pinned submodule on first
  sync/build when missing or invalid, once the prerequisites below exist.

**Must already be installed on the machine (not provisioned):**

- JDK and Android SDK with **platform 36** and **NDK `26.1.10909125`** in
  the SDK Gradle uses (AGP can auto-download SDK components when licenses
  are accepted; `docs/HARDVPN_BUILD.md` records JDK 21 for the manual
  submodule build). On Windows, Git for Windows (Git Bash) is additionally
  required so Gradle can run `compile-hevtun.sh` for the HEV libraries;
  the `buildHevJniLibs` task locates it and supplies `NDK_HOME` itself.
- The git submodules themselves: a clone made **with**
  `--recurse-submodules` (or a subsequent
  `git submodule update --init --recursive`).

**Not required: a Go installation.** The AmneziaWG submodule's own
`libwg-go` Makefile downloads its pinned Go toolchain (see `GO_VERSION`
there) into the Gradle cache and builds amneziawg-go with it; Gradle must
not gate the tunnel build on a system Go.

**Therefore a fresh clone is not completely self-contained:** Gradle
removes every manual AAR/native-library step, but the JDK, Android
SDK/NDK, Git Bash (Windows) and the submodule checkout are environmental
prerequisites. Any document or claim stating otherwise is inaccurate.

### 6.3 Native components

- Xray path: the Go-built Xray core inside `libv2ray.aar` (`jni/*.so`),
  plus the hev-socks5-tunnel native tun2socks built from its submodule.
- WireGuard path: `libwg-go.so` / `libwg.so` / `libwg-quick.so` built from
  the pinned AmneziaWG sources inside `amneziawg-tunnel.aar`
  (`targets(...)` in `amneziawg-android/tunnel/build.gradle.kts`).

---

## 7. Mandatory Rules for Future Development

> **These rules are permanent.** They bind every future change to this
> repository unless a rule is explicitly changed by a reviewed decision
> recorded in this document.

1. **Never replace or redesign the original HardVPN/Xray engine.** The
   upstream v2rayNG daemon path (`service/`, `core/`, `handler/`) and its
   connection lifecycle (§3) are the original engine; work with it, do not
   rewrite it.
2. **Never mix AmneziaWG implementation into the original Xray engine.**
   No `org.amnezia.awg` types, configuration, or state may enter the Xray
   service/core/handler layer, and no Xray types may enter the WireGuard
   engine wrapper.
3. **Keep WireGuard as an independent additional feature** — its own
   destination, profiles, storage and lifecycle (§4), sharing only the
   genuinely necessary surfaces listed in §1/§5.
4. **Use the genuine pinned AmneziaWG implementation** from the
   `amneziawg-android` submodule (§6.1). No simulated engine, no protocol
   reimplementation, no downloaded substitute tunnel binary, no silent pin
   changes.
5. **Preserve existing functionality unless explicitly requested
   otherwise.** Original HardVPN behavior (domains, subscriptions, manual
   import, editors, traffic, ping) keeps working as it does today.
6. **Do not introduce unnecessary dependencies or architectural
   complexity.** Prefer the existing mechanisms (MMKV, upstream handlers,
   Gradle flat-AAR provisioning) over new frameworks or layers.
7. **Do not expose private configuration credentials in normal UI, logs,
   notifications or exports.** WireGuard private keys and Xray profile
   credentials travel only through their encrypted/engine channels;
   UI projections stay credential-free (`SafeServer`, `WgProfileUi`).
8. **WireGuard configuration import remains paste-only.** Do not
   introduce file pickers, SAF/`OpenDocument`, or storage-permission
   requests for WireGuard import.
9. **Do not implement WireGuard traffic statistics.** No counters,
   monitoring, statistics cards or equivalent features for the WireGuard
   section (§4.7). Do not alter the existing Xray traffic statistics
   either.
10. **Preserve safe VPN ownership transitions between the two engines.**
    Single active VPN slot, explicit ownership, daemon/backend-confirmed
    disconnection before any handover, and UNKNOWN never treated as DOWN
    (§5.2). Never fabricate a connected or disconnected state for either
    engine.

---

## 8. Known gaps and honest limitations

Recorded so future work does not mistake them for implicit promises:

- WireGuard tunnel state changes originating outside the app (system
  Always-On VPN, revocation) are learned at the next explicit `state()`
  query; no AmneziaWG `StatusCallback` is registered today.
- WireGuard profiles live outside the upstream profile system and are
  therefore not part of upstream backup/export flows; this matches rule 7
  and is currently intentional.
- Nothing in this document asserts that a build, test suite or device
  connection has been run. Verification claims belong in PR descriptions
  and CI records, not here.
