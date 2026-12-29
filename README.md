<p><img src="assets/icon.svg" width="26" align="absmiddle" alt=""> &nbsp; KirbyHacks</p>

<img src="assets/wave.svg" width="100%" alt="">

# skim

Reply to Discord notifications without leaving your game.

**Android 10+** &nbsp; / &nbsp; [Install](#install) &nbsp; / &nbsp; [Build](#build) &nbsp; / &nbsp; [Privacy](#privacy)

Skim puts a floating chat bubble over your game. It shows the messages Android delivers and lets you reply when Discord includes a reply action. **It can’t load your chat history.**

<p>
  <img src="assets/recent.png" width="46%" align="top" alt="Recent chats with three fictional conversations, previews and unread counts">
  &nbsp;
  <img src="assets/panel.png" width="46%" align="top" alt="A squad conversation with a transparent background and an inline reply field">
</p>

*Recent chats and the in-game overlay, rendered from Android layouts with fictional messages.*

## Install

**Android 10+ · ARM64** (`arm64-v8a`). Device testing so far is on Android 16.

1. Download the signed APK from [GitHub Releases](https://github.com/KirbyHacks/skim/releases) and open it on your phone, or [build from source](#build).
2. Open **Skim**. Tap **Notification access** and enable Skim notifications, then allow **Display over other apps**.
3. Tap **Start overlay**. When a Discord notification arrives, tap the white bubble to read it.

If Android blocks notification access after sideloading, check **App info → Allow restricted settings**. Only enable this for a build you trust.

**Switching from a debug build?** Android won’t install a release over an app signed with a different key. Uninstalling the debug app clears its settings. You’ll need to grant access again.

## Usage

| To… | Do this |
| --- | --- |
| Switch chats | Tap the white channel title, then choose a conversation in **Recent chats**. |
| Reply | Tap **Reply…**, type, and tap the arrow. If the notification has no reply action, use **Open Discord**. |
| Catch up | Tap **Jump to latest**. The bubble counts new messages while the panel is collapsed. |
| Move the overlay | Drag the white tab or the bubble. The bubble snaps to an edge and remembers its position separately in portrait and landscape. |
| Collapse | Tap **−**. Reopening returns to the same chat while it’s still available. |
| Turn it off | Hold the bubble until it vibrates, then tap **×**. Tap elsewhere to dismiss the ×. You can also tap **Pause overlay** in Skim. |

Images and GIFs use notification attachments first, then supported HTTPS links. A placeholder like “Image” alone doesn’t contain enough information to show a preview.

## Limitations

| If… | What to expect |
| --- | --- |
| Discord doesn’t post a notification | Muted or suppressed messages won’t appear. |
| The reply action changes or expires | Skim may ask you to confirm again or block the send. A handoff to Discord doesn’t confirm delivery. |
| A game blocks overlays or pauses for the keyboard | Skim can’t override that behavior. |
| You use a low-RAM Android 10 device | Android may not allow notification listeners to run. |

## Privacy

**Notification access is broad.** Skim checks for `com.discord` before reading notification content. It doesn’t ask for a Discord login or token. Replies go through Discord’s notification action.

Messages, drafts and reply actions stay in memory. Pausing clears them but leaves Android’s permissions in place. To revoke access, turn Skim off under **Notification access** and **Display over other apps** in Android settings. Skim saves the overlay’s on/off state and display preferences.

Remote image and GIF hosts see your IP address and the requested URL. Screenshots and screen recordings can include visible chats. The vibration permission is used for the long press.

[Privacy and data flow](docs/privacy.md) · [Device tests and known gaps](docs/testing.md)

## Build

Skim uses native Android views in Kotlin and a Rust core connected through JNI. The current build packages ARM64 only.

### Toolchain

- JDK 17 (Temurin 17.0.21.1)
- Gradle 8.9 wrapper, Android Gradle Plugin 8.7.3, Kotlin 2.0.21
- Android SDK platform 35, build-tools 35.0.0
- Android NDK 28.2.13676358 (r28c)
- Rust 1.100.1 with `aarch64-linux-android` and `cargo-ndk` 4.1.2

### Build from source

Set `ANDROID_HOME` (or create a local `local.properties` with `sdk.dir=...`) and `ANDROID_NDK_HOME`. Build the native bridge first:

```sh
rustup target add aarch64-linux-android
cargo install cargo-ndk --locked
cd native
cargo ndk -t arm64-v8a -o ../app/src/main/jniLibs build --release -p slipstream-bridge
cd ..
```

Then build the app:

```sh
./gradlew :app:assembleDebug
```

For a quick USB iteration after the first build, run `bash scripts/run-debug.sh --offline` in Git Bash with the same JDK and SDK. It times the debug build, install and launch separately, targets the single physical USB device, and stops if the ARM64 bridge needs rebuilding. No fixed delays, release packaging or lint in this loop. Omit `--offline` when dependencies are not cached.

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A release-like unsigned build is available with `./gradlew :app:assembleRelease`; it is not signed for distribution. On Windows, use `gradlew.bat` or Git Bash, and make sure the Rust host linker is available (MSVC Build Tools, or the GNU toolchain with MinGW). The generated `app/src/main/jniLibs/` directory is intentionally ignored by Git.

### Checks

```sh
cd native
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --locked
cd ..
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

See [device checks and known gaps](docs/testing.md) for the manual test plan.

## Project layout

- `app/` — Kotlin Android app, native Views, overlay, listener, reply dispatcher and resources.
- `native/core/` — pure Rust bounded reducer with JSON protocol and unit tests.
- `native/bridge/` — JNI `cdylib` exposing `NativeCore`.
- `assets/` — Drift mark, wave banner and a native layout render using fictional messages.
- `docs/` — testing evidence and privacy notes.

## License

[MIT](LICENSE) © KirbyHacks. Skim is an independent project and is not affiliated with Discord Inc.
