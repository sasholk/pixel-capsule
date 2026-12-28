package dev.pixel.capsule

import android.app.*
import android.content.*
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup.LayoutParams.*
import android.widget.*

val Context.prefs get() = getSharedPreferences("capsule", Context.MODE_PRIVATE)
fun Context.mediaGranted() = getSystemService(NotificationManager::class.java)
    ?.isNotificationListenerAccessGranted(ComponentName(this,SessionAccess::class.java)) == true

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(true)
    }

    override fun onResume() {
        super.onResume()
        val dp = resources.displayMetrics.density
        val pad = (22*dp).toInt()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad,pad*3,pad,pad*3)
        }
        fun line(t: String, size: Float = 16f) {
            list.addView(TextView(this).apply {
                text = t
                textSize = size
                setTextColor(if(size>18) 0xffd6e5a8.toInt() else Color.WHITE)
                setPadding(0,pad,0,pad/2)
            })
        }
        fun action(label: String, run: () -> Unit) {
            list.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { run() }
            }, MATCH_PARENT, WRAP_CONTENT)
        }
        val granted = mediaGranted()
        val service = ComponentName(this,IslandService::class.java)
        val overlay = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { ComponentName.unflattenFromString(it)==service } == true
        line("Pixel Capsule",32f)
        line("0.5   /   YouTube Music",20f)
        line("1. Доступ до сповіщень дає Android змогу показати активні медіасесії. Капсула використовує лише YouTube Music, не зберігає повідомлень і не передає дані в мережу.")
        action(if(granted) "✓ Доступ до сповіщень" else "Відкрити доступ до сповіщень") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        line("2. У спеціальних можливостях вибери Pixel Capsule. Сервіс малює плеєр поверх застосунків без читання екрана.")
        action(if(overlay) "✓ Спеціальні можливості" else "Відкрити спеціальні можливості") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        list.addView(Switch(this).apply {
            text = "Показувати капсулу"
            textSize = 19f
            setPadding(0,pad,0,pad)
            isChecked = prefs.getBoolean("enabled",false)
            isEnabled = isChecked || (overlay && granted)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("enabled",checked).apply() }
        })
        line("Увімкни трек у YouTube Music. Торкнися капсули для розгортання, двічі для паузи. На паузі та у відкритій шторці капсула зникає. Свайп угору згортає. Утримання відкриває налаштування.")
        action("Відкрити демо 0.1") { startActivity(Intent(this,DemoActivity::class.java)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(0xff171912.toInt());addView(list) })
    }
}
