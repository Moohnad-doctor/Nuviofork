# CineFlow

CineFlow is an Android-first media app fork with its own app identity, player experience, and offline-download workflow. It is built with Kotlin Multiplatform and Compose Multiplatform.

CineFlow is derived from **Nuvio Mobile** and retains the upstream GPL-3.0 attribution. For compatibility during development, sign-in, profiles, addon sync, and cloud settings continue to use the existing Nuvio account service. This does not make CineFlow the upstream Nuvio app.

## Project status

The Android fork is under active development. The development branch is `cineflow-development`; builds and test artifacts are published by [GitHub Actions](https://github.com/Moohnad-doctor/Nuviofork/actions).

## Build from source

```bash
git clone https://github.com/Moohnad-doctor/Nuviofork.git
cd Nuviofork
```

### Android

Android development requires Android Studio and the Android SDK.

```bash
./gradlew :androidApp:assembleFullDebug
```

The full debug build uses the separate package ID `com.cineflow.player.debug`. Release builds use `com.cineflow.player`.

### iOS

The inherited shared project still requires macOS and Xcode to build its iOS target.

```bash
env NUVIO_IOS_DISTRIBUTION=full xcodebuild \
  -project iosApp/iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Debug \
  -sdk iphonesimulator \
  -derivedDataPath build/ios-derived-full-simulator \
  CODE_SIGNING_ALLOWED=NO \
  build
```

## Upstream and license

CineFlow is a fork of [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile). The project is distributed under the [GNU General Public License v3.0](./LICENSE).