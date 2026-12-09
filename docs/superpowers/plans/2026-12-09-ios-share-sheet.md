# Mersal iOS Share Sheet Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Add a share extension that sends to nearby paired devices, plus Save to Photos in the iOS app.

**Architecture:**
- A send-only `MersalNode` mode in common code.
- The identity and state move into an App Group and a shared keychain access group.
- A Kotlin `ShareSession` facade drives a native SwiftUI share extension.

**Tech Stack:** Kotlin 2.5 Multiplatform, Kotlin/Native (Security, Network, Foundation, Photos, UIKit), SwiftUI, Xcode 27.

**Spec:** `docs/superpowers/specs/2026-12-09-ios-share-sheet-design.md` (also binding: `2026-12-09-ios-networking-design.md`, `2026-12-09-lan-transfer-core-design.md`)

## Global Constraints
- The wire protocol, TLS settings, pinning and CN binding are unchanged.
- The extension never listens, never advertises, never pairs, and never writes trust.json or settings.json.
- App Group: `group.com.aslan.mersal`. Keychain access group: `$(AppIdentifierPrefix)com.aslan.mersal.shared`. Keychain service stays `com.aslan.mersal`.
- Extension target name: `MersalShare`. Extension display name: `Mersal`.
- Empty state copy: "No paired devices nearby. Pair devices in the Mersal app first."
- Save to Photos label: "Save to Photos". `NSPhotoLibraryAddUsageDescription`: "Mersal saves photos and videos you receive to your library."
- JVM and Android behaviour and tests stay unchanged and green.
- Baseline verification: `./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test :shared:compileKotlinIosArm64 :androidApp:assembleDebug :desktopApp:compileKotlin`, plus `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17e' build` from Task 3 on.

## Review Focus
1. **Identity migration must never lose or fork the identity.** A crash mid-migration must leave a launch that still finds the same deviceId. If the identity were regenerated, every peer would see a re-pair warning. Pinned in Task 2.
2. **Two processes, one state.** The extension must only read trust.json and settings.json. It must tolerate a partially written or missing file, since the app writes atomically. Pinned in Tasks 1 and 3.
3. **The extension never shows up as a device.** No listener and no advert in SendOnly mode. Pinned in Task 1.
4. **Lifetime.** If the user dismisses the sheet mid-send, the transfer is cancelled cleanly. The peer sees an error, not a hang. Pinned in Task 3.
5. **Hostile or huge shared items.** 20 items, multi-GB videos, and items that fail to load must produce errors, not crashes or OOM. Data is streamed from files, never read fully into memory. Pinned in Tasks 3 and 4.

---

### Task 1: Send-only node mode (common)

**Files:** `node/MersalNode.kt`, `node/NodeController.kt` (if needed), `discovery/Discovery.kt` and `discovery/NwDiscovery.kt` (iosMain). Tests go in commonTest, next to the existing fake-platform node test.

**Interfaces:**
- `enum class NodeMode { Full, SendOnly }`. `MersalNode(..., mode: NodeMode = NodeMode.Full)`, with all other parameters unchanged.
- `Discovery.startBrowsingOnly(selfId: String)`. The default implementation throws `UnsupportedOperationException`. NwDiscovery implements it: it browses without needing a listener and filters out `selfId`.
- In SendOnly mode:
  - `start()` loads the identity, trust and settings without listening, then calls `startBrowsingOnly`.
  - `pair()` emits `NodeEvent.Error`.
  - Setting the name or the policy is a no-op that does not persist.
  - `setDiscoveryActive` works.
  - `port` throws.

- [ ] Step 1: Write the commonTest tests (fake platform and fake discovery):
  - `sendOnlyNeverListensOrAdvertises`
  - `sendOnlyRejectsPair`
  - `sendOnlyNeverWritesState`: the fake TextStorage records writes
  - `sendOnlyCanSendToTrustedPeer`: uses the existing in-memory transport pair pattern, if the fake platform supports one. Otherwise, check the send path is reachable.
- [ ] Step 2: Implement, then run the baseline.
- [ ] Step 3: Commit with message `feat(node): send-only mode for the share extension`.

### Task 2: App Group state and shared keychain group with migration (iOS)

**Files:**
- `iosMain/.../platform/IosKeyStore.kt`: `KeychainKeyStore(service, accessGroup: String? = null)`.
- A new `iosMain/.../platform/SharedContainer.kt` with the App Group path helpers and the migration.
- `MainViewController.kt` wiring.
- Entitlements: `iosApp/iosApp/iosApp.entitlements`, wired into the app target.
- `shared/iosTest.entitlements`: add the group, so tests can exercise it.
- Tests: `iosTest/.../SharedContainerTest.kt`.

**Interfaces:**
- `fun sharedStateDir(): String?` returns the App Group container's `Mersal` dir, or null if the group is unavailable.
- `fun migrateToShared(oldStateDir, newStateDir, oldStore: KeychainKeyStore, newStore: KeychainKeyStore)`. It is idempotent and crash-safe in this order:
  1. copy the identity into the shared group;
  2. verify it loads with the same deviceId and fingerprint;
  3. copy the state files if they are absent;
  4. only then delete the old items.
- The app uses the shared group when it is available, and otherwise logs and falls back to the old locations. It never creates a second identity while an old one exists.

- [ ] Step 1: Write the tests:
  - migration keeps the deviceId and fingerprint;
  - it is idempotent when run twice;
  - interrupted after step 2, the next run completes with the same identity;
  - it does nothing when there is no old identity.
- [ ] Step 2: Implement, then run the baseline and xcodebuild.
- [ ] Step 3: Commit with message `feat(ios): shared app-group state and keychain group with migration`.

### Task 3: ShareSession facade (iosMain)

**Files:** a new `iosMain/.../share/ShareSession.kt`. Tests go in `iosTest/.../share/ShareSessionTest.kt`.

**Interfaces (Swift-facing, no Flow or suspend in the public API):**
```kotlin
class ShareDevice(val deviceId: String, val name: String, val platform: String)
sealed class ShareItem { class File(val path: String, val name: String, val mime: String?); class Text(val text: String); class Link(val url: String) }
class ShareSession {                       // uses the shared state dir + shared keychain group; SendOnly node + NwDiscovery browse-only
    fun start(onError: (String) -> Unit)
    fun observeDevices(callback: (List<ShareDevice>) -> Unit): Cancellable   // paired AND nearby only; callback on main queue
    fun send(deviceId: String, items: List<ShareItem>, onProgress: (Double) -> Unit, onDone: (String?) -> Unit) // null = success, else message; main queue
    fun cancel()                            // cancels an in-flight send cleanly
    fun close()
}
interface Cancellable { fun cancel() }
```
An internal test constructor takes the platform, the store and a manual peer.

- [ ] Step 1: Write the tests, using a real full `MersalNode` peer over loopback that already trusts the session's identity:
  - `sendsFileAndTextToPairedPeer`: the bytes arrive intact
  - `onlyPairedNearbyDevicesListed`
  - `cancelMidSendEndsCleanly`: the peer gets an error or ends the transfer, with no hang, within 5 s
  - `missingFileItemReportsError`
  - `largeFileIsStreamed`: about 50 MB. Check it is not read into memory; for example, assert it completes and the source is read through a Source.
- [ ] Step 2: Implement, then run the iOS tests and the baseline.
- [ ] Step 3: Commit with message `feat(ios): ShareSession facade for the share extension`.

### Task 4: Share extension target (SwiftUI)

**Files:**
- `iosApp/MersalShare/`: `ShareViewController.swift` (or an NSExtension principal class hosting SwiftUI), `ShareView.swift`, `Info.plist`, `MersalShare.entitlements`.
- `iosApp/iosApp.xcodeproj/project.pbxproj`: the new target, embedded in the app, plus a framework build phase like the app's.
- The README checklist.

**Requirements:**
- Activation rules: files, images and movies (max 20), text, and web URL.
- Items are loaded into the extension tmp via `loadFileRepresentation` (copied), text, or URL. A load failure becomes a per-item error message.
- The screen moves through these states: loading, then the device list or the empty state, then sending with progress and a Cancel button, then done (auto-dismiss after 1 s) or the error with a Close button.
- Dismissing or cancelling calls `ShareSession.cancel()` then `close()`, then `completeRequest`/`cancelRequest`.

- [ ] Step 1: Build both schemes with xcodebuild for the simulator. Install, launch the app, and confirm the extension is registered (`pluginkit -m -p com.apple.share-services` inside the sim, or the app bundle's `PlugIns/MersalShare.appex` exists). Do a best-effort screenshot via `xcrun simctl`.
- [ ] Step 2: Add README checklist steps: share a photo from Photos to a paired desktop; share text and a Safari URL; dismiss mid-send; the empty state with nothing paired.
- [ ] Step 3: Commit with message `feat(ios): Mersal share extension`.

### Task 5: Save to Photos

**Files:**
- common `platform/PlatformActions.kt`: add `data class FileAction(val label: String, val run: () -> Unit)` and `fun fileActions(path: String): List<FileAction> = emptyList()`.
- `ui/HomeScreen.kt`: render the file actions next to reveal.
- iOS `IosPlatformActions.kt`: "Save to Photos" for image and video extensions (`jpg`, `jpeg`, `png`, `heic`, `heif`, `gif`, `mov`, `mp4`, `m4v`), via PHPhotoLibrary add-only, reporting success or failure through the VM.
- `Info.plist`: `NSPhotoLibraryAddUsageDescription`.
- Tests:
  - common: the VM or UI exposes the file actions;
  - iOS: `isPhotoLibraryMedia(name)` cases.

- [ ] Step 1: Write the tests. Step 2: Implement, then run the baseline and xcodebuild. Step 3: Commit with message `feat(ios): save received photos and videos to Photos`.
