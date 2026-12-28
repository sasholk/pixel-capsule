package dev.pixel.capsule

import android.content.*
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.net.Uri

// Observe new output routes only. No scanning, Bluetooth identifiers or device names.
class Connections(private val context: Context, private val changed: (String, LiveItem?) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var listening = false
    private var plugged: Boolean? = null
    private var routes = emptySet<Int>()
    private var driving: Boolean? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (!listening) return
            val source = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            if (source < 0) return
            val previous = plugged
            plugged = source != 0
            if (previous == false && source != 0) {
                val level = Activities.percent(intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
                val title = when (source) {
                    BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Бездротове живлення"
                    BatteryManager.BATTERY_PLUGGED_USB -> "Живлення USB"
                    else -> "Живлення підключено"
                }
                changed("power", LiveItem("power", title, level))
            } else if (previous == true && source == 0) changed("power", null)
        }
    }

    private fun outputs() = manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .orEmpty().filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER }
        .map { it.id }.toSet()

    private val audio = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    private fun refresh() {
        if (!listening) return
        val next = outputs()
        val old = routes
        routes = next
        if (old.isEmpty() && next.isNotEmpty()) {
            changed("audio", LiveItem("audio", "Аудіо підключено", "Bluetooth", short = "BT"))
        } else if (old.isNotEmpty() && next.isEmpty()) changed("audio", null)
    }

    // The provider and broadcast are the public Android Auto contract used by androidx.car.app.
    private val car = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = queryCar()
    }

    private fun queryCar() = Net.run({
        context.contentResolver.query(Uri.parse("content://androidx.car.app.connection"),
            arrayOf("CarConnectionState"), null, null, null)?.use {
            if (it.moveToFirst()) it.getInt(0) else 0
        } ?: 0
    }) { result -> carState(result.getOrDefault(0) != 0) }

    internal fun carState(next: Boolean) {
        if (!listening) return
        val previous = driving
        driving = next
        if (previous == false && next) {
            changed("car", LiveItem("car", "Авто підключено", "Android Auto", short = "Авто"))
        } else if (previous == true && !next) changed("car", null)
    }

    fun start() {
        if (listening) return
        listening = true
        context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        routes = outputs()
        manager?.registerAudioDeviceCallback(audio, Handler(Looper.getMainLooper()))
        context.registerReceiver(car, IntentFilter("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"),
            Context.RECEIVER_EXPORTED)
        queryCar()
    }

    fun stop() {
        if (!listening) return
        listening = false
        context.unregisterReceiver(battery)
        context.unregisterReceiver(car)
        driving = null
        manager?.unregisterAudioDeviceCallback(audio)
        plugged = null
        routes = emptySet()
    }
}
