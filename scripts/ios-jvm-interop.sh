#!/usr/bin/env bash
# Cross-process iOS ⇄ JVM interop check on one Mac: a real JVM MersalNode (JvmInteropPeerTest) and a real
# iOS MersalNode in the simulator (IosInteropPeerTest) find each other by Bonjour (each side must see the
# other's advert), pair, send a file and a text twice iOS -> JVM (at the address iOS discovered), and once
# JVM -> iOS (over loopback: the simulator shares the Mac's network stack and file system).
#
# Usage: scripts/ios-jvm-interop.sh            (simulator: $MERSAL_INTEROP_SIMULATOR, default "iPhone 17e")
# Env:   MERSAL_INTEROP_HOLD_SECONDS=N        keep the JVM node up N more seconds at the end.
set -euo pipefail
cd "$(dirname "$0")/.."

SIM="${MERSAL_INTEROP_SIMULATOR:-iPhone 17e}"
DIR="$(mktemp -d "${TMPDIR:-/tmp}/mersal-interop.XXXXXX")"
DIR="$(cd "$DIR" && pwd -P)"
KEXE=shared/build/bin/iosSimulatorArm64/debugTest/test.kexe
echo "== interop dir: $DIR, simulator: $SIM"

echo "== building both halves"
./gradlew -q :shared:jvmTestClasses :shared:linkDebugTestIosSimulatorArm64
xcrun simctl bootstatus "$SIM" -b >/dev/null

echo "== starting the JVM node"
MERSAL_INTEROP_DIR="$DIR" ./gradlew :shared:jvmTest --tests 'com.aslan.mersal.interop.JvmInteropPeerTest' -i \
  > "$DIR/jvm.log" 2>&1 &
JVM_PID=$!
trap 'kill $JVM_PID 2>/dev/null || true' EXIT

# Wait for the JVM node to listen (Gradle configuration and test start-up take a while).
for _ in $(seq 1 600); do
  [[ -f "$DIR/jvm.peer" ]] && break
  if ! kill -0 $JVM_PID 2>/dev/null; then echo "JVM side exited early:"; tail -50 "$DIR/jvm.log"; exit 1; fi
  sleep 0.5
done
[[ -f "$DIR/jvm.peer" ]] || { echo "JVM node did not start"; tail -50 "$DIR/jvm.log"; exit 1; }

echo "== running the iOS node in the simulator"
IOS_STATUS=0
SIMCTL_CHILD_MERSAL_INTEROP_DIR="$DIR" xcrun simctl spawn "$SIM" "$PWD/$KEXE" \
  --ktest_filter='com.aslan.mersal.interop.IosInteropPeerTest.*' 2>&1 | tee "$DIR/ios.log" || IOS_STATUS=$?
grep -q 'RESULT done' "$DIR/ios.log" || IOS_STATUS=1
# The JVM side waits for iOS; don't let it sit out its timeout after an iOS failure.
[[ $IOS_STATUS -eq 0 ]] || kill $JVM_PID 2>/dev/null || true

JVM_STATUS=0
wait $JVM_PID || JVM_STATUS=$?
trap - EXIT
echo "== JVM side (excerpt)"
grep -E '\[interop-jvm\]|FAILED|PASSED|SKIPPED|BUILD' "$DIR/jvm.log" || true

echo "== iOS exit $IOS_STATUS, JVM exit $JVM_STATUS (logs in $DIR)"
[[ $IOS_STATUS -eq 0 && $JVM_STATUS -eq 0 ]] && echo "INTEROP OK" || { echo "INTEROP FAILED"; exit 1; }
