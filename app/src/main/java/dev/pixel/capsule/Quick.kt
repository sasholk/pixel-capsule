package dev.pixel.capsule

import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.roundToInt

class QuickActivity : OliveActivity() {
    private val cameras by lazy { getSystemService(CameraManager::class.java) }
    private var torch: Button? = null
    private var lit = false
    private var flashId: String? = null
    private val torchState = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != flashId) return
            lit = enabled
            torch?.text = if (enabled) "Вимкнути ліхтарик" else "Ліхтарик"
        }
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
            flashId = flash()
            flashId?.let { id ->
                torch = button("Ліхтарик") {
                    try { cameras?.setTorchMode(id, !lit) } catch (_: CameraAccessException) { }
                }
            }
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
        cameras?.registerTorchCallback(torchState, null)
    }

    private fun flash() = try {
        cameras?.cameraIdList?.firstOrNull {
            cameras?.getCameraCharacteristics(it)?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (_: CameraAccessException) { null }

    private fun LinearLayout.plug(plug: Plug) {
        var state: PlugState? = null
        lateinit var control: Button
        fun request(work: () -> PlugState) {
            control.isEnabled = false
            control.text = "${plug.name} · …"
            Net.run(work) { result ->
                state = result.getOrNull()
                control.isEnabled = true
                control.text = "${plug.name} · " + (state?.let {
                    (if (it.on) "увімкнено" else "вимкнено") +
                        (it.watts?.let { w -> " · ${w.roundToInt()} Вт" } ?: "")
                } ?: "немає даних")
            }
        }
        // With no confirmed state a tap only re-reads the device.
        control = button(plug.name) {
            val known = state
            request { if (known == null) Shelly.status(plug) else Shelly.set(plug, !known.on) }
        }
        request { Shelly.status(plug) }
    }

    // Reopening must read plugs and timers again, never act on an old picture.
    override fun onStop() {
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        cameras?.unregisterTorchCallback(torchState)
        super.onDestroy()
    }
}
