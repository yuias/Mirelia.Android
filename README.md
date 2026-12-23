# Mirelia for Android

A local music player for Android that plays files bit-perfect through a USB DAC. The decoding and output core is
written in Rust and shared with [Mirelia](https://github.com/yuias/Mirelia); the app around it is Kotlin and Jetpack
Compose.

![Three screens of Mirelia side by side: the album grid, an album with its track list, and the player](docs/images/screenshots.png)

## Features

- Plays the music on the device, found through Android's media library. FLAC, ALAC, AAC, MP3 and WAV are decoded by the
  app.
- Bit-perfect output to a USB DAC: the file's sample rate and bit depth are sent unchanged, at unity gain. The player
  shows whether the current output is bit-perfect.
- Output rate, bit depth and in-app resampling (r8brain) can be chosen in Settings.
- Gapless playback, shuffle and repeat. The queue is saved and resumed after the app is closed.
- Songs, albums, artists and playlists. M3U files and folders can be linked or imported as playlists.
- Songs, albums and artists can be searched and sorted. The results of a search can be played as a queue.
- Tag text in legacy encodings (Japanese, Chinese, Korean, Cyrillic, Western) can be decoded with a chosen hint.

## Requirements

- An Android 16 (API 36) or later device, arm64. The x86_64 build is for the emulator.
- A USB DAC for bit-perfect output. Without one, the app plays through the normal Android output.

## Installing a release

The APK on the [Releases](https://github.com/yuias/Mirelia.Android/releases) page is unsigned, and Android refuses to
install it as it is. Sign it with your own key first; [Release build](#release-build) shows how to create one.
`apksigner` is in the `build-tools` directory of the Android SDK.

```sh
apksigner sign --ks release.jks --out mirelia.apk Mirelia-<version>-<commit>.apk
adb install -r mirelia.apk
```

## Building

### Prerequisites

- JDK 21
- Android SDK with platform `android-37` and NDK `27.2.12479018`
- Rust (stable, 1.85 or later) with the Android targets, and `cargo-ndk`:
  ```sh
  rustup target add aarch64-linux-android x86_64-linux-android
  cargo install cargo-ndk
  ```

### Build and install

Run these from the repository root. r8brain-free-src is a Git submodule, so clone with `--recurse-submodules` or run
`git submodule update --init` once.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/mirelia.debug.apk
```

The Gradle build compiles the Rust library with `cargo-ndk` and fetches the audio core from its Git repository, so the
first build needs network access and takes a while.

### Release build

A release build is signed with your own key. Android installs an update only when it is signed with the same key, so
keep the keystore and its passwords backed up off the build machine.

1. Create a keystore once. `keytool` ships with the JDK.
   ```sh
   keytool -genkeypair -v -keystore release.jks -alias mirelia -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Give Gradle the credentials in a file `keystore.properties` at the repository root:
   ```properties
   storeFile=release.jks
   storePassword=<keystore password>
   keyAlias=mirelia
   keyPassword=<key password>
   ```
   `storeFile` is relative to the repository root. The environment variables `MIRELIA_KEYSTORE_FILE`,
   `MIRELIA_KEYSTORE_PASSWORD`, `MIRELIA_KEY_ALIAS` and `MIRELIA_KEY_PASSWORD` work as well; a value in the file wins.
   `keystore.properties` and `*.jks` are git-ignored.
3. Raise `versionCode` and set `versionName` in `app/build.gradle.kts`.
4. Build and install:
   ```sh
   ./gradlew assembleRelease
   adb install -r app/build/outputs/apk/release/mirelia.apk
   ```

Without a keystore the APK is `mirelia-unsigned.apk`, which Android refuses to install. The debug build has the
application id suffix `.debug`, so it can be installed next to a release build.

### Publishing a release

Push a tag that equals `versionName`, such as `1.2.3` or `1.2.3-rc.1`. GitHub Actions builds the unsigned APK and
publishes a release with it; a version with a hyphen is marked as a pre-release.

### Tests

```sh
./gradlew :app:testDebugUnitTest
cargo test --manifest-path native/Cargo.toml --workspace
```

Both run on the host. Playback through a real device or USB DAC is not covered by them.

## Usage

1. Start the app and allow access to music. The library is scanned from the device's media store.
2. Pick a song, album, artist or playlist to play.
3. Connect a USB DAC to play bit-perfect. Its rate, bit depth and resampling are under **Settings**.

## License

MIT. See [LICENSE](LICENSE). Third-party code bundled in the app keeps its own license; see
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
