package dev.pixel.capsule

import android.app.Activity
import android.app.NotificationManager
import android.content.*
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.view.inputmethod.InputMethodManager
import android.widget.*

val Context.prefs get() = getSharedPreferences("capsule", Context.MODE_PRIVATE)
fun Context.mediaGranted() = getSystemService(NotificationManager::class.java)
    ?.isNotificationListenerAccessGranted(ComponentName(this,SessionAccess::class.java)) == true

class MainActivity : Activity() {
    private val olive = 0xffd6e5a8.toInt()
    private val surface = 0xff21241d.toInt()
    private val inner = 0xff34392d.toInt()
    private val mainText = 0xfff0f2e8.toInt()
    private val muted = 0xffc3c8b9.toInt()
    private val ink = 0xff1b2210.toInt()
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private lateinit var scroll: ScrollView
    private lateinit var master: Switch
    private lateinit var access: Button
    private lateinit var music: Button
    private val displays = mutableMapOf<String, (LiveItem?) -> Unit>()
    private val refresh = Runnable { updateClocks() }
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "timer" || key == "watch") updateClocks()
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun LinearLayout.line(label: String, size: Float = 15f, color: Int = muted) =
        TextView(this@MainActivity).also {
            it.text = label
            it.textSize = size
            it.setTextColor(color)
            it.setPadding(0, dp(3), 0, dp(5))
            addView(it, MATCH_PARENT, WRAP_CONTENT)
        }

    private fun LinearLayout.card(block: LinearLayout.() -> Unit) {
        val card = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(surface, 26)
            setPadding(dp(18), dp(14), dp(18), dp(18))
            block()
        }
        addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun LinearLayout.row() = LinearLayout(this@MainActivity).also {
        it.gravity = Gravity.CENTER_VERTICAL
        addView(it, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun LinearLayout.button(label: String, primary: Boolean = false, action: () -> Unit): Button {
        val button = Button(this@MainActivity).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) ink else olive)
            background = RippleDrawable(ColorStateList.valueOf(0x446f8053), shape(if (primary) olive else inner, 28), null)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            minimumHeight = dp(48)
            setOnClickListener { action() }
        }
        val horizontal = orientation == LinearLayout.HORIZONTAL
        addView(button, LinearLayout.LayoutParams(if (horizontal) 0 else MATCH_PARENT, WRAP_CONTENT,
            if (horizontal) 1f else 0f).apply {
            topMargin = dp(8)
            if (horizontal && childCount > 0) marginStart = dp(8)
        })
        return button
    }

    private fun LinearLayout.toggle(label: String, key: String, default: Boolean) =
        Switch(this@MainActivity).also {
            it.text = label
            it.textSize = 17f
            it.setTextColor(mainText)
            it.minimumHeight = dp(50)
            it.switchPadding = dp(10)
            it.isChecked = prefs.getBoolean(key, default)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            it.thumbTintList = ColorStateList(states, intArrayOf(olive, muted))
            it.trackTintList = ColorStateList(states, intArrayOf(0xff65714b.toInt(), inner))
            it.setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(key, checked).apply() }
            addView(it, MATCH_PARENT, WRAP_CONTENT)
        }

    private fun LinearLayout.number(label: String, value: String, digits: Int, viewId: Int): EditText {
        val column = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (childCount > 0) marginStart = dp(10)
        })
        column.line(label, 14f).labelFor = viewId
        return EditText(this@MainActivity).also {
            it.id = viewId
            it.setSingleLine()
            it.inputType = InputType.TYPE_CLASS_NUMBER
            it.filters = arrayOf(InputFilter.LengthFilter(digits))
            it.setText(value)
            it.setSelectAllOnFocus(true)
            it.setTextColor(mainText)
            it.textSize = 26f
            it.gravity = Gravity.CENTER
            it.background = shape(inner, 16)
            it.minimumHeight = dp(56)
            column.addView(it, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun LinearLayout.clock(kind: String) = card {
        val timer = kind == "timer"
        line(if (timer) "Таймер" else "Секундомір", 20f, mainText)
        val inputs = row()
        val minutes = if (timer) inputs.number("Хвилини", "01", 3, 101) else null
        val seconds = if (timer) inputs.number("Секунди", "30", 2, 102) else null
        val readout = line("00:00", 36f, olive).apply { typeface = Typeface.MONOSPACE }
        val status = line("", 14f)
        val actions = row()
        val primary = actions.button("Старт", true) {
            if (Clocks.items(this@MainActivity).any { it.kind == kind }) {
                Clocks.action(this@MainActivity, kind, "toggle")
            } else if (minutes != null && seconds != null) {
                val sec = seconds.text.toString().toIntOrNull() ?: 0
                val total = (minutes.text.toString().toIntOrNull() ?: 0) * 60 + sec
                if (sec > 59 || total == 0) {
                    seconds.requestFocus()
                    seconds.error = if (sec > 59) "Введи від 0 до 59" else "Вкажи тривалість"
                } else {
                    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(seconds.windowToken, 0)
                    Clocks.startTimer(this@MainActivity, total)
                }
            } else Clocks.startWatch(this@MainActivity)
        }
        val reset = actions.button("Скинути") { Clocks.action(this@MainActivity, kind, "reset") }
        displays[kind] = { item ->
            inputs.visibility = if (item == null && timer) View.VISIBLE else View.GONE
            readout.visibility = if (item == null && timer) View.GONE else View.VISIBLE
            readout.text = item?.value ?: "00:00"
            status.visibility = if (item == null) View.GONE else View.VISIBLE
            status.text = when {
                item?.finished == true -> "Час вийшов"
                item?.running == true -> "Відлік триває"
                else -> "На паузі"
            }
            primary.text = when {
                item == null -> "Старт"
                item.finished -> "Повторити"
                item.running -> "Пауза"
                else -> "Продовжити"
            }
            reset.visibility = if (item == null) View.GONE else View.VISIBLE
        }
    }

    private fun updateClocks() {
        scroll.removeCallbacks(refresh)
        val items = Clocks.items(this)
        displays.forEach { (kind, show) -> show(items.firstOrNull { it.kind == kind }) }
        if (items.any { it.running }) scroll.postDelayed(refresh, 500L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(28))
            line("PIXEL CAPSULE    /    0.6", 13f, olive).letterSpacing = .1f
            line("Моя капсула", 32f, mainText)
            card {
                master = toggle("Показувати капсулу", "enabled", false)
                line("Для показу поверх інших застосунків увімкни Pixel Capsule у спеціальних можливостях.")
                access = button("Спеціальні можливості") {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            clock("timer")
            clock("watch")
            card {
                line("Події", 20f, mainText)
                toggle("Заряджання", "power", true)
                toggle("Аудіопристрої", "audio", true)
                line("YouTube Music", 20f, mainText)
                line("Доступ до сповіщень потрібен лише для керування музикою. Тексти повідомлень не зберігаються.")
                music = button("Доступ до сповіщень") {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            card {
                line("Жести", 20f, mainText)
                line("Торкнися капсули, щоб розгорнути її. Проведи вліво або вправо для зміни активності, угору — для згортання. Утримуй музичну капсулу, щоб відкрити налаштування.")
                line("Таймер працює без звуку. Після перезавантаження телефона обидва відліки скидаються.")
                button("Відкрити демо") { startActivity(Intent(this@MainActivity, DemoActivity::class.java)) }
            }
        }
        scroll = ScrollView(this).apply {
            setBackgroundColor(0xff13150f.toInt())
            addView(list)
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        val service = ComponentName(this, IslandService::class.java)
        val overlay = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        master.isEnabled = overlay || master.isChecked
        access.text = if (overlay) "✓ Спеціальні можливості" else "Увімкнути доступ"
        music.text = if (mediaGranted()) "✓ Доступ до сповіщень" else "Доступ до сповіщень"
        prefs.registerOnSharedPreferenceChangeListener(changed)
        updateClocks()
    }

    override fun onPause() {
        scroll.removeCallbacks(refresh)
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        super.onPause()
    }
}
