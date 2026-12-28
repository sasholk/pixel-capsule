package dev.pixel.capsule

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class ActivityTest {
    @Test fun routeLifecycle() {
        val context = RuntimeEnvironment.getApplication()
        val audio = shadowOf(context.getSystemService(AudioManager::class.java)!!)
        val device = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        val events = mutableListOf<String?>()
        val listener = Connections(context) { k, item -> if (k == "audio") events.add(item?.value) }
        val main = shadowOf(Looper.getMainLooper())
        listener.start()
        main.idle()
        check(events.isEmpty())
        audio.addOutputDevice(device, true)
        main.idle()
        check(events == listOf("Bluetooth"))
        audio.removeOutputDevice(device, true)
        main.idle()
        check(events == listOf("Bluetooth", null))
        listener.stop()
        audio.addOutputDevice(device, true)
        main.idle()
        check(events.size == 2)
    }

    @Test fun independentClocks() {
        val context = RuntimeEnvironment.getApplication()
        val main = shadowOf(Looper.getMainLooper())
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 1)
        Clocks.startTimer(context, 3)
        Clocks.startWatch(context)
        main.idleFor(1, TimeUnit.SECONDS)
        Clocks.action(context, "watch", "toggle")
        main.idleFor(3, TimeUnit.SECONDS)
        val items = Clocks.items(context)
        check(items.single { it.kind == "timer" }.finished)
        check(items.single { it.kind == "watch" }.value == "00:01")
        Clocks.action(context, "timer", "toggle")
        check(Clocks.items(context).first().value == "00:03")
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 2)
        check(Clocks.items(context).isEmpty())
    }
}
