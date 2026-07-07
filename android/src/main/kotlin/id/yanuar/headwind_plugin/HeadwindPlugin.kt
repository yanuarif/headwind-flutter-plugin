package id.yanuar.headwind_plugin

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hmdm.HeadwindMDM
import com.hmdm.MDMService
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Bridges the on-device Headwind MDM SDK to Flutter.
 *
 * A pure [FlutterPlugin]: the host app does not need a custom `Activity`. The
 * SDK is bound with the application context, and config snapshots are pushed
 * back to Dart over the [CHANNEL] method channel.
 *
 * The re-sync scheduling here works around a verified quirk: after a server
 * sync the launcher's `onHeadwindMDMConfigChanged` callback is not reliably
 * delivered to third-party apps, so after [forceUpdateAndResync] we actively
 * re-read `MDMService.Preferences` a few times on a short delay.
 */
class HeadwindPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private val tag = "HeadwindPlugin"

    private var channel: MethodChannel? = null
    private var appContext: Context? = null

    private var knownAttrs: List<String> = emptyList()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val resyncDelaysMs = longArrayOf(800, 1800, 3500, 6000)

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        val methodChannel = MethodChannel(binding.binaryMessenger, CHANNEL)
        channel = methodChannel
        methodChannel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        mainHandler.removeCallbacksAndMessages(null)
        channel?.setMethodCallHandler(null)
        channel = null
        appContext = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "connect" -> {
                knownAttrs = call.argument<List<String>>("attrs") ?: emptyList()
                Log.i(tag, "connect() requested; attrs=$knownAttrs")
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
                Log.i(tag, "connect() returned $connected")
                result.success(connected)
            }
            "refresh" -> {
                val triggered = forceUpdateAndResync()
                Log.i(tag, "refresh() triggered=$triggered")
                result.success(triggered)
            }
            "isManaged" -> result.success(safeBool { HeadwindMDM.getInstance().isManaged })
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
            mainHandler.post {
                channel?.invokeMethod("onMdmSnapshot", emptyMap<String, String>())
            }
        }
    }

    private fun pushSnapshot() {
        val snapshot = readAttrs(knownAttrs)
        Log.i(tag, "pushSnapshot: $snapshot")
        mainHandler.post { channel?.invokeMethod("onMdmSnapshot", snapshot) }
    }

    private fun readAttrs(attrs: List<String>): Map<String, String> =
        attrs.associateWith { attr ->
            try {
                MDMService.Preferences.get(attr, "") ?: ""
            } catch (e: Throwable) {
                ""
            }
        }

    private inline fun safeBool(block: () -> Boolean): Boolean =
        try { block() } catch (e: Throwable) { false }

    private inline fun safeString(block: () -> String?): String? =
        try { block() } catch (e: Throwable) { null }

    companion object {
        private const val CHANNEL = "headwind_plugin/mdm"
    }
}
