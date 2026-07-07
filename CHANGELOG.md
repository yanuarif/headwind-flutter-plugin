## 0.1.0

- `HeadwindMdm` Dart API: `connect`, `refresh`, `isManaged`, `getDeviceId`,
  `snapshots` stream, and opt-out foreground auto-refresh (`refreshOnResume`).
- Android `HeadwindPlugin`: pure `FlutterPlugin` binding the Headwind MDM SDK
  with the application context; bundles the SDK AAR and the launcher `<queries>`
  manifest entry.
