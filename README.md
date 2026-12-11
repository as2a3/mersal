This is a Kotlin Multiplatform project targeting Android, iOS, Desktop (JVM).

* [/iosApp](./iosApp/iosApp) contains an iOS application. Even if you’re sharing your UI with Compose Multiplatform,
  you need this entry point for your iOS app. This is also where you should add SwiftUI code for your project.

* [/shared](./shared/src) is for code that will be shared across your Compose Multiplatform applications.
  It contains several subfolders:
  - [commonMain](./shared/src/commonMain/kotlin) is for code that’s common for all targets.
  - Other folders are for Kotlin code that will be compiled for only the platform indicated in the folder name.
    For example, if you want to use Apple’s CoreCrypto for the iOS part of your Kotlin app,
    the [iosMain](./shared/src/iosMain/kotlin) folder would be the right place for such calls.
    Similarly, if you want to edit the Desktop (JVM) specific part, the [jvmMain](./shared/src/jvmMain/kotlin)
    folder is the appropriate location.

### Running the apps

Use the run configurations provided by the run widget in your IDE's toolbar. You can also use these commands and options:

- Android app: `./gradlew :androidApp:assembleDebug`
- Desktop app:
  - Hot reload: `./gradlew :desktopApp:hotRun --auto`
  - Standard run: `./gradlew :desktopApp:run`
- iOS app: open the [/iosApp](./iosApp) directory in Xcode and run it from there.
  - The app carries the App Group `group.com.aslan.mersal` and the keychain access group
    `$(AppIdentifierPrefix)com.aslan.mersal.shared` (`iosApp/iosApp/iosApp.entitlements`), so that the share
    extension shares its identity, pairings and settings. Simulator builds need no signing team. A real device
    needs `TEAM_ID` set in `iosApp/Configuration/Config.xcconfig`, and that team's App ID must have the App Groups
    capability with `group.com.aslan.mersal` (Xcode's automatic signing registers both when the team allows it).
  - On first launch after this change the app moves its existing identity (Keychain) and `trust.json` /
    `settings.json` (Application Support) into the shared group and App Group container, keeping the same device
    ID, so paired devices do not need to pair again. If the App Group is unavailable, it logs that and uses
    Application Support for its state files; its identity is still found in any of its keychain groups (a new one
    would be created in the shared group, the app's default). If a migration that already happened can no longer
    be reached, the app says so instead of silently showing no pairings.

### Languages

The UI is in English and Arabic (right to left). Every user-facing text lives in
`shared/src/commonMain/kotlin/com/aslan/mersal/i18n/Strings.kt` (`EnglishStrings`, `ArabicStrings`), including the
iOS share extension's, which reads them through `ShareLocale`. To add a text, add it to the `Strings` interface and
to both objects. The language follows the device unless one is picked in Settings; that choice is saved
(`language` file on Android and desktop, App Group user defaults on iOS, so the share extension uses it too).
Peer-provided names are wrapped in Unicode direction isolates so they never reorder an Arabic sentence.

### Running tests

Use the run button in your IDE's editor gutter, or run tests using Gradle tasks:

- Android tests: `./gradlew :shared:testAndroidHostTest`
- Desktop tests: `./gradlew :shared:jvmTest`
- iOS tests: `./gradlew :shared:iosSimulatorArm64Test`

### Automated interop check: iOS simulator ⇄ JVM

`scripts/ios-jvm-interop.sh` runs a real JVM node (`JvmInteropPeerTest`) and a real iOS node in the simulator
(`IosInteropPeerTest`) side by side on this Mac, over loopback: iOS pairs with the JVM node, sends a file and a
text twice (two connections), and the JVM node sends a file and a text back; it prints `INTEROP OK` on success.
Both tests are skipped unless `MERSAL_INTEROP_DIR` is set (the script sets it), so the normal test runs are
unaffected. Set `MERSAL_INTEROP_SIMULATOR` to pick the simulator (default "iPhone 17e"). It does not cover
Bonjour between JmDNS and Network.framework: use the manual check below for that.

### Manual interop check: iOS simulator ⇄ desktop

Run both apps on the same Mac. The simulator shares the Mac's network, so Bonjour works between them.

1. Build and start the iOS app:
   `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17e' build`,
   then `xcrun simctl boot "iPhone 17e"`, `xcrun simctl install booted <DerivedData>/Build/Products/Debug-iphonesimulator/Mersal.app`
   and `xcrun simctl launch booted com.aslan.mersal.Mersal` (or just run the `iosApp` scheme from Xcode).
   Allow local network access if asked.
2. Start the desktop app: `./gradlew :desktopApp:run`.
3. Discovery:
   - [ ] Each app lists the other under "Nearby" within a few seconds, with the right name and platform.
   - [ ] Renaming one device in Settings updates its name on the other.
   - [ ] Sending the iOS app to the background (Home) removes it from the desktop list; bringing it back re-adds it.
4. Pairing:
   - [ ] Tap "Pair" on one side. Both sides show the same 4-digit code; confirm "Match" on both, and both show the
     other as paired.
   - [ ] "Cancel" on either side leaves both unpaired.
5. Transfers, in both directions (iOS → desktop and desktop → iOS):
   - [ ] Send several files (on iOS through the document picker). The receiver asks first (policy "ask me"), the
     files arrive intact (compare sizes or `shasum`), and nothing `.part` is left behind.
     iOS saves to `Documents/Mersal` (visible in the Files app under "On My iPhone › Mersal"; "Show in Files" opens
     it); desktop saves to `~/Downloads/Mersal`.
   - [ ] Send a text and a link. Text can be copied; the link opens in the browser.
   - [ ] A file with a name that already exists on the receiver is saved as "name (1).ext", never overwritten.
   - [ ] Send twice in a row from iOS to the same desktop (two separate connections; a TLS session resumption
     must not happen): both transfers arrive, the second without "Peer presented no certificate".
6. Suspension (on a real iPhone; the simulator does not reclaim sockets):
   - [ ] With the app in the foreground, lock the phone for several minutes (5+), then unlock it with the app still
     in front. Within a few seconds the phone is again listed on the desktop, and a file and a text sent from the
     desktop arrive. (iOS may reclaim a suspended app's listening socket; the app then listens again, possibly on
     a new port, and re-advertises it.)
7. Local Network permission (on a real iPhone; the simulator never asks):
   - [ ] Deny "Local Network" for Mersal (Settings › Privacy & Security › Local Network, or at the first prompt) and
     relaunch. Expected today (known gap, phase 4): no error is shown; the iPhone lists no devices and is not
     listed on the desktop, because Network.framework parks the browser and the listener in `waiting`
     (PolicyDenied) without failing. A listener that is `waiting` is not healed. Re-allow and relaunch the app
     to recover.
8. Re-pair warning:
   - [ ] Quit the desktop app and give it a new certificate for the same device id: note the id (the CN of
     `~/.mersal/identity.p12`, `keytool -list -v -keystore ~/.mersal/identity.p12 -storepass mersal-identity-v1`),
     move the file away, and run
     `keytool -genkeypair -alias mersal -dname "CN=<id>" -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA -validity 7300 -storetype PKCS12 -keystore ~/.mersal/identity.p12 -storepass mersal-identity-v1`.
   - [ ] Restart the desktop app. Sending from iOS fails with "fingerprint mismatch"; pairing again shows
     "This will replace your existing pairing with …" on the iOS side, and after "Match" transfers work again.
   - [ ] Restore the original `identity.p12` afterwards (and re-pair).
9. Share extension ("Mersal" in the iOS share sheet). Launch the Mersal app once first, so it finishes setting
   up the shared storage; until then the extension says "Open Mersal to finish setup." Pair the iPhone with the
   desktop in the app, keep the desktop app running, then:
   - [ ] Share a photo from Photos (Share › Mersal; under "More" the first time). The paired desktop is listed; tap
     it. Progress is shown, then a checkmark, and the sheet closes by itself after about a second. The photo
     arrives in `~/Downloads/Mersal` under its original name.
   - [ ] Share text (select text in Notes › Share › Mersal) and a Safari page (Share › Mersal). The text and the
     link arrive on the desktop.
   - [ ] Share a large video and, while it is sending, tap Cancel (and, in a second run, swipe the sheet down).
     The sheet closes, the desktop shows the transfer as failed or cancelled, and no `.part` file is left behind.
   - [ ] Quit the desktop app (or unpair it) and share again: the sheet shows "No paired devices nearby. Pair
     devices in the Mersal app first."; Cancel closes it.
   - [ ] Send from the extension, tap Cancel mid-send; in a second run swipe the sheet down mid-send. Both close
     the sheet and leave no `.part` file on the desktop.
   - [ ] Fresh install, open the share sheet BEFORE launching Mersal: the sheet says "Open Mersal to finish setup."
10. Save to Photos (received files on the iPhone):
   - [ ] Receive a photo and a video from the desktop, then "Save to Photos". The first time shows the add-only
     Photos prompt with the planned text; afterwards the app shows "Saved to Photos".
   - [ ] Deny the prompt (or revoke it in Settings) and try again: "Allow Mersal to add to Photos in Settings".
11. Real device (set `TEAM_ID`):
   - [ ] App Group and keychain group provisioning work for both the app and the extension (the app finishes
     setup and the extension lists paired devices).
   - [ ] The extension's own Local Network prompt appears and, once allowed, devices are found.
   - [ ] Share a large video (~1 GB): the extension stays under its ~120 MB memory cap (no jetsam kill) and the
     file arrives.
12. Upgrade migration:
   - [ ] Install a pre-branch build, pair with the desktop, then install this build over it: peers see the same
     device ID and the existing pairing works without re-pairing.

Notes:
- `group.com.aslan.mersal` is globally unique per team. Another developer must change the App Group id (both
  entitlements files and the constant in `SharedContainer.kt`) for device builds.
- Accepted downgrade-then-upgrade behaviour: if a build without the shared keychain group is installed over this
  one and later upgraded again, the identity the downgraded build created replaces the original shared identity
  (peers may need to re-pair).

---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html),
[Compose Multiplatform](https://kotlinlang.org/compose-multiplatform/)…
