# Privacy and data flow

Skim is a notification mirror, not a Discord client. It does not sign in, use a bot token, call Discord APIs or open a WebView.

## What Android gives it

Notification access is a broad OS grant. The listener checks the package name and current Android user before reading notification extras. It only accepts the exact package `com.discord`.

For accepted notifications, the listener reads the notification key, shortcut id, title, conversation title, text, `MessagingStyle` message entries, timestamps, group/ongoing/progress flags and reply/content actions. It ignores group summaries, ongoing or foreground notifications, progress notifications and non-chat categories. It does not read notifications from other packages. The Rust bridge receives opaque SHA-256-derived source and thread IDs rather than raw notification keys or shortcut IDs.

## What stays in memory

Messages, sender names, thread titles, previews, drafts, unread counts, notification keys and live `PendingIntent`/`RemoteInput` objects live in the app process only. They are cleared when the overlay is turned off, the screen turns off or locks, notification access is lost, the listener disconnects, or the process ends.

The Rust core keeps a bounded copy of the same data: at most 12 threads, 40 rows per thread, 200 rows globally and 256 KiB of retained message text. It has no network, database, file storage or timer loop.

Android also supplies sender identity and, sometimes, a `Person` icon, a conversation's large icon, or a `MessagingStyle` image/GIF attachment. Inline bitmap icons are reduced to 56×56. Local `content://` avatar and image/GIF references stay on Android, outside Rust. Visible rows decode media off the UI thread (256 KiB for avatar files, 4 MiB for images/GIFs, at most 2 megapixels before scaling). Offscreen animations stop. The app does not query profiles. The selected chat is remembered in memory across collapse, not stored in preferences.

## What is persisted

SharedPreferences stores only:

- whether the overlay is enabled;
- the bubble edge and normalized height for portrait and landscape;
- the panel height fraction for portrait and landscape.

No message text, sender, title, draft, notification key or reply action is written to preferences or files. `allowBackup` is false and data extraction rules exclude app data from backup and device transfer. View state restoration is not used for message content.

## Screenshots and logs

Overlay windows do not set `FLAG_SECURE`, so Android screenshots and screen recordings can include the overlay. Treat captured images as containing chat content. The repository image is an offline render of fictional rows, not a screen capture. The debug media test copies a bundled animation and image into the app cache for its private fixture provider. Release builds exclude the fixture provider, fixtures, debug activity, synthetic event source and debug reply receiver. The app does not log message bodies.

## Network and permissions

The release manifest requests `SYSTEM_ALERT_WINDOW`, `INTERNET` and `VIBRATE` (plus AndroidX's signature-level `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`). `VIBRATE` is used only for the pill long-press feedback. There is no `POST_NOTIFICATIONS`, storage, accessibility, usage-access or boot-receiver permission. The only package-visibility query is the exact `com.discord` package, used for the Open Discord fallback.

When a chat row is displayed, Skim tries a local image/GIF first. If missing or unreadable, it can fetch an HTTPS image/GIF URL from that notification, including the public preview image of a Tenor, GIPHY or Klipy share page. The app checks each destination against the provider and Discord CDN allowlist, including redirects and preview metadata. It does not request arbitrary sites, upload other message text, use account credentials, or store downloads on disk. The host sees the IP address, request time and requested URL including its query string. A sender could use a unique supported link to infer a view. The app does not fetch history or resolve a missing attachment through Discord APIs.

## Revoking access

Turning the overlay off stops processing and removes windows, but it does not revoke Android's notification access. Revoke it in system settings under Notification access, or clear app data/uninstall the app.
