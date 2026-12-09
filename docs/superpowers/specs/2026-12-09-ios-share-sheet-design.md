# Mersal — iOS share sheet (phase 4) design

## Intent
From any iOS app, the user taps Share, picks Mersal, picks one of their nearby paired devices, and the item is sent without detouring through the Mersal app. This is the AirDrop-like moment the product exists for. Received photos and videos can also be saved to Photos.

The wire protocol (`2026-12-09-lan-transfer-core-design.md`) and the iOS networking design (`2026-12-09-ios-networking-design.md`) stay binding.

## Goals
- A share extension, "Mersal", accepts files, images, videos, plain text and web URLs (up to 20 items).
- It lists **paired** devices that are currently nearby, sends to the chosen one with progress, and shows done or the error.
- The extension uses the same device identity and the same pairings as the Mersal app, so desktop and Android see the usual trusted device.
- The main app offers "Save to Photos" on received images and videos.

## Non-goals
- Pairing from the extension. New devices are paired in the app. The extension's empty state says so.
- Receiving in the extension.
- Control Center control: deferred, since it needs a separate widget extension for little value (controller's call).
- Android share target: a separate phase.
- Background sending after the sheet is dismissed.

## Anti-goals
- The extension appearing to peers as a second device, or advertising itself on the network.
- The extension writing to the app's trust or settings state. Concurrent writers from two processes would corrupt it.
- Any weakening of pinning, CN binding or TLS settings.

## Approach (controller's pick: A, send from the extension)
The other two options were considered and rejected:
- **B. Hand off to the app.** It needs the user to switch apps every time; iOS does not let an extension open its own app.
- **C. Hybrid.** Twice the surface for this phase.

A's main risk is the extension's memory cap (~120 MB) and lifetime: the extension lives only while its sheet is open. The sheet therefore stays open with progress until the send finishes. If the user cancels, the send is cancelled.

## Design
1. **Send-only node mode (common).**
   - `MersalNode` gains `mode: NodeMode` (`Full` by default, or `SendOnly`).
   - In SendOnly mode the node:
     - never listens;
     - never advertises, and browses only;
     - rejects `pair` with an error;
     - never writes the trust store or settings.
   - `Discovery` gains `startBrowsingOnly(selfId)`. It defaults to unsupported and is implemented by NwDiscovery.
   - JVM and Android behaviour is unchanged.
2. **Shared state between app and extension.**
   - App Group `group.com.aslan.mersal`. The state directory (trust.json, settings.json) moves into the group container.
   - Keychain items move into the shared access group `$(AppIdentifierPrefix)com.aslan.mersal.shared`.
   - The main app migrates once on launch, from Application Support and the default keychain group. Migration is idempotent and never loses the identity. A half-done migration must still find the identity on the next launch.
   - Received files stay in the app's `Documents/Mersal`.
3. **ShareSession (iosMain).** A Swift-friendly facade for the extension:
   - starts a SendOnly node with the shared identity and state;
   - `observeDevices(callback)` reports paired devices that are nearby;
   - `send(deviceId, items, onProgress, onDone)` and `cancel()`;
   - items are files (a URL in the extension's tmp), text, or a URL string.
4. **Share extension target `MersalShare`.**
   - Native SwiftUI UI, to stay well under the memory cap. Compose is not used in the extension.
   - It links the same shared framework.
   - It loads `NSItemProvider` items into the extension's tmp: file representations are copied, text and URL are read as strings.
   - It shows the device list, then progress, then done or error. The empty state reads "No paired devices nearby. Pair devices in the Mersal app first."
   - Activation rules: files, images and movies up to 20, text, and web URL.
   - Both the app and the extension carry the App Group and keychain group entitlements.
5. **Save to Photos (main app).**
   - `PlatformActions` gains `fileActions(path): List<FileAction>`, empty by default, and HomeScreen renders them.
   - iOS returns "Save to Photos" for image and video files, via PHPhotoLibrary add-only.
   - `NSPhotoLibraryAddUsageDescription` is added.

## Constraints
- Simulator builds need no signing team. Real devices need `TEAM_ID` set: App Groups and keychain groups require provisioning, and the README says so.
- Tests:
  - common logic in commonTest;
  - ShareSession and migration in `:shared:iosSimulatorArm64Test`, against a real full node over loopback;
  - both targets built with xcodebuild.
- The share sheet UI itself is verified manually via a README checklist.

## Left to the builder
- How the Xcode target is added (hand-edited pbxproj, or a tool if one is installed).
- Exact NSItemProvider type handling.
- SwiftUI layout.
