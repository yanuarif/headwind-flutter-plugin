import 'dart:async';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

/// Reads per-device managed configuration on Android, from two sources.
///
/// 1. **Android `RestrictionsManager`** — standard managed configuration / app
///    restrictions delivered by an EMM or DPC (Headwind MDM included, when it
///    pushes app restrictions). This is the primary source.
/// 2. **The Headwind MDM SDK** — the on-device binding to `com.hmdm.launcher`.
///    Used as a fallback for any attribute `RestrictionsManager` does not
///    provide, or — with [preferSdk] — as the sole source.
///
/// Both are Android-only. On non-Android platforms [connect] returns `false`
/// and the instance contributes no values.
///
/// Resolution per attribute:
///  - When [preferSdk] is `false` (default), each attribute is read from
///    `RestrictionsManager` first and falls back to the SDK when the
///    restrictions bundle omits it.
///  - When [preferSdk] is `true`, `RestrictionsManager` is bypassed and every
///    attribute is read straight from the SDK — this plugin's previous
///    behaviour. Flip it at runtime with [setPreferSdk].
///
/// Typical usage:
///
/// ```dart
/// final mdm = HeadwindMdm(['api_base_url', 'app_color']);
/// mdm.snapshots.listen((values) => print('MDM config: $values'));
/// await mdm.connect();
/// ```
///
/// Config sync has two hops for the SDK source:
///  1. server → device: the launcher pulls config on its own schedule, or on
///     demand via [refresh] (which asks the launcher to re-sync the server).
///  2. launcher → app: whenever the launcher reports a change — and, because
///     that callback is unreliable for third-party apps, on a short schedule
///     after [refresh] — a fresh snapshot is pushed onto [snapshots].
///
/// `RestrictionsManager` values are read synchronously and also refresh
/// whenever the system broadcasts a restrictions change.
///
/// By default the instance also re-syncs every time the app returns to the
/// foreground (see [refreshOnResume]), so app values follow the MDM dashboard
/// without a restart and without a manual "update configuration" tap.
class HeadwindMdm with WidgetsBindingObserver {
  /// Method channel shared with the native `HeadwindPlugin`.
  static const MethodChannel _channel = MethodChannel('headwind_plugin/mdm');

  /// The MDM attribute keys this instance reads and watches.
  final List<String> _attrs;

  /// When `true` (default) the instance re-syncs on app foreground.
  final bool refreshOnResume;

  /// When `true`, read only from the Headwind SDK and skip `RestrictionsManager`.
  bool _preferSdk;

  final _snapshots = StreamController<Map<String, String>>.broadcast();

  bool _connected = false;
  bool _observing = false;

  /// [attrs] is the set of Headwind attribute keys to read and stream.
  ///
  /// Set [preferSdk] to `true` to read config exclusively from the Headwind
  /// SDK, bypassing `RestrictionsManager`. It can also be flipped after
  /// connecting via [setPreferSdk].
  HeadwindMdm(
    List<String> attrs, {
    this.refreshOnResume = true,
    bool preferSdk = false,
  }) : _attrs = List.unmodifiable(attrs),
       _preferSdk = preferSdk {
    _channel.setMethodCallHandler(_onNativeCall);
  }

  /// Whether config is read straight from the Headwind SDK, bypassing
  /// `RestrictionsManager`.
  bool get preferSdk => _preferSdk;

  /// Emits a full `{attr: value}` snapshot on connect and on every change.
  ///
  /// Absent/blank attributes are still present in the map as empty strings;
  /// callers decide how to treat them.
  Stream<Map<String, String>> get snapshots => _snapshots.stream;

  /// Whether the last [connect] succeeded (launcher present and bound).
  bool get isConnected => _connected;

  /// Binds to the Headwind launcher and emits the initial snapshot.
  ///
  /// Returns `false` (without throwing) on non-Android platforms, when the
  /// launcher is absent, or when the plugin is not registered.
  Future<bool> connect() async {
    if (!Platform.isAndroid) return false;
    try {
      final connected = await _channel.invokeMethod<bool>('connect', {
        'attrs': _attrs,
        'preferSdk': _preferSdk,
      });
      _connected = connected ?? false;
      if (_connected) {
        final initial = await _getAll();
        if (initial.isNotEmpty) _snapshots.add(initial);
        _startObservingLifecycle();
      }
      return _connected;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  /// Asks the launcher to re-sync the server, then re-reads on a short schedule.
  ///
  /// Refreshed values arrive later through [snapshots]; this only kicks it off.
  Future<bool> refresh() async {
    if (!Platform.isAndroid) return false;
    try {
      return await _channel.invokeMethod<bool>('refresh') ?? false;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }

  /// Toggles whether config is read from the Headwind SDK only ([preferSdk]).
  ///
  /// When `true`, `RestrictionsManager` is bypassed; when `false`, restrictions
  /// win with the SDK as a per-attribute fallback. A fresh snapshot reflecting
  /// the new mode is pushed onto [snapshots].
  Future<bool> setPreferSdk(bool value) async {
    _preferSdk = value;
    if (!Platform.isAndroid) return false;
    try {
      return await _channel.invokeMethod<bool>('setPreferSdk', {
            'preferSdk': value,
          }) ??
          false;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }

  /// Whether the device is currently under Headwind management.
  Future<bool> isManaged() async {
    if (!Platform.isAndroid) return false;
    try {
      return await _channel.invokeMethod<bool>('isManaged') ?? false;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }

  /// The Headwind device id, or `null` if unavailable.
  Future<String?> getDeviceId() async {
    if (!Platform.isAndroid) return null;
    try {
      return await _channel.invokeMethod<String>('getDeviceId');
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
  }

  Future<Map<String, String>> _getAll() async {
    try {
      final result = await _channel.invokeMethod<Map<dynamic, dynamic>>(
        'getAll',
        {'attrs': _attrs},
      );
      return _coerceStringMap(result);
    } on PlatformException {
      return const {};
    } on MissingPluginException {
      return const {};
    }
  }

  Future<dynamic> _onNativeCall(MethodCall call) async {
    if (call.method == 'onMdmSnapshot') {
      _snapshots.add(_coerceStringMap(call.arguments as Map?));
    }
    return null;
  }

  void _startObservingLifecycle() {
    if (!refreshOnResume || _observing) return;
    WidgetsBinding.instance.addObserver(this);
    _observing = true;
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      // Fire and forget — refreshed values arrive via [snapshots].
      unawaited(refresh());
    }
  }

  static Map<String, String> _coerceStringMap(Map<dynamic, dynamic>? raw) {
    if (raw == null) return const {};
    return raw.map((key, value) => MapEntry('$key', '${value ?? ''}'));
  }

  /// Releases the lifecycle observer, channel handler and snapshot stream.
  Future<void> dispose() async {
    if (_observing) {
      WidgetsBinding.instance.removeObserver(this);
      _observing = false;
    }
    _channel.setMethodCallHandler(null);
    await _snapshots.close();
  }
}
