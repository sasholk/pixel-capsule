package dev.pixel.capsule

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.*

val Context.prefs get() = getSharedPreferences("capsule", Context.MODE_PRIVATE)
fun Context.mediaGranted() = getSystemService(NotificationManager::class.java)
    ?.isNotificationListenerAccessGranted(ComponentName(this,SessionAccess::class.java)) == true

abstract class OliveActivity : Activity() {
    protected val olive = 0xffd6e5a8.toInt()
    protected val surface = 0xff21241d.toInt()
    protected val inner = 0xff34392d.toInt()
    protected val mainText = 0xfff0f2e8.toInt()
    protected val muted = 0xffc3c8b9.toInt()
    protected val ground = 0xff13150f.toInt()
    protected val ink = 0xff1b2210.toInt()
    private var signal: Switch? = null
    private var quiet: Switch? = null
    private var fresh = false
    /** Its blocks come in one after another when the screen opens for the first time. */
    protected var entering: ViewGroup? = null
        set(value) { field = value.takeIf { fresh } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fresh = savedInstanceState == null
    }

    override fun onPostResume() {
        super.onPostResume()
        val root = entering ?: return
        entering = null
        fun blocks(group: ViewGroup): List<View> = (0 until group.childCount).map(group::getChildAt).flatMap {
            if (it is LinearLayout && it.orientation == LinearLayout.VERTICAL && it.background == null) blocks(it) else listOf(it)
        }
        blocks(root).filter { it.visibility == View.VISIBLE }.take(6).forEachIndexed { i, view ->
            view.alpha = 0f
            view.translationY = dp(12).toFloat()
            view.animate().alpha(1f).translationY(0f).setStartDelay(i * 25L).setDuration(240L)
                .setInterpolator(DecelerateInterpolator(2f)).withEndAction { view.animate().startDelay = 0L }.start()
        }
    }

    protected fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    protected fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    protected fun LinearLayout.line(label: String, size: Float = 15f, color: Int = muted) =
        TextView(this@OliveActivity).also {
            it.text = label
            it.textSize = size
            it.setTextColor(color)
            it.setPadding(0, dp(3), 0, dp(5))
            addView(it, MATCH_PARENT, WRAP_CONTENT)
        }

    protected fun LinearLayout.card(block: LinearLayout.() -> Unit): LinearLayout {
        val card = LinearLayout(this@OliveActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(surface, 26)
            setPadding(dp(18), dp(14), dp(18), dp(18))
            block()
        }
        addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        return card
    }

    protected fun LinearLayout.column(block: LinearLayout.() -> Unit) = LinearLayout(this@OliveActivity).also {
        it.orientation = LinearLayout.VERTICAL
        addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        it.block()
    }

    protected fun <T> LinearLayout.choice(options: List<Pair<String, T>>, selected: T?, pick: (T) -> Unit) = row().apply {
        for ((label, value) in options) button(label, value == selected) { pick(value) }.apply {
            isSelected = value == selected
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
    }

    protected fun confirm(title: String, text: String, yes: String = "Видалити", action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text)
            .setPositiveButton(yes) { _, _ -> action() }.setNegativeButton("Скасувати", null).show().dress()
    }

    protected fun AlertDialog.dress() {
        window?.setBackgroundDrawable(shape(surface, 28))
        for (which in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) getButton(which)?.apply {
            isAllCaps = false
            setTextColor(olive)
        }
    }

    /** Animates the next change of size or visibility inside [root]. */
    protected fun smooth(root: ViewGroup) = TransitionManager.beginDelayedTransition(root,
        AutoTransition().setOrdering(TransitionSet.ORDERING_TOGETHER).setDuration(220))

    protected fun LinearLayout.row() = LinearLayout(this@OliveActivity).also {
        it.gravity = Gravity.CENTER_VERTICAL
        addView(it, MATCH_PARENT, WRAP_CONTENT)
    }

    protected fun LinearLayout.button(label: String, primary: Boolean = false, action: () -> Unit): Button {
        val button = Button(this@OliveActivity).apply {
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
            gravity = Gravity.TOP // A centered row would push the margin out of its bottom edge.
            if (horizontal && this@button.childCount > 0) marginStart = dp(8)
        })
        return button
    }

    protected fun LinearLayout.toggle(label: String, key: String, default: Boolean, changed: (Boolean) -> Unit = {}) =
        Switch(this@OliveActivity).also {
            it.text = label
            it.textSize = 17f
            it.setTextColor(mainText)
            it.minimumHeight = dp(50)
            it.switchPadding = dp(10)
            it.isChecked = prefs.getBoolean(key, default)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            it.thumbTintList = ColorStateList(states, intArrayOf(olive, muted))
            it.trackTintList = ColorStateList(states, intArrayOf(olive, muted))
            it.setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(key, checked).apply()
                changed(checked)
            }
            addView(it, MATCH_PARENT, WRAP_CONTENT)
        }

    /** The same setting on every screen that starts a timer. */
    protected fun LinearLayout.signal(label: String) {
        signal = toggle(label, "signal", false) { on ->
            if (on && !notifies()) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
            quiet?.visibility = if (on) View.VISIBLE else View.GONE
            Alarm.sync(this@OliveActivity)
        }
        quiet = toggle("Лише вібрація, без звуку", "signalQuiet", false)
    }

    private fun notifies() = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        Hush.check(this)
        signal?.isChecked = prefs.getBoolean("signal", false) && notifies()
        quiet?.isChecked = prefs.getBoolean("signalQuiet", false)
        quiet?.visibility = if (signal?.isChecked == true) View.VISIBLE else View.GONE
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_DENIED) {
            signal?.isChecked = false
            Toast.makeText(this, "Для сигналу дозволь сповіщення Pixel Capsule", Toast.LENGTH_LONG).show()
        }
    }

    protected fun LinearLayout.weight(load: Load, value: Double) =
        number(if (load == Load.LAPS) "Кола" else "${load.label}, кг", GymBook.number(value), 6, View.generateViewId()).apply {
            // A comma is the decimal key of the Ukrainian keyboard.
            if (load != Load.LAPS) keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,")
        }

    protected fun LinearLayout.number(label: String, value: String, digits: Int, viewId: Int): EditText {
        val column = LinearLayout(this@OliveActivity).apply { orientation = LinearLayout.VERTICAL }
        addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (this@number.childCount > 0) marginStart = dp(10)
        })
        column.line(label, 14f).labelFor = viewId
        return EditText(this@OliveActivity).also {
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

    protected fun LinearLayout.field(label: String, type: Int, value: String = ""): EditText {
        val id = View.generateViewId()
        line(label, 14f).labelFor = id
        return EditText(this@OliveActivity).also {
            it.id = id
            it.inputType = type
            it.setText(value)
            it.setTextColor(mainText)
            it.textSize = 16f
            it.background = shape(inner, 16)
            it.setPadding(dp(14), dp(12), dp(14), dp(12))
            it.minimumHeight = dp(48)
            addView(it, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    protected fun pane(block: LinearLayout.() -> Unit): ScrollView {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(28))
            block()
        }
        return ScrollView(this).apply { addView(list) }
    }

    protected fun page(block: LinearLayout.() -> Unit) = pane(block).apply {
        setBackgroundColor(ground)
        setOnApplyWindowInsetsListener { v, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(this)
        entering = getChildAt(0) as ViewGroup
    }

    /** Content of the dialog screens opened from the capsule. */
    protected fun show(block: LinearLayout.() -> Unit): LinearLayout {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            block()
        }
        window.setBackgroundDrawable(shape(surface, 28))
        setContentView(ScrollView(this).apply { addView(list) })
        window.setLayout(MATCH_PARENT, WRAP_CONTENT)
        return list
    }
}

class MainActivity : OliveActivity() {
    private lateinit var scroll: ScrollView
    private lateinit var master: Switch
    private lateinit var allow: LinearLayout
    private lateinit var music: Button
    private val displays = mutableMapOf<String, (LiveItem?) -> Unit>()
    private val refresh = Runnable { updateClocks() }
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "timer" || key == "watch") updateClocks()
    }

    private val statuses = mutableListOf<() -> Unit>()

    /** One line on the screen until it is needed. [status] says what is inside without opening it. */
    private fun LinearLayout.section(title: String, status: () -> String, block: LinearLayout.() -> Unit) = card {
        setPadding(dp(18), dp(4), dp(18), dp(4))
        lateinit var body: LinearLayout
        val header = Button(this@MainActivity, null, 0).apply {
            isAllCaps = false
            textSize = 18f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(mainText)
            minimumHeight = dp(64)
            background = RippleDrawable(ColorStateList.valueOf(0x446f8053), null, shape(-1, 20))
        }
        fun show(open: Boolean) {
            body.visibility = if (open) View.VISIBLE else View.GONE
            header.stateDescription = if (open) "Розгорнуто" else "Згорнуто"
            header.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                getDrawable(if (open) R.drawable.less else R.drawable.more)!!.mutate().apply { setTint(muted) }, null)
        }
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        body = column {
            setPadding(0, 0, 0, dp(12))
            block()
        }
        show(false)
        header.setOnClickListener {
            currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
            smooth(scroll)
            show(body.visibility != View.VISIBLE)
        }
        statuses.add {
            val text = "$title\n${status()}"
            if (header.text.toString() != text) header.text = android.text.SpannableString(text).apply {
                setSpan(android.text.style.RelativeSizeSpan(.8f), title.length, length, 0)
                setSpan(android.text.style.ForegroundColorSpan(muted), title.length, length, 0)
            }
        }
    }

    private fun LinearLayout.clock(kind: String) = column {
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
        if (timer) signal("Сигнал після завершення")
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

    private fun LinearLayout.plugs() {
        val input = field("Кожна з нового рядка: Назва = 192.168.0.10",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, prefs.getString("plugs", null).orEmpty())
        line("Працюють у домашній мережі без пароля на пристрої.")
        button("Зберегти") {
            val lines = input.text.toString().lines().filter { it.isNotBlank() }
            val wrong = lines.firstOrNull { Shelly.parse(it) == null }
            if (wrong != null) input.error = "Перевір рядок: $wrong"
            else {
                input.error = null
                prefs.edit().putString("plugs", lines.joinToString("\n")).apply()
                statuses.forEach { it() }
                Toast.makeText(this@MainActivity, "Збережено", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun LinearLayout.grid() {
        val source = field("Адреса сайту графіка", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            prefs.getString("gridSource", null).orEmpty())
        val queue = field("Черга, наприклад 1.1", InputType.TYPE_CLASS_TEXT, prefs.getString("gridQueue", null).orEmpty())
        val status = line(if (Grid.configured(this@MainActivity)) Grid.today(this@MainActivity) else "Не налаштовано")
        button("Зберегти й перевірити") {
            val address = source.text.toString().trim()
            if (address.isNotEmpty() && Grid.origin(address) == null) {
                source.error = "Потрібна адреса https://…"
                return@button
            }
            source.error = null
            prefs.edit().putString("gridSource", address).putString("gridQueue", queue.text.toString().trim()).apply()
            statuses.forEach { it() }
            if (!Grid.configured(this@MainActivity)) { status.text = "Не налаштовано"; return@button }
            status.text = "Завантаження…"
            Grid.refresh(this@MainActivity, force = true) { ok ->
                status.text = if (ok) Grid.today(this@MainActivity) else "Немає даних. Перевір адресу, чергу та інтернет."
            }
        }
    }

    private fun updateClocks() {
        scroll.removeCallbacks(refresh)
        val items = Clocks.items(this)
        statuses.forEach { it() }
        displays.forEach { (kind, show) -> show(items.firstOrNull { it.kind == kind }) }
        if (items.any { it.running }) scroll.postDelayed(refresh, 500L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = page {
            line("PIXEL CAPSULE    /    0.30", 13f, olive).letterSpacing = .1f
            line("Моя капсула", 32f, mainText)
            card {
                master = toggle("Показувати капсулу", "enabled", false)
                allow = column {
                    line("Щоб капсула з’явилася, увімкни Pixel Capsule у спеціальних можливостях.")
                    button("Увімкнути доступ", true) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
            }
            button("Тренування", true) { startActivity(Intent(this@MainActivity, GymActivity::class.java)) }
            section("Музика, Telegram і події", {
                if (!mediaGranted()) "Для музики й Telegram потрібен доступ"
                else if (prefs.getBoolean("telegram", false)) "Музика й Telegram увімкнені" else "Музика увімкнена, Telegram ні"
            }) {
                line("Доступ до сповіщень потрібен для YouTube Music і Telegram. Повідомлення з беззвучних каналів і під час «Не турбувати» не показуються. Тексти не зберігаються.")
                music = button("Доступ до сповіщень") {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                toggle("Повідомлення Telegram", "telegram", false) { statuses.forEach { it() } }
                toggle("Заряджання", "power", true)
                toggle("Bluetooth-аудіо", "audio", true)
                toggle("Android Auto", "car", true)
            }
            section("Таймер і секундомір", {
                Clocks.items(this@MainActivity).joinToString(" · ") { "${it.title} ${it.value}" }.ifEmpty { "Не запущено" }
            }) {
                clock("timer")
                clock("watch")
                line("Після перезавантаження телефона обидва відліки скидаються.")
            }
            section("Розетки Shelly", {
                Shelly.plugs(prefs.getString("plugs", null)).joinToString(", ") { it.name }.ifEmpty { "Не налаштовано" }
            }) { plugs() }
            section("Графік відключень", {
                if (Grid.configured(this@MainActivity)) "Черга ${prefs.getString("gridQueue", null)}" else "Не налаштовано"
            }) { grid() }
            section("Як користуватися", { "Жести, доступ і демо" }) {
                line("Коли нічого не відбувається, капсули не видно: торкнися місця біля камери. Дотик розгортає її, рух угору згортає, убік перемикає картки. Утримуй, щоб відкрити швидкі дії.")
                button("Швидкі дії") { startActivity(Intent(this@MainActivity, QuickActivity::class.java)) }
                button("Спеціальні можливості") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                button("Відкрити демо") { startActivity(Intent(this@MainActivity, DemoActivity::class.java)) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val service = ComponentName(this, IslandService::class.java)
        val overlay = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        master.isEnabled = overlay || master.isChecked
        allow.visibility = if (overlay) View.GONE else View.VISIBLE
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
