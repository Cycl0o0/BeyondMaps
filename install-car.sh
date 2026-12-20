#!/usr/bin/env bash
# Installs BeyondMaps over USB in such a way that Android Auto accepts it (README.md, "Android Auto").
#
# Android Auto opens a navigation app only when Android has it down as coming from Google Play. That is written when the
# app is installed, by the phone's own installer: `adb install` cannot write it, and takes it away. The app's data stays.
#
#   ./install-car.sh               the final build already made
#   ./install-car.sh path.apk      another one
set -e
cd "$(dirname "$0")"
apk=${1:-app/build/outputs/apk/release/app-release.apk}
[ -f "$apk" ] || { echo "No APK at $apk. Build it with ./gradlew :app:assembleRelease"; exit 1; }
sdk=${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null)}
aapt=$(ls -d "$sdk"/build-tools/*/aapt2 2>/dev/null | tail -1)
[ -x "$aapt" ] || { echo "No aapt2 found: set ANDROID_HOME to the Android SDK."; exit 1; }
app=$("$aapt" dump packagename "$apk")
# The folder of bug reports of the "Shell" app: adb may write there, and what it holds can be handed to the installer.
shelf=/data/user_de/0/com.android.shell/files/bugreports
since() { adb shell dumpsys package "$app" | grep -m1 lastUpdateTime || true; }

before=$(since)
# The installer reads the file when its question is answered: the file stays until then. A copy left by an earlier run goes.
adb shell "rm -f $shelf/beyondmaps-car.apk" || true
adb push "$apk" /data/local/tmp/beyondmaps-car.apk > /dev/null
adb shell "cp /data/local/tmp/beyondmaps-car.apk $shelf/beyondmaps-car.apk; rm -f /data/local/tmp/beyondmaps-car.apk"
adb shell am start --display 0 -n com.google.android.packageinstaller/com.android.packageinstaller.InstallStart -a android.intent.action.INSTALL_PACKAGE \
	-d content://com.android.shell/bugreports/beyondmaps-car.apk -t application/vnd.android.package-archive --grant-read-uri-permission \
	--es android.intent.extra.INSTALLER_PACKAGE_NAME com.android.vending --es android.intent.extra.REFERRER_NAME android-app://com.android.vending \
	--ez android.intent.extra.NOT_UNKNOWN_SOURCE true --ei android.intent.extra.INSTALL_REASON 1 > /dev/null
echo "On the phone: \"Update\" (or \"Install\"). Play Protect may offer to send the app to Google for a scan: the APK holds"
echo "your API keys. \"More details\", then \"Install without scanning\", keeps it on the phone."
for _ in $(seq 1 150); do
	sleep 2
	[ "$(since)" != "$before" ] && break
done
if [ "$(since)" = "$before" ]; then
	echo "Nothing was installed yet. The question is still on the phone and still works; the file stays there too, until the next ./install-car.sh."
	exit 1
fi
adb shell "rm -f $shelf/beyondmaps-car.apk"
if adb shell dumpsys package "$app" | grep -q 'installerPackageName=com.android.vending' && adb shell dumpsys package "$app" | grep -q 'initiatingPackageName=com.google.android.packageinstaller'; then
	echo "Installed. Android Auto will accept it."
else
	echo "Installed, but without the mark: Android Auto will not open it. Run this again."
	exit 1
fi
