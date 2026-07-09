package id.yanuar.headwind_plugin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hmdm.HeadwindMDM
import com.hmdm.MDMService
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Bridges on-device managed configuration to Flutter, from two sources:
 *
 *  1. **The Headwind MDM SDK** (the primary source). The binding to the
 *     on-device `com.hmdm.launcher`, read via `MDMService.Preferences` — a
 *     live AIDL call, so it always returns the launcher's current value.
 *  2. **Android [RestrictionsManager]** (the fallback). Standard managed
 *     configuration / app restrictions delivered by an EMM or DPC. Read with
 *     the application context and re-read on the system
 *     [Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED] broadcast.
 *
 * Resolution per attribute:
 *  - When [preferSdk] is `false` (default), each attribute is read from the SDK
 *    first; any attribute the SDK does not provide falls back to the
 *    restrictions bundle, which covers EMMs other than Headwind.
 *  - When [preferSdk] is `true`, RestrictionsManager is bypassed entirely and
 *    every attribute is read straight from the SDK.
 *
 * A pure [FlutterPlugin]: the host app does not need a custom `Activity`. Both
 * sources use the application context, and config snapshots are pushed back to
 * Dart over the [CHANNEL] method channel.
 *
 * The re-sync scheduling here works around a verified quirk: after a server
 * sync the launcher's `onHeadwindMDMConfigChanged` callback is not reliably
 * delivered to third-party apps, so after [forceUpdateAndResync] we actively
 * re-read a few times on a short delay.
 */
class HeadwindPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private val tag = "HeadwindPlugin"

    private var channel: MethodChannel? = null
    private var appContext: Context? = null

    private var knownAttrs: List<String> = emptyList()

    /** When true, read only from the Headwind SDK and skip RestrictionsManager. */
    private var preferSdk: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private val resyncDelaysMs = longArrayOf(800, 1800, 3500, 6000)

    private var restrictionsReceiver: BroadcastReceiver? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        val methodChannel = MethodChannel(binding.binaryMessenger, CHANNEL)
        channel = methodChannel
        methodChannel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        mainHandler.removeCallbacksAndMessages(null)
        unregisterRestrictionsReceiver()
        channel?.setMethodCallHandler(null)
        channel = null
        appContext = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "connect" -> {
                knownAttrs = call.argument<List<String>>("attrs") ?: emptyList()
                preferSdk = call.argument<Boolean>("preferSdk") ?: false
                Log.i(tag, "connect() requested; attrs=$knownAttrs preferSdk=$preferSdk")
                registerRestrictionsReceiver()
                val ctx = appContext
                val connected = if (ctx == null) {
                    false
                } else {
                    try {
                        HeadwindMDM.getInstance().connect(ctx, eventHandler)
                    } catch (e: Throwable) {
                        Log.e(tag, "connect() threw", e)
                        false
                    }
                }
                // Either source can serve config, but only if it actually has
                // some: `ctx != null` is always true and says nothing about
                // whether this device is managed.
                val usable = connected || (!preferSdk && hasRestrictions())
                Log.i(tag, "connect() sdkConnected=$connected usable=$usable")
                result.success(usable)
            }
            "setPreferSdk" -> {
                preferSdk = call.argument<Boolean>("preferSdk") ?: false
                Log.i(tag, "setPreferSdk=$preferSdk")
                pushSnapshot()
                result.success(true)
            }
            "refresh" -> {
                val triggered = forceUpdateAndResync()
                Log.i(tag, "refresh() triggered=$triggered")
                result.success(triggered)
            }
            "isManaged" -> result.success(
                safeBool { HeadwindMDM.getInstance().isManaged } || hasRestrictions()
            )
            "getAll" -> {
                val attrs = call.argument<List<String>>("attrs") ?: knownAttrs
                knownAttrs = attrs
                result.success(readAttrs(attrs))
            }
            "getDeviceId" -> result.success(
                safeString { HeadwindMDM.getInstance().deviceId }
            )
            else -> result.notImplemented()
        }
    }

    private fun forceUpdateAndResync(): Boolean {
        val triggered = try {
            if (HeadwindMDM.getInstance().isConnected) {
                HeadwindMDM.getInstance().forceConfigUpdate()
                true
            } else {
                false
            }
        } catch (e: Throwable) {
            Log.e(tag, "forceConfigUpdate threw", e)
            false
        }
        // RestrictionsManager values are read synchronously, so a refresh is
        // still worth a snapshot even when the SDK sync could not be triggered.
        pushSnapshot()
        if (triggered) {
            for (delay in resyncDelaysMs) {
                mainHandler.postDelayed({ pushSnapshot() }, delay)
            }
        }
        return triggered
    }

    private val eventHandler = object : HeadwindMDM.EventHandler {
        override fun onHeadwindMDMConnected() {
            Log.i(tag, "onHeadwindMDMConnected")
            pushSnapshot()
        }

        override fun onHeadwindMDMConfigChanged() {
            Log.i(tag, "onHeadwindMDMConfigChanged")
            pushSnapshot()
        }

        override fun onHeadwindMDMDisconnected() {
            Log.i(tag, "onHeadwindMDMDisconnected")
            // The SDK dropped, but RestrictionsManager may still serve config.
            pushSnapshot()
        }
    }

    private fun registerRestrictionsReceiver() {
        val ctx = appContext ?: return
        if (restrictionsReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                Log.i(tag, "application restrictions changed")
                pushSnapshot()
            }
        }
        val filter = IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED)
        try {
            ctx.registerReceiver(receiver, filter)
            restrictionsReceiver = receiver
        } catch (e: Throwable) {
            Log.e(tag, "registerReceiver threw", e)
        }
    }

    private fun unregisterRestrictionsReceiver() {
        val receiver = restrictionsReceiver ?: return
        try {
            appContext?.unregisterReceiver(receiver)
        } catch (e: Throwable) {
            Log.e(tag, "unregisterReceiver threw", e)
        }
        restrictionsReceiver = null
    }

    /** Current app restrictions bundle, or `null` when unavailable. */
    private fun restrictions(): Bundle? {
        val ctx = appContext ?: return null
        return try {
            val rm = ctx.getSystemService(Context.RESTRICTIONS_SERVICE)
                as? RestrictionsManager
            rm?.applicationRestrictions
        } catch (e: Throwable) {
            Log.e(tag, "applicationRestrictions threw", e)
            null
        }
    }

    private fun hasRestrictions(): Boolean =
        restrictions()?.isEmpty == false

    private fun pushSnapshot() {
        val snapshot = readAttrs(knownAttrs)
        Log.i(tag, "pushSnapshot: $snapshot")
        mainHandler.post { channel?.invokeMethod("onMdmSnapshot", snapshot) }
    }

    /**
     * Resolves each attribute, SDK first.
     *
     * `MDMService.Preferences.get` is a live AIDL call into the launcher, so it
     * always reflects what the launcher holds right now. The RestrictionsManager
     * bundle is a system-cached snapshot that only changes when the framework
     * broadcasts [Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED], which the
     * Headwind launcher does not reliably send. Reading restrictions first
     * therefore pins managed devices to a stale value until the launcher is
     * refreshed by hand, so restrictions only fill attributes the SDK omits.
     */
    private fun readAttrs(attrs: List<String>): Map<String, String> {
        val bundle = if (preferSdk) null else restrictions()
        return attrs.associateWith { attr ->
            val fromSdk = readFromSdk(attr)
            if (fromSdk.isNotEmpty()) {
                fromSdk
            } else {
                bundle?.let { readFromBundle(it, attr) }.orEmpty()
            }
        }
    }

    private fun readFromBundle(bundle: Bundle, attr: String): String? {
        if (!bundle.containsKey(attr)) return null
        return try {
            when (val value = bundle.get(attr)) {
                null -> null
                is String -> value
                else -> value.toString()
            }
        } catch (e: Throwable) {
            null
        }
    }

    private fun readFromSdk(attr: String): String =
        try {
            MDMService.Preferences.get(attr, "") ?: ""
        } catch (e: Throwable) {
            ""
        }

    private inline fun safeBool(block: () -> Boolean): Boolean =
        try { block() } catch (e: Throwable) { false }

    private inline fun safeString(block: () -> String?): String? =
        try { block() } catch (e: Throwable) { null }

    companion object {
        private const val CHANNEL = "headwind_plugin/mdm"
    }
}
