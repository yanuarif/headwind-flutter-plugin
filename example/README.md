# headwind_plugin example

This example app demonstrates the `HeadwindMdm` API on Android.

It watches these managed configuration keys:

- `api_base_url`
- `app_color`
- `route_auto_sync_time`

Run it with:

```sh
flutter run
```

For a real managed-device test, configure those keys for the example package:

```text
com.example.headwind_plugin_example
```

The app shows connection state, managed-device state, Headwind device id, the
latest config snapshot, a manual refresh action, and a switch for SDK-only mode.
