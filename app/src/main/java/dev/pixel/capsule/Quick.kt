package dev.pixel.capsule

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.roundToInt

class Torch(context: Context, private val changed: () -> Unit) {
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val id = try {
        cameras?.cameraIdList?.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (_: CameraAccessException) { null }
    val available get() = id != null
    var lit = false
        private set
    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != id) return
            lit = enabled
            changed()
        }
    }

    fun start() { if (available) cameras?.registerTorchCallback(callback, null) }
    fun stop() { if (available) cameras?.unregisterTorchCallback(callback) }
    fun toggle() {
        try { cameras?.setTorchMode(id ?: return, !lit) } catch (_: CameraAccessException) { }
    }
}

class QuickActivity : OliveActivity() {
    private var light: Button? = null
    private val torch: Torch by lazy {
        Torch(this) { light?.text = if (torch.lit) "Вимкнути ліхтарик" else "Ліхтарик" }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show {
            line("Швидкі дії", 22f, mainText)
            if (Clocks.items(this@QuickActivity).none { it.kind == "timer" }) row().apply {
                for ((label, seconds) in listOf("1:30" to 90, "3 хв" to 180, "5 хв" to 300)) button(label) {
                    Clocks.startTimer(this@QuickActivity, seconds)
                    finish()
                }
            }
            button("Тренування") {
                startActivity(Intent(this@QuickActivity, GymActivity::class.java))
                finish()
            }
            if (torch.available) light = button("Ліхтарик") { torch.toggle() }
            Shelly.plugs(prefs.getString("plugs", null)).forEach { plug(it) }
            if (Grid.configured(this@QuickActivity)) {
                line("Світло", 18f, mainText)
                val status = line(Grid.today(this@QuickActivity))
                Grid.refresh(this@QuickActivity) { status.text = Grid.today(this@QuickActivity) }
            }
            button("Налаштування") {
                startActivity(Intent(this@QuickActivity, MainActivity::class.java))
                finish()
            }
        }
        torch.start()
    }

    private fun LinearLayout.plug(plug: Plug) {
        lateinit var switch: PlugSwitch
        val control = button(plug.name) { switch.press() }
        switch = PlugSwitch(plug) {
            control.isEnabled = !switch.busy
            control.text = "${plug.name} · " + if (switch.busy) "…" else switch.state?.let {
                (if (it.on) "увімкнено" else "вимкнено") +
                    (it.watts?.let { w -> " · ${w.roundToInt()} Вт" } ?: "")
            } ?: "немає даних"
        }
        switch.read()
    }

    // Reopening must read plugs and timers again, never act on an old picture.
    override fun onStop() {
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        torch.stop()
        super.onDestroy()
    }
}
