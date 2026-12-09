# Mersal iOS Networking Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Make the iOS app a full Mersal peer that interoperates with desktop and Android, reusing the shared node logic.

**Architecture:**
- `MersalNode`, `IncomingHandler` and `PairingThrottle` move to commonMain behind `NodePlatform`.
- A common X.509 builder plus Security.framework keys give iOS a compatible identity.
- Network.framework provides TLS 1.3 transport and Bonjour discovery in `iosMain`.
- The iOS app wires the shared Compose UI.

**Tech Stack:** Kotlin 2.5 Multiplatform (Kotlin/Native platform libs: Network, Security, Foundation, UIKit), Compose Multiplatform, kotlinx-coroutines, kotlinx-io, kotlincrypto.

**Spec:** `docs/superpowers/specs/2026-12-09-ios-networking-design.md` (also binding: `docs/superpowers/specs/2026-12-09-lan-transfer-core-design.md`)

## Global Constraints
- Wire protocol unchanged.
  - Frame header is u8 type + u32 BE length, with MAX_PAYLOAD 65536.
  - Type codes: HELLO 0x01, PAIR_CONFIRM 0x02, PAIR_REVEAL 0x03, OFFER 0x10, ACCEPT 0x11, REJECT 0x12, CHUNK 0x20, ITEM_END 0x21, DONE 0x30, ERROR 0x7F.
  - Pairing is responder-commits: the server HELLO carries commit=H(nS), the client sends nC, then the server reveals nS.
- Identity: EC P-256, self-signed, CN=deviceId, 20-year validity, ecdsa-with-SHA256. Fingerprint = SHA-256(cert DER), lowercase hex.
- TLS 1.3 only, client auth required, any chain accepted at the TLS layer, trust enforced by fingerprint at the application layer.
- Service `_mersal._tcp`, TXT keys `id`, `name`, `platform` (`ios` for iOS), and `v`=`1`.
- commonMain has no `java.*` imports. Existing JVM/Android behaviour and all existing tests (170, 1 skip) stay green.
- Verification baseline for every task: `./gradlew :shared:jvmTest :shared:compileKotlinIosSimulatorArm64 :androidApp:assembleDebug :desktopApp:compileKotlin`. iOS tasks add `:shared:iosSimulatorArm64Test`.
- Commits end with a `Co-Authored-By:` trailer naming the implementing model.

## Review Focus
1. **iOS ⇄ JVM certificate compatibility.** A JVM peer must parse the iOS cert, compute the same fingerprint and read the same CN. Pinned in Task 2, and Task 3 asserts on DER structure.
2. **The TLS verify block must not trust anything implicitly.** It accepts every chain, and the app layer must still pin the fingerprint. The peer certificate must be captured from the real handshake, not from a cached value. Pinned in Task 4.
3. **Short reads in `nw_connection_receive`.** Frames that span multiple receives, and EOF in the middle of a frame, must behave like the JVM socket. Pinned in Task 4.
4. **Node move regressions.** Every existing MersalNodeTest still passes unchanged through the JVM factory. Pinned in Task 1.
5. **Keychain in the test environment.** The fallback is an injectable key store, and the failure must be loud, never a silently non-persistent identity in the app. Pinned in Task 3.

---

### Task 1: Move the node to commonMain behind NodePlatform

**Files:** move `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/node/{MersalNode,IncomingHandler,PairingThrottle}.kt` to `shared/src/commonMain/kotlin/com/aslan/mersal/node/`. Create `node/NodePlatform.kt` (common) and `node/JvmNodePlatform.kt` (jvmSharedMain). Tests stay in jvmTest; PairingThrottleTest may move to commonTest if it has no JVM deps.

**Interfaces:**
- Produces (common):
  ```kotlin
  class NodeIdentity(val deviceId: String, val transport: SecureTransport)
  interface NodePlatform {
      suspend fun loadIdentity(): NodeIdentity          // load or create, persistent
      fun trustStorage(): TextStorage                     // trust.json equivalent
      fun settingsStorage(): TextStorage                  // settings.json equivalent
      fun fileSink(): FileSink                            // save directory
  }
  class MersalNode(platform: NodePlatform, platformName: String, defaultName: String, discovery: Discovery, scope: CoroutineScope, limits: ConnectionLimits = ConnectionLimits(), throttle: PairingThrottle = PairingThrottle()) : NodeController
  ```
  `ConnectionLimits` and `AwaitingUserDecision` move to common if they are JVM-located. Clock is `kotlin.time`, IDs are `kotlin.uuid.Uuid`, and the atomics are coroutine-safe common primitives.
- Produces (jvmShared): `fun MersalNode(dataDir: File, saveDir: File, platform: String, defaultName: String, discovery: Discovery, scope: CoroutineScope, limits: ConnectionLimits = ConnectionLimits(), …): MersalNode`. This top-level factory keeps every existing call site and test compiling unchanged, backed by `JvmNodePlatform(dataDir, saveDir, limits)`.

- [ ] Step 1: Move the files and introduce NodePlatform. Keep the public API used by the desktop app, the Android app and the tests identical. A test-only change is allowed solely where a test touched internals that moved.
- [ ] Step 2: Run the baseline verification. Expected: 170 tests and 1 skip, all green, iOS compile OK.
- [ ] Step 3: Commit `refactor(node): move MersalNode to commonMain behind NodePlatform`.

### Task 2: Common X.509 certificate builder

**Files:** create `shared/src/commonMain/kotlin/com/aslan/mersal/platform/CertificateBuilder.kt` (with a small DER encoder, internal); test in `shared/src/jvmTest/kotlin/com/aslan/mersal/platform/CertificateBuilderTest.kt`; add a small helper in commonTest for the pure DER encoder tests.

**Interfaces:**
- Produces (common):
  - `object CertificateBuilder { fun selfSigned(deviceId: String, publicKeyX963: ByteArray /*65 bytes, 0x04||X||Y*/, serial: ByteArray, notBefore: Instant, notAfter: Instant, sign: (ByteArray) -> ByteArray /*DER ECDSA sig over input*/): ByteArray /*cert DER*/ }`
  - `fun certificateCommonName(der: ByteArray): String?`, a minimal parser for the subject CN, used by the iOS transport for `peerDeviceId`.

- [ ] Step 1: Tests on the JVM.
  - `builtCertParsesAndVerifies`: build with a JVM P-256 key and a JVM `Signature("SHA256withECDSA")` signer. `CertificateFactory.getInstance("X.509")` parses it, `cert.verify(publicKey)` passes, and the subject CN equals the deviceId.
  - The key algorithm is EC, the curve is secp256r1, and the validity is about 20 years.
  - Assert the signature algorithm is `1.2.840.10045.4.3.2`.
  - `commonNameParserReadsJvmCert`: `certificateCommonName` on a BouncyCastle-built `DeviceIdentity` cert returns its deviceId.
  - `commonNameParserRejectsGarbage`: it returns null and does not throw.
  - `derEncoderLengthForms`, in common: short and long length forms, with INTEGER high-bit padding.
- [ ] Step 2: Run the tests and watch them fail. Step 3: implement. Step 4: run and watch them pass, plus the baseline.
- [ ] Step 5: Commit `feat(platform): common X.509 self-signed certificate builder`.

### Task 3: iOS device identity (Security.framework)

**Files:** create `shared/src/iosMain/kotlin/com/aslan/mersal/platform/IosIdentity.kt` and `IosKeyStore.kt`; test in `shared/src/iosTest/kotlin/com/aslan/mersal/platform/IosIdentityTest.kt`.

**Interfaces:**
- Produces (ios):
  - `class IosIdentity(val deviceId: String, val certificateDer: ByteArray, internal val identity: SecIdentityRef /*or CPointer*/) { val fingerprint: Fingerprint }`
  - `interface IosKeyStore { fun loadOrCreate(): IosIdentity }`
  - `class KeychainKeyStore(service: String = "com.aslan.mersal") : IosKeyStore`: permanent key, cert added to the Keychain, deviceId in a generic-password item, and identity via `SecItemCopyMatching(kSecClassIdentity)`.
- If Keychain calls fail with `errSecMissingEntitlement` (-34018) in the simulator test binary, the tests skip the Keychain persistence tests with a clear message. The app path must fail loudly: throw with the OSStatus, never silently fall back to a non-persistent identity.

- [ ] Step 1: iOS tests.
  - `createsIdentityWithJvmCompatibleCert`: CN = deviceId, the fingerprint equals `Fingerprint.ofDer(certificateDer)`, and `certificateCommonName` reads it back.
  - `identityPersistsAcrossLoads` (Keychain; skip on -34018).
  - `signatureVerifiesWithPublicKey`: `SecKeyVerifySignature` on the TBS.
- [ ] Step 2: Run `./gradlew :shared:iosSimulatorArm64Test --tests '*IosIdentityTest*'` and watch it fail. Implement. Run it again and watch it pass, plus the baseline.
- [ ] Step 3: Commit `feat(ios): device identity with Security.framework`.

### Task 4: iOS TLS transport (Network.framework)

**Files:** create `shared/src/iosMain/kotlin/com/aslan/mersal/platform/IosTlsTransport.kt` and `NwFrameChannel.kt`; test in `shared/src/iosTest/kotlin/com/aslan/mersal/platform/IosTlsTransportTest.kt`.

**Interfaces:**
- Consumes: `IosIdentity` (Task 3), `SecureTransport`/`SecureConnection`/`Listener`, `FrameCodec`, `ConnectionLimits` and `AwaitingUserDecision` (common, Task 1), `certificateCommonName` (Task 2).
- Produces: `class IosTlsTransport(identity: IosIdentity, limits: ConnectionLimits = ConnectionLimits()) : SecureTransport`, with the same semantics as the JVM `TlsTransport`:
  - The listener is bound before `listen` returns. Each connection's callback runs in its own coroutine, and the connection closes when the callback returns.
  - A handshake failure does not kill the listener.
  - Caps are 32 connections total and 4 per IP, and connections over the cap are closed before the handshake.
  - Idle and decision timeouts apply.
  - `receive()` returns null on clean EOF and throws `ProtocolException` on a truncated frame.
  - Closing a connection unblocks a pending receive.
  - A cancelled receive closes the connection.

- [ ] Step 1: iOS tests, ported from the relevant JVM `TlsTransportTest` cases:
  - mutual TLS exposes the peer fingerprints and CN on both sides;
  - TLS 1.3 is negotiated (`sec_protocol_metadata_get_negotiated_tls_protocol_version`);
  - a HELLO round-trips;
  - a large frame (65536-byte CHUNK) arrives intact;
  - EOF returns null, and a truncated frame gives ProtocolException;
  - a handshake failure doesn't kill the listener;
  - closing unblocks receive;
  - the connection cap rejects excess connections;
  - the idle timeout drops a silent peer.
  - **Review Focus 2:** `peerFingerprintComesFromHandshake`, with two different client identities connecting in turn, each seen correctly.
- [ ] Step 2: Run `./gradlew :shared:iosSimulatorArm64Test --tests '*IosTlsTransportTest*'` and watch it fail. Implement. Run it again and watch it pass, plus the baseline.
- [ ] Step 3: Commit `feat(ios): Network.framework TLS 1.3 transport`.

### Task 5: iOS Bonjour discovery

**Files:** create `shared/src/iosMain/kotlin/com/aslan/mersal/discovery/NwDiscovery.kt`; test in `shared/src/iosTest/kotlin/com/aslan/mersal/discovery/NwDiscoveryTest.kt`.

**Interfaces:**
- Produces: `class NwDiscovery : Discovery`.
  - It advertises `_mersal._tcp` with the TXT from `Advert.toTxt()`, using a standalone `NWListener`-free advertiser. If one is not possible, it takes an advertise hook from the transport listener. Choose one and record the choice.
  - Browsing uses `NWBrowser` with TXT records. Results are resolved to a host and port by starting a short `NWConnection` to the endpoint and reading the remote endpoint once it is ready, or by `nw_endpoint` host/port when the endpoint is already a host/port.
  - The same rules apply: ignore self, dedupe, remove on loss, keep a stable order, guard with a generation counter, and support restart after stop.

- [ ] Step 1: Tests:
  - `twoInstancesSeeEachOther`: skip with a clear message if nothing is found within 10 s, since simulator Bonjour may be blocked.
  - Pure TXT conversion helpers are tested directly.
- [ ] Step 2: Implement, then run the iOS tests plus the baseline.
- [ ] Step 3: Commit `feat(ios): Bonjour discovery with Network.framework`.

### Task 6: iOS storage, platform actions and app wiring

**Files:**
- Create `shared/src/iosMain/kotlin/com/aslan/mersal/platform/IosFileStorage.kt`:
  - `IosTextStorage`, which writes atomically;
  - `IosDirectoryFileSink`, with the same rules as the JVM `DirectoryFileSink`: locally-unique temp names, a containment check, no overwrite, and symlink-safe behaviour.
- Create `node/IosNodePlatform.kt` and `ui/IosPlatformActions.kt`.
- Modify `MainViewController.kt` and `iosApp/iosApp/Info.plist`, and `iOSApp.swift` if lifecycle hooks are needed.
- Tests: `shared/src/iosTest/.../IosFileStorageTest.kt` and `IosNodeTest.kt`. The node test runs two `MersalNode`s with `IosNodePlatform` (temporary dirs, the in-memory key store if the Keychain is unavailable) over real `IosTlsTransport` with manual peers: pair, then send a file and some text.

**Interfaces:**
- `IosNodePlatform(stateDir: NSURL/String, saveDir: String, keyStore: IosKeyStore, limits)`.
- `fun MainViewController(): UIViewController` builds the node and the VM outside composition, using an app-lifetime scope. It starts the node and pauses or resumes discovery through `UIApplication` notifications (didEnterBackground and willEnterForeground).
- The VM receives `IosPlatformActions`:
  - `UIPasteboard`;
  - `openURL` only for links where `canOpen` is true;
  - "Show in Files" via `shareddocuments://<path>`.
- The `FilePicker` presents `UIDocumentPickerViewController` (multiple selection, `asCopy = true`) and maps the URLs to `OutgoingItem.File`.
- Info.plist adds `NSLocalNetworkUsageDescription`, `NSBonjourServices` = [`_mersal._tcp`], `UIFileSharingEnabled`, and `LSSupportsOpeningDocumentsInPlace`.
- Update the README with a manual interop checklist: iOS simulator app ⇄ desktop app.

- [ ] Step 1: Tests:
  - the storage tests mirror the JVM FileStorageTest cases (dangling symlink, no overwrite, containment);
  - `IosNodeTest.pairThenSendFileAndText`.
- [ ] Step 2: Implement. Run the iOS tests plus the baseline, and build the iOS app with `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17e' build`.
- [ ] Step 3: Best-effort smoke test. Boot the simulator, install and launch the app, and check the log for crashes for about 15 s.
- [ ] Step 4: Commit `feat(ios): storage, platform actions and app wiring`.
