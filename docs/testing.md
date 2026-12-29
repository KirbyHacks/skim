# Testing and verification

This file records what was actually run and what remains unverified. It is not a claim that every Android version or Discord notification shape has been tested.

## Automated checks

Run from the repository root unless noted.

```sh
cd native
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --locked
cd ..
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

Last local run on 2026-12-28:

- Rust: 30 core tests and 2 bridge tests passed; fmt and clippy passed.
- Kotlin/JVM: 48 tests passed (Json 5, NotificationMapper 19, MediaLinks 3, ActionRegistry/ReplyDispatcher 7, OverlayGeometry 9, Preferences 5).
- Android lint: 0 errors, 25 warnings.
- Quick USB loop: `bash scripts/run-debug.sh --offline` after building the native library. A changed build took 5.4 s, installation 1.7 s and activity launch 1.0 s. The separate JVM/lint/unsigned release run took 51.7 s. Activity launch does not mean the system listener has connected.
- Review-fix checks: route-bound drafts and taps reject removal/revision/source changes without dispatching; opaque IDs keep whitespace and long-key variants distinct; evicted source IDs are returned by Rust and purged from Kotlin routes; adapter clear paths were added and inspected.
- Second review fixes: session-wide revisions continue across removal/eviction; edits preserve a stale draft route; Send requires a fresh UI draft version after confirmation; reducer-error teardown resets and destroys the native core so the old session is rejected.
- Progress-filter fix: Discord normal chat notifications include `android.progress=0` and `android.progressMax=0`; only indeterminate or positive progress is treated as a progress notification.
- One-tap send fix: draft creation now publishes its draft version immediately, so a fresh draft does not require a stale-confirmation tap.
- Debug APK: built, arm64-v8a native library packaged.
- Release-like APK: built unsigned, R8 minify and resource shrink, arm64-v8a native library packaged, debug activity and debug reply receiver absent from the merged release manifest.
- Native library: ELF `LOAD` segments aligned to `0x4000` (16 KiB) with NDK r28c.

## Physical device checks

Device: Android 16 (API 36), arm64-v8a, 900×2030 at 400 dpi. Discord 359.24 Stable installed. Real Discord DM notifications were received during the progress-filter check; no real reply was sent. The debug fixtures were used for the other UI and reply-path checks. The device checks below were run on the earlier debug build unless noted; the earlier review-fix build was installed and checked for the stale-revision send path and Stop. The second review build was installed and checked for the stale-edit confirmation path and Stop. The progress-filter build was installed and verified with a real Discord DM notification.

Verified on device:

- Landscape HUD update: the hidden bubble showed 1 then 2 on two single-message updates from the same source. Recent chats and the selected conversation both moved by header drag. Reopening restored the same conversation and position. After scrolling to the oldest row, a newer replacement appeared at the bottom; another update while collapsed showed a badge, then reopening showed the latest row and cleared the badge.
- **Feed public Tenor link** resolved the share page to a GIF without any local attachment. On the phone the GIF was visible and the overlay advanced 53 frames with the background activity unchanged. The host resolver returned 3,235,551 GIF89a bytes. A separate GIPHY example returned 404 and a Klipy share page returned 403; availability depends on the provider.
- Scoped `RecentChatsTest` and `HudTest` run passed all three tests, with unchanged app preferences. The release APK passed 16 KiB ZIP alignment verification; the merged manifest includes `INTERNET` for previews and no debug fixture provider.
- Final keyboard build: 47 JVM tests, lint (0 errors, 24 warnings), and the unsigned R8/resource-shrunk release build passed. The release manifest still contains only `SYSTEM_ALERT_WINDOW`, `INTERNET`, `VIBRATE` and AndroidX's signature permission; no debug fixture provider is packaged.
- Animation pass: added native bubble press/entrance/badge/snap, panel entrance/exit, page transition, message/recent-row entrances, badge pops, send alpha and new-message chip transitions. After device feedback, panel and chip hide transitions were changed to a simple fade without translation or scale. The debug build was installed on the phone; opening and collapsing the panel returned to the bubble with the overlay still enabled and no crash logged.
- Screenshot/image pass: removed `FLAG_SECURE` from overlay windows; `screencap` produced a 900×2030 PNG while the overlay was active. Added static image attachments and direct image links alongside GIFs; the debug fixture now includes a bundled PNG and GIF. The debug build installed and the fixture injected without a crash.
- Close/jump pass: removed the panel close animation so collapse is immediate and suppresses the bubble entrance; the “Jump to latest” chip now uses the same reliable bottom scroll as new-message handling and stays available whenever the feed is not at the bottom. The panel window is now removed before clearing its adapters, preventing the header/footer from sliding down as the wrap-content window shrinks. Installed debug build; opening and collapsing returned to the bubble with the overlay still enabled.
- Long-press/close pass: removed the panel’s “Turn off overlay” button; long-pressing the pill vibrates and shows an X window beside it, tapping elsewhere hides the X, and tapping the X disables the overlay. The home power button now uses an oval ripple instead of the square borderless foreground. The panel close animation reverses the opening animation (alpha, 10dp translation and 0.98 scale) and the close path no longer resets the panel before removal. Installed debug build; verified long-press shows the X, outside tap hides it, X tap disables the overlay, and the close animation was captured at 10× animator scale with no flash before the bubble returned. 48 JVM tests, lint (0 errors, 25 warnings) and the unsigned release build passed.
- Recent chats close regression: the 10× check missed a three-frame white tab flash at normal speed. Sampling a narrow vertical strip through the tab showed brightness jumping from 59 to 240 before reaching the background (16). After deferring window removal to the next animation frame, three normal-speed runs reached background without a rebound and returned to the bubble.
- Home screen renders the Echo layout with the Drift mark, power button, permission rows and status.
- Notification access and overlay access can be granted; enabling starts the listener and shows the white Drift pill.
- Bubble drag moves the pill, snaps to the nearest edge and persists its position.
- Tap expands to the Drift HUD panel; minus collapses back to the pill.
- Waiting state shows “Waiting for a Discord notification.”
- Synthetic squad, long-name, non-Latin, emoji, multiline and long-URL messages render; group-summary and progress fixtures are ignored.
- Recent chats list shows two threads with local unread counts; selecting a thread opens reading view.
- No-reply state shows **Open Discord** instead of a composer.
- Debug reply fixture: tapping the composer requests focus, opens the keyboard, resizes the panel above the IME, accepts text and dispatches through `RemoteInput.addResultsToIntent` to the debug receiver. The debug receiver recorded the sent text in the test run; the final debug receiver writes only receipt and length, not the text. The action was invalidated after handoff; the transient “Reply handed to Discord” notice was later removed.
- Landscape keyboard (2030×900): the original build reported `mIsFullscreen=true` while the keyboard was open. With the compact composer, the same keyboard reported `mInputShown=true` and `mIsFullscreen=false`. Its top was at y=400 and the HUD ended at y=390. A text message and inline reply stayed visible. One Back restored the panel, header and non-focusable window in both text and GIF fixtures.
- Portrait and landscape rotation keep the overlay on-screen and resize the panel.
- Screen off removes the overlay window.
- Turning the overlay off removes the window and persists the off state; relaunching does not auto-start.
- Review-fix build: feeding the reply fixture again while a draft existed marked the draft stale; the first Send did not dispatch, the second Send dispatched and the debug receiver recorded `received=true length=10`; Stop removed the overlay and the home screen showed Paused.
- Second review build: a repeat tap reached the local debug receiver (`received=true length=10`); Stop removed the overlay and the home screen showed Paused. Editing after the revision change was checked separately on the host.
- Progress-filter build: a real Discord DM notification appeared in Skim; tapping the bubble opened the panel, selecting the thread opened reading view, and tapping the composer focused the reply field. No real reply was sent.
- One-tap send build: the tap inside the visible Send bounds reached the local receiver (`received=true length=6`).
- Transparent HUD: the `# camp` fixture passed an Android MessagingStyle notification through the extractor. Two incoming rows showed photos and `Mika:`; the matching self row showed only the body. The local GIF was visible at 360×195 px after the feed height fix. With the conversation idle, rendered frames increased by 26 while the underlying activities' frame counts stayed constant. Tapping the channel title returned to Recent chats.
- Three instrumented tests passed, including the transparent layout/self-label and animated fixture checks. The existing preferences test clears app preferences; use a disposable device for the whole suite. On the USB phone, instrumentation left notification access enabled but the listener disconnected. After restoring the portrait anchor and relaunching the installed debug build, the service was bound, the home screen showed Overlay active and the secure pill was back at the top right without changing system grants.

Not verified on device:

- Real Discord channel grouping, real sender pictures, readable GIF attachments, self identification and reply delivery. A real DM was received, but it does not establish the other cases.
- Android 10 / API 29 fallback path.
- Android 12+ obscured-touch behavior in a real game.
- Lock/unlock recovery with a secure lock screen (the test phone was locked with a PIN after the screen-off check).
- x86_64 emulator run; only arm64-v8a native library is built.
- TalkBack, large-font, RTL and high-contrast checks.
- Memory, CPU, frame-time and battery measurements. No performance numbers are claimed.

## Debug fixtures

Debug builds expose `DebugActivity` with synthetic notifications only. The debug reply fixture uses a debug-only `PendingIntent` to `DebugReplyReceiver`; it never contacts Discord. Release builds exclude both.

Use **Feed avatar and GIF thread** to exercise Android's sender, self and local attachment paths. The GIF is a bundled animation exposed through a debug-only private content provider. The test does not imply Discord grants access to the same data. To run only the HUD instrumentation tests with both debug APKs installed, use `adb -d shell am instrument -w -e class dev.rlow.slipstream.HudTest dev.rlow.slipstream.test/androidx.test.runner.AndroidJUnitRunner`. Adding `-e exportFixture true` before the runner writes only the synthetic layout to `cache/fixture-panel.png` in the debug app.

## Manual release checklist

1. On a physical phone with Discord, send a harmless test message in a DM and a channel mention. Confirm the notification appears in Skim with the right title and body.
2. Confirm reply availability matches the system notification shade. Send a reply and verify it appears in Discord on another device or the test conversation.
3. Remove or replace the notification between typing and sending; confirm sending is blocked and the draft remains.
4. Test two conversations with the same display name; confirm they remain separate.
5. Lock/unlock, revoke notification access while the overlay is open, and rotate while typing.
6. Run the memory/CPU protocol in the implementation plan and record actual numbers.
