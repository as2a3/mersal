# Mersal — iOS networking (phase 3) design

## Intent

The iOS app becomes a full Mersal peer. It discovers desktop and Android devices, pairs with the 4-digit code, and sends and receives files, text and links. It speaks the exact wire protocol in `2026-12-09-lan-transfer-core-design.md`, which remains binding. The iOS share sheet and share extension are out of scope; they come in phase 4.

## Goals
- iOS ⇄ desktop and iOS ⇄ Android interoperability:
  - the same certificate format: EC P-256, self-signed, CN = deviceId;
  - the same fingerprints, frames, pairing order (responder commits first) and transfer flow.
- The pairing, transfer, rate-limit and prompt logic is shared with JVM and Android, not reimplemented.
- iOS identity and trust survive app restarts.

## Non-goals
- Receiving in the background. iOS suspends listeners, so the app receives only while it is in the foreground (Zagel has the same limit).
- Share extension, Control Center control, saving to Photos (phase 4).

## Anti-goals
- A second, divergent implementation of the pairing or transfer state machines on iOS.
- Any relaxation of the security properties already in place: fingerprint pinning, CN binding, commit order, throttle, idle timeouts, connection caps.

## Approach (chosen: A, all Kotlin)
Kotlin/Native calls Network.framework and Security.framework directly in `iosMain`.
- Rejected: a Swift networking layer behind a Kotlin interface. It adds a second language and glue code, and can only be tested from XCTest.
- Rejected: Ktor native sockets. They have no server-side TLS on iOS.

## Design
1. **Shared node.**
   - Move `MersalNode`, `IncomingHandler` and `PairingThrottle` to `commonMain`.
   - Abstract platform needs behind `NodePlatform`:
     - load or create the identity, returning `deviceId` and a `SecureTransport`;
     - `TextStorage` for `trust.json` and `settings.json`;
     - `FileSink` for the save directory.
   - Use `kotlin.uuid.Uuid` and `kotlin.time` for IDs and time, and a coroutines `Mutex` or `MutableStateFlow` instead of `java.util.concurrent` atomics.
   - The JVM keeps a `MersalNode(dataDir, saveDir, platform, defaultName, discovery, scope, …)` factory with the current behaviour, so the desktop and Android apps don't change.
2. **Certificate builder (commonMain).**
   - A minimal DER/X.509 v3 encoder for a self-signed P-256 certificate: CN = deviceId, serial = 16 random positive bytes, notBefore = now − 1 day, notAfter = now + 20 years, ecdsa-with-SHA256.
   - Its inputs are a 65-byte uncompressed public key and a signer `(tbs: ByteArray) -> ByteArray` that returns a DER ECDSA signature.
   - It is verified on the JVM: `CertificateFactory` parses the output and the signature verifies.
3. **iOS identity.**
   - Create the P-256 key with `SecKeyCreateRandomKey`; it is permanent and stored in the Keychain under a Mersal label.
   - Build the certificate with (2), signing with `SecKeyCreateSignature(.ecdsaSignatureMessageX962SHA256)`. Add it to the Keychain and obtain a `SecIdentity` via `SecItemCopyMatching(kSecClassIdentity)`.
   - Store `deviceId` in the Keychain as a generic password item. Reload all of these on later launches.
4. **iOS TLS transport.**
   - `NWListener` and `NWConnection` over TCP, with `sec_protocol_options`:
     - minimum and maximum TLS 1.3;
     - local identity from (3);
     - peer authentication required on the server;
     - a verify block that accepts any chain and captures the leaf certificate.
   - `peerFingerprint` = SHA-256 of the leaf's DER. `peerDeviceId` = its CN. `remoteAddress` comes from the endpoint.
   - Frames are read with `nw_connection_receive` (exact-length reads) and written with `nw_connection_send`.
   - Idle timeouts, the user-decision timeout (`AwaitingUserDecision`) and the connection caps follow the JVM `ConnectionLimits` semantics.
5. **iOS discovery.**
   - `NWBrowser` for the Bonjour service `_mersal._tcp`, with TXT records.
   - Advertise via the listener's service with the TXT map from `Advert.toTxt()`. Resolve endpoints to a host and port for `PeerEndpoint`.
   - The same rules as JVM and Android: ignore self, dedupe by id, remove on loss, keep a stable order, and use a generation guard.
6. **iOS storage and app.**
   - Files are saved in `Documents/Mersal`, visible in the Files app (`UIFileSharingEnabled`, `LSSupportsOpeningDocumentsInPlace`).
   - State lives in `Application Support/Mersal`. Atomic writes use `NSFileManager.replaceItemAtURL`.
   - `PlatformActions`:
     - `UIPasteboard` for the clipboard;
     - `UIApplication.openURL` for links that pass `canOpen`;
     - "Show in Files" opens `shareddocuments://` to the folder.
   - File picking uses `UIDocumentPickerViewController`.
   - The node starts on launch; discovery pauses in the background and resumes in the foreground.
   - Info.plist gets `NSLocalNetworkUsageDescription` and `NSBonjourServices` = `_mersal._tcp`.
   - `MainViewController` renders the shared `App(vm, picker, backHandler)`.

## Constraints
- iOS deployment target: keep the template's.
- Kotlin/Native cinterop is limited to the platform libraries (Network, Security, Foundation, UIKit). No new third-party native libraries.
- Tests:
  - Pure logic stays in commonTest.
  - The certificate builder is checked on the JVM.
  - The iOS identity, TLS and storage tests run with `./gradlew :shared:iosSimulatorArm64Test`.
  - Simulator Bonjour may be blocked; discovery tests skip in that case.
- **Risk:** Keychain access from the Kotlin test binary may fail with `errSecMissingEntitlement` (-34018). If it does, the iOS identity takes an injectable key store, and tests use an in-memory store with the key passed as a `SecKey` ref. Only the Keychain persistence path then needs device or app-hosted verification.

## Left to the builder
- Exact cinterop call shapes, dispatch-queue bridging (`dispatch_queue_create`), and conversions between `NSData`/`dispatch_data` and `ByteArray`.
- A manual interop check, iOS simulator app ⇄ desktop app on the same Mac. It is documented in the README as a checklist.
