# headwind_plugin

A small, project-agnostic Flutter plugin that reads **per-device managed
configuration from [Headwind MDM](https://h-mdm.com)** and streams it to Dart.

Headwind MDM is **Android-only**. Rather than calling the Headwind server REST
API, the app rides on the on-device SDK that binds to the `com.hmdm.launcher`
app already installed on managed devices. On any other platform — or on an
Android device without the launcher — the plugin degrades cleanly to
"not connected / no values".

## What's inside

- **Dart** `HeadwindMdm` — connect, refresh, read attributes, and a
  `snapshots` stream of `{attr: value}` maps.
- **Android** `HeadwindPlugin` (Kotlin) — a pure `FlutterPlugin` that binds the
  Headwind SDK with the application context and pushes snapshots back to Dart.
  No custom `Activity` required in the host app.
- The Headwind SDK AAR (`android/libs/hmdm-1.1.8.aar`) and the
  `<queries><package android:name="com.hmdm.launcher"/></queries>` manifest
  entry, both bundled so consumers don't have to wire them.

## Usage

```dart
import 'package:headwind_plugin/headwind_plugin.dart';

final mdm = HeadwindMdm(const [
  'api_base_url',
  'app_color',
]);

mdm.snapshots.listen((values) {
  // e.g. {'api_base_url': 'http://localhost', 'app_color': '#4A6F00'}
});

final connected = await mdm.connect(); // false on non-managed devices
```

By default the plugin re-syncs every time the app returns to the foreground
(`refreshOnResume: true`), so values follow the MDM dashboard without an app
restart or a manual "update configuration" tap. Pass `refreshOnResume: false`
to opt out and drive `refresh()` yourself.

### API

| Member | Description |
| --- | --- |
| `HeadwindMdm(attrs, {refreshOnResume = true})` | Watches `attrs`. |
| `Stream<Map<String,String>> snapshots` | Full snapshot on connect and on change. |
| `Future<bool> connect()` | Bind to the launcher; emits the initial snapshot. |
| `Future<bool> refresh()` | Ask the launcher to re-sync the server, then re-read. |
| `Future<bool> isManaged()` | Whether the device is under Headwind management. |
| `Future<String?> getDeviceId()` | Headwind device id, if available. |
| `bool isConnected` | Whether the last `connect()` succeeded. |
| `Future<void> dispose()` | Release observer, channel handler and stream. |

## Consuming from another project

Add it as a path (or git) dependency:

```yaml
dependencies:
  headwind_plugin:
    path: ../headwind_plugin
```

Then `flutter pub get`. The plugin auto-registers — no changes to your
`MainActivity` or `AndroidManifest.xml` are needed.

> **Runtime note.** The SDK is a local `.aar`. It is bundled in the plugin and,
> because the plugin is consumed as a source subproject, ships to the host app's
> runtime classpath automatically. If a host project's Gradle setup does not
> propagate it (you would see a `ClassNotFoundException: com.hmdm.HeadwindMDM`
> at runtime), copy `android/libs/hmdm-1.1.8.aar` into the host's
> `android/app/libs/` and add `implementation files('libs/hmdm-1.1.8.aar')` to
> its `app/build.gradle`.

## License

The `headwind_plugin` source code is licensed under the [MIT License](LICENSE).

### Third-party software

This plugin bundles the **Headwind MDM Android SDK**
([`android/libs/hmdm-1.1.8.aar`](android/libs/hmdm-1.1.8.aar)), which is
licensed separately under the
[Apache License, Version 2.0](android/libs/LICENSE-APACHE-2.0).

> Headwind MDM: Open Source Android Mobile Device Management Software
> Project website: https://h-mdm.com
> Source: https://github.com/h-mdm/hmdm-android
> (c) 2019 Headwind Solutions LLC (http://www.h-sms.com)

Its license and required attribution notice live next to the `.aar` in
[`android/libs/`](android/libs/) — see
[`NOTICE`](android/libs/NOTICE) and
[`LICENSE-APACHE-2.0`](android/libs/LICENSE-APACHE-2.0). Anyone who
redistributes this plugin (or the bundled `.aar`) must keep those two files
intact.

## Notes / gotchas

- `connect()` returns `false` (never throws) when the launcher is absent.
- The launcher's config-changed callback is **not reliable** for third-party
  apps, so `refresh()` re-reads on a short schedule (≈0.8–6 s) after triggering
  a server sync. Duplicate snapshots are cheap; listeners can diff them.
- Attributes left blank in the Headwind dashboard arrive as empty strings —
  callers decide whether to treat blank as "absent".
