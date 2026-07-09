/// Flutter bridge to Android per-device managed configuration.
///
/// Reads from Android `RestrictionsManager` (primary) with the Headwind MDM
/// (h-mdm.com) SDK as a fallback, and a `preferSdk` toggle to use the SDK
/// exclusively. See [HeadwindMdm] for the full API.
library;

export 'src/headwind_mdm.dart';
