import 'dart:async';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

/// Reads per-device managed configuration from Headwind MDM (h-mdm.com).
///
/// Headwind MDM is Android-only: the SDK binds to the on-device
/// `com.hmdm.launcher` app. On non-Android platforms — or on an Android device
/// where the launcher is not installed — [connect] returns `false` and the
/// instance simply contributes no values.
///
/// Typical usage:
///
/// ```dart
/// final mdm = HeadwindMdm(['api_base_url', 'app_color']);
/// mdm.snapshots.listen((values) => print('MDM config: $values'));
/// await mdm.connect();
/// ```
///
/// Config sync has two hops:
///  1. server → device: the launcher pulls config on its own schedule, or on
///     demand via [refresh] (which asks the launcher to re-sync the server).
///  2. launcher → app: whenever the launcher reports a change — and, because
///     that callback is unreliable for third-party apps, on a short schedule
///     after [refresh] — a fresh snapshot is pushed onto [snapshots].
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

  final _snapshots = StreamController<Map<String, String>>.broadcast();

  bool _connected = false;
  bool _observing = false;

  /// [attrs] is the set of Headwind attribute keys to read and stream.
  HeadwindMdm(List<String> attrs, {this.refreshOnResume = true})
    : _attrs = List.unmodifiable(attrs) {
    _channel.setMethodCallHandler(_onNativeCall);
  }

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
