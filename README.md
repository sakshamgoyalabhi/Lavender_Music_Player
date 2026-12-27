# Haze — Smoky Lavender Edition

Native Android local music player, created from the Haze web design. It uses Java and Android platform APIs without third-party SDKs or network permission.

## App Screenshots

<p align="center">
  <img src="./Lavender%20Music%20Home.jpg" width="200">
  <img src="./Lavender%20Music%20lab.jpg" width="200">
  <img src="./Lavender%20Music%20Fav.jpg" width="200">
  <img src="./Lavender%20Music%20Setting.jpg" width="200">
</p>

## Features

- Dark Smoky Lavender interface with original generated-by-code artwork, and embedded album art when present.
- Android system picker for importing one or multiple local audio files. Persistable document permissions and metadata are stored locally.
- Local library, album grouping, favorites, queue, search, shuffle, repeat, and playback-seek/volume controls.
- Native MediaPlayer, audio focus, headphone-unplug handling, media-session and foreground playback notification.
- Five tonal EQ controls and presets backed by Android's device audio equalizer, where supported.
- No songs included. Supply your own local audio files. Codec support varies by device.

Long-press any library track to remove it without deleting the underlying file. The equalizer page also contains a clear-library option.

## Package

- Application ID: com.saksham.haze
- Version: 1.0 (versionCode 1)
- Minimum Android version: Android 8.0 / API 26
- Target: Android 16 / API 36

## Build in Android Studio

1. Extract this source project and open its root directory in Android Studio.
2. Install Android SDK Platform 36 and use a Gradle-compatible JDK (17 is suitable for the Android Gradle Plugin).
3. Sync the project; the initial Android Gradle Plugin download requires Internet access.
4. Select Build \> Build Bundle(s) / APK(s) \> Build APK(s).
5. For a store release, use your own release signing key. The supplied APK is development-signed, not a production Play Store release.

## Build offline with installed SDK tools (Linux)

The accompanying build-apk.sh uses aapt2, javac, d8, zipalign and apksigner. No Gradle download is required.

```
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_HOME="/opt/android-studio/jbr"
./build-apk.sh
```

It selects API 36 stubs when installed, otherwise the newest available platform. The script signs a local development APK using a newly generated test keystore (kept in build/), and verifies APK signatures and alignment. Keep that key if you intend to install later updates of your locally built development APK. The original delivery's signing key is not included.

## Verification

The supplied APK was successfully compiled, zip-aligned and verified using Android SDK Build Tools 36.0.0 with the available Android 37 platform stubs, targeting API 36. Device/emulator runtime playback and UI rendering have not been verified; test on a real phone before distribution. Equalizer behavior and codec availability vary by device.

# Lavender\_Music\_Player



