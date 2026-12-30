package dev.pixel.capsule

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Views live as long as the list itself, so an update never moves the page or drops typed text. */
class GymActivity : GymScreen() {
    private lateinit var scroll: ScrollView
    private lateinit var easy: Button
    private lateinit var head: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var limit: LinearLayout
    private lateinit var help: LinearLayout
    private lateinit var copies: LinearLayout
    private lateinit var banner: Button
    private lateinit var nav: LinearLayout
    private lateinit var stats: LinearLayout
    private lateinit var adder: LinearLayout
    private lateinit var adding: Button
    private lateinit var name: EditText
    private var tabs = listOf<ScrollView>()
    private val icons = listOf(R.drawable.today, R.drawable.progress, R.drawable.tune)
    private var tab = 0
    private var reveal = false
    /** Before the screen is shown its drawing would only be repeated. */
    private var shown = false
    private val ticking = Runnable { tick() }
    private var counting = false
    private val alert = 0xffffb4a2.toInt()
    private var rows = listOf<Row>()
    private var viewed: Int? = null
    private var menu: Row? = null
    private var drag: Drag? = null
    private val redraw = Runnable { draw() }
    // One command may save several times.
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "gym" || key == "copyUri" || key == "copyAt" || key == "copyFailed") window.decorView.apply { removeCallbacks(redraw); post(redraw) }
    }

    private val day get() = (viewed ?: Workout.day(this)).coerceIn(0, Workout.book(this).days.lastIndex.coerceAtLeast(0))

    private fun edit(index: Int, change: (Exercise) -> Exercise) =
        Workout.adjust(this, Workout.book(this).change(day, index, change))

    private fun rename(title: String, old: String, index: Int?) {
        val at = day
        lateinit var field: EditText
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            field = field("Записи залишаться", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, old)
            field.setSelectAllOnFocus(true)
        }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Зберегти", null).setNegativeButton("Скасувати", null).create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dialog.dress()
        field.requestFocus()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            val book = Workout.book(this).rename(at, index, name)
            if (book == null) {
                field.error = if (name.isEmpty()) "Введи назву" else "Така назва сплутається із записами. Прибери «|», «#», «*» або «50х12»."
                return@setOnClickListener
            }
            dialog.dismiss()
            if (name != old) Workout.adjust(this, book)
        }
    }

    private inner class Row(val name: String) {
        lateinit var title: TextView
        lateinit var info: TextView
        lateinit var state: TextView
        lateinit var box: LinearLayout
        val index get() = rows.indexOf(this)
        private lateinit var text: LinearLayout
        val view = list.card {
            row().apply {
                text = column {
                    minimumHeight = dp(48)
                    // The state shares the line of the name, so the numbers below get the whole width.
                    row().apply {
                        title = line(name, 18f, mainText)
                        title.layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        state = line("", 14f, olive)
                        state.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        state.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) }
                    }
                    info = line("")
                }
                (text.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
                text.setOnClickListener { pick() }
                text.setOnLongClickListener { drag = Drag(this@Row); true }
                text.setOnTouchListener { _, event -> touch(event) }
                val more = button("⋯") { toggle() }
                more.background = RippleDrawable(ColorStateList.valueOf(0x446f8053), null, shape(-1, 24))
                more.contentDescription = "Налаштувати: $name"
                more.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) }
            }
            box = column { visibility = View.GONE }
            setPadding(dp(18), dp(8), dp(10), dp(10))
        }
        private var fingerY = 0f

        private fun touch(event: MotionEvent): Boolean {
            val moving = drag?.takeIf { it.row === this }
            if (moving == null) fingerY = event.rawY
            else when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> moving.move(event.rawY - fingerY, event.rawY)
                MotionEvent.ACTION_UP -> moving.drop(true)
                MotionEvent.ACTION_CANCEL -> moving.drop(false)
            }
            return moving != null
        }

        private fun pick() {
            val now = this@GymActivity
            val at = day
            if (!Workout.active(now)) Workout.start(now, at)
            Workout.select(now, index, at)
            if (!prefs.getBoolean("enabled", false)) return
            // Opened over another application, the list returns there and not to our own main screen.
            if (intent.getBooleanExtra("capsule", false)) moveTaskToBack(true)
            finish()
        }

        private fun toggle() {
            smooth(scroll)
            menu?.box?.visibility = View.GONE
            menu = if (menu === this) null else this
            if (menu === this) {
                box.visibility = View.VISIBLE
                draw()
            }
        }

        fun update(e: Exercise) {
            val now = this@GymActivity
            val active = Workout.active(now)
            val today = if (active) Workout.today(now, e) else e.on(LocalDate.now().toString())
            val plan = Workout.plan(now, e)
            val light = Workout.light(now)
            val count = today?.sets?.size ?: 0
            title.setTextColor(if (active && day == Workout.day(now) && index == Workout.index(now)) olive else mainText)
            val was = (if (count > 0) e.basis(today!!.date, today.place == 1) else Workout.basis(now, e))?.takeIf { it.sets.isNotEmpty() }
            info.text = (if (was == null) "" else "Було ${if (e.load == Load.LAPS) GymBook.weights(was.sets) + " " + GymText.laps(was.sets.last()) else GymText.sets(was)}\n") + when {
                count > 0 && !active -> "Сьогодні ${GymBook.weights(today!!.sets)}\nНаступного разу ${GymBook.weights(plan)}"
                count > 0 -> "Сьогодні ${GymBook.weights(today!!.sets)}"
                e.sessions.isEmpty() -> "Нова вправа"
                else -> "План ${GymBook.weights(plan)}"
            }
            val basis = Workout.basis(now, e)?.takeIf { it.sets.isNotEmpty() && !it.light }
            val harder = basis != null && e.harder(e.whole(basis), Workout.book(now).min)
            state.text = when {
                active && count >= plan.size -> "готово"
                active && count > 0 -> "$count/${plan.size}"
                count == 0 && light -> "лайт"
                basis == null || count > 0 -> ""
                else -> if (harder) "важче" else "так само"
            }
            state.setTextColor(if (count > 0 || harder && !light) olive else muted)
            text.contentDescription = listOf(name, info.text, state.text).filter { it.isNotEmpty() }.joinToString(". ")
            if (menu !== this) return
            box.removeAllViews()
            box.settings(e, if (active || count == 0) "Сьогодні" else "Наступного разу", active && count >= plan.size)
        }

        private fun LinearLayout.settings(e: Exercise, whenNext: String, done: Boolean) {
            val now = this@GymActivity
            val common = Workout.book(now).min
            val basis = Workout.basis(now, e)
            if (!done && basis != null && basis.sets.isNotEmpty() && !basis.light && !Workout.light(now)) {
                line("$whenNext важче чи так само?", 15f, mainText)
                choice(listOf("Важче" to true, "Так само" to false), e.harder(e.whole(basis), common)) {
                    Workout.setHarder(now, day, index, basis, it)
                }
                line(GymText.HARDER, 14f)
                line("Порівнюємо з ${GymText.sets(basis)}", 14f)
            }
            if (e.load != Load.LAPS) {
                line(GymText.MIN, 15f, mainText)
                choice(listOf("Як усі" to 0, "6" to 6, "8" to 8, "10" to 10, "12" to 12), e.min) { min -> edit(index) { it.copy(min = min) } }
                line(GymText.min(if (e.min > 0) e.min else common, e.min == 0), 14f)
            }
            line("Скільки підходів", 15f, mainText)
            choice(listOf("Авто" to 0, "2" to 2, "3" to 3, "4" to 4, "5" to 5), e.count) { count -> edit(index) { it.copy(count = count) } }
            line(GymText.count(e.count), 14f)
            line("Відпочинок між підходами", 15f, mainText)
            choice(listOf("1:00" to 60, "1:30" to 90, "2:00" to 120, "3:00" to 180), e.rest) { rest -> edit(index) { it.copy(rest = rest) } }
            line(GymText.REST, 14f)
            line(GymText.LOAD, 15f, mainText)
            choice(Load.entries.map { it.label to it }, e.load) { load -> edit(index) { it.copy(load = load) } }
            line(GymText.load(e.load), 14f)
            button("Перейменувати") { rename("Назва вправи", e.name, index) }
            button("Видалити вправу") {
                val count = e.sessions.size
                confirm("Видалити «${e.name}»?", if (count == 0) "Записів у неї ще немає." else "Разом із нею зникнуть усі її записи: $count.") {
                    Workout.remove(now, day, index)
                }
            }
        }
    }

    /** The card follows the finger while the others only step aside. The order changes after the drop. */
    private inner class Drag(val row: Row) {
        private val from = row.index
        private val gap = row.view.height + dp(12)
        private val startScroll = scroll.scrollY
        private var target = from
        private var finger = 0f
        private var shift = 0f
        private val edge = object : Runnable {
            override fun run() {
                if (drag !== this@Drag) return
                val at = IntArray(2).also(scroll::getLocationOnScreen)[1]
                val zone = dp(96)
                val step = when {
                    finger < at + zone -> -dp(7)
                    finger > at + scroll.height - zone -> dp(7)
                    else -> 0
                }
                if (step != 0) {
                    scroll.scrollBy(0, step)
                    place()
                }
                scroll.postOnAnimation(this)
            }
        }

        init {
            row.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            scroll.requestDisallowInterceptTouchEvent(true)
            row.view.animate().scaleX(1.02f).scaleY(1.02f).translationZ(dp(10).toFloat()).setDuration(120).start()
            finger = IntArray(2).also(scroll::getLocationOnScreen)[1] + scroll.height / 2f
            scroll.postOnAnimation(edge)
        }

        fun move(shift: Float, finger: Float) {
            this.shift = shift
            this.finger = finger
            place()
        }

        private fun place() {
            val offset = shift + scroll.scrollY - startScroll
            row.view.translationY = offset
            val top = row.view.top + offset
            val bottom = top + row.view.height
            var next = from
            rows.forEachIndexed { i, other ->
                val middle = other.view.top + other.view.height / 2f
                val step = if (i < from && top < middle) 1 else if (i > from && bottom > middle) -1 else 0
                next -= step
                if (other !== row && other.view.tag != step) {
                    other.view.tag = step
                    other.view.animate().translationY(step * gap.toFloat()).setDuration(160).start()
                }
            }
            if (next != target) row.view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            target = next
        }

        fun drop(keep: Boolean) {
            val to = if (keep) target else from
            val seen = rows.associateWith { it.view.top + it.view.translationY }
            row.view.isPressed = false
            // The touched view must not leave its parent while its own event is being handled.
            scroll.post {
                drag = null
                if (to != from) {
                    rows = rows.toMutableList().apply { add(to, removeAt(from)) }
                    list.removeView(row.view)
                    list.addView(row.view, to)
                    Workout.move(this@GymActivity, day, from, to)
                }
                list.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        list.viewTreeObserver.removeOnPreDrawListener(this)
                        for ((each, top) in seen) {
                            each.view.tag = null
                            each.view.translationY = top - each.view.top
                            each.view.animate().translationY(0f).scaleX(1f).scaleY(1f).translationZ(0f).setDuration(180).start()
                        }
                        return true
                    }
                })
                list.invalidate()
                draw()
            }
        }
    }

    private fun show(next: Int) {
        val side = if (next > day) 1 else if (next < day) -1 else return
        viewed = next
        menu = null
        rows = emptyList()
        scroll.scrollTo(0, minOf(scroll.scrollY, list.top))
        draw()
        list.translationX = side * scroll.width * .35f
        list.alpha = 0f
        list.animate().translationX(0f).alpha(1f).setDuration(200).start()
    }

    private var downX = 0f
    private var downY = 0f
    private var swiping: Boolean? = null

    /** A horizontal swipe anywhere on the page opens the neighbouring day. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                val at = android.graphics.Rect()
                val typing = currentFocus is EditText && currentFocus!!.getGlobalVisibleRect(at) && at.contains(downX.toInt(), downY.toInt())
                swiping = if (typing) false else null
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (swiping == null) swiping = false
            MotionEvent.ACTION_MOVE -> {
                if (drag != null || tab != 0) swiping = false
                if (swiping == null) {
                    if (abs(dy) > dp(16)) swiping = false
                    else if (abs(dx) > dp(20)) {
                        swiping = true
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                }
                if (swiping == true) list.translationX = dx * if (neighbour(dx) == null) .12f else .6f
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (swiping == true) {
                swiping = null
                val next = neighbour(dx).takeIf { abs(dx) > dp(64) && event.actionMasked == MotionEvent.ACTION_UP }
                if (next != null) show(next) else list.animate().translationX(0f).setDuration(160).start()
                return true
            }
        }
        return swiping == true || super.dispatchTouchEvent(event)
    }

    private fun neighbour(dx: Float) = (day + if (dx < 0) 1 else -1).takeIf { it in Workout.book(this).days.indices }

    companion object {
        /** For the capsule and the rest signal. Android would otherwise show whatever page was left above an older list.
         *  Notes stay, they may hold unsaved text. */
        fun intent(context: android.content.Context): Intent = Intent(context, GymActivity::class.java).putExtra("capsule", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                if (GymTextActivity.editing) 0 else Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    /** The capsule names a day, so a list left open earlier must move to it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewed = if (intent.getBooleanExtra("next", false)) Workout.next(this) else null
        menu = null
        rows = emptyList()
        open(intent.getIntExtra("tab", 0))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("next", false)) viewed = Workout.next(this)
        scroll = pane {
            row().apply {
                line("Сьогодні", 32f, mainText).layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                easy = button("Лайт") { Workout.setLight(this@GymActivity, !Workout.light(this@GymActivity)) }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { gravity = Gravity.CENTER_VERTICAL }
                    setPadding(dp(14), dp(10), dp(18), dp(10))
                    compoundDrawablePadding = dp(8)
                }
            }
            head = column {}
            list = column {}
            adding = button("+ Додати вправу") {
                smooth(scroll)
                adder.visibility = View.VISIBLE
                adding.visibility = View.GONE
                name.requestFocus()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(name, 0)
            }
            adder = card {
                name = field("Назва вправи. Можна з минулим разом: Жим 40х12 // 45х12",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
                button("Додати") {
                    val book = Workout.book(this@GymActivity)
                    val next = book.add(day, name.text.toString())
                    if (next === book) name.error = "Напиши назву вправи"
                    else { name.setText(""); Workout.save(this@GymActivity, next) }
                }
                visibility = View.GONE
            }
            addView(View(this@GymActivity), MATCH_PARENT, dp(72)) // Room below the banner.
        }
        val progress = pane {
            row().apply {
                line("Прогрес", 32f, mainText).layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                addView(ImageButton(context).apply {
                    setImageResource(R.drawable.calendar)
                    imageTintList = ColorStateList.valueOf(olive)
                    background = RippleDrawable(ColorStateList.valueOf(0x446f8053), shape(inner, 24), null)
                    contentDescription = "Усі тренування"
                    setOnClickListener { startActivity(Intent(this@GymActivity, GymHistoryActivity::class.java)) }
                }, dp(48), dp(48))
            }
            stats = column {}
            addView(View(this@GymActivity), MATCH_PARENT, dp(56))
        }
        val settings = pane {
            line("Налаштування", 32f, mainText)
            limit = card {}
            card {
                line("Відпочинок", 20f, mainText)
                signal("Сигнал, коли час починати")
                line("Працює і на заблокованому екрані та показує наступний підхід. Вибір спільний із таймером.")
            }
            card {
                line("Звук телефона", 20f, mainText)
                toggle("Вібрація на час тренування", "hush", true) { on ->
                    if (!on) Hush.off(this@GymActivity) else if (Workout.active(this@GymActivity)) Hush.on(this@GymActivity)
                }
                line("Дзвінок повертається після завершення тренування або через годину без дій. Якщо телефон уже був без звуку, нічого не змінюється. Музика й сигнал відпочинку звучать далі.")
            }
            copies = card {}
            button("Усі записи текстом") { startActivity(Intent(this@GymActivity, GymTextActivity::class.java)) }
            button("Як це працює") {
                smooth(tabs[2])
                help.visibility = if (help.visibility == View.GONE) View.VISIBLE else View.GONE
            }
            help = card { steps() }
            help.visibility = View.GONE
            addView(View(this@GymActivity), MATCH_PARENT, dp(56))
        }
        tabs = listOf(scroll, progress, settings)
        banner = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            minimumHeight = dp(56)
            visibility = View.GONE
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val pages = FrameLayout(this).apply {
            tabs.forEach { addView(it, MATCH_PARENT, MATCH_PARENT) }
            addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(12)) })
        }
        nav = LinearLayout(this).apply { setBackgroundColor(surface) }
        listOf("Сьогодні", "Прогрес", "Налаштування").forEachIndexed { i, label ->
            nav.addView(Button(this, null, 0).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(10), 0, dp(10))
                compoundDrawablePadding = dp(4)
                background = RippleDrawable(ColorStateList.valueOf(0x446f8053), null, shape(-1, 26))
                setOnClickListener { if (i != tab) open(i) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ground)
            addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(nav, MATCH_PARENT, WRAP_CONTENT)
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val typing = insets.isVisible(WindowInsets.Type.ime())
                v.setPadding(safe.left, safe.top, safe.right, if (typing) insets.getInsets(WindowInsets.Type.ime()).bottom else 0)
                nav.setPadding(0, 0, 0, safe.bottom)
                nav.visibility = if (typing) View.GONE else View.VISIBLE
                banner.post(ticking)
                insets
            }
        })
        open(savedInstanceState?.getInt("tab") ?: intent.getIntExtra("tab", 0))
        entering = tabs[tab].getChildAt(0) as android.view.ViewGroup
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    private fun LinearLayout.steps() = GymText.STEPS.forEachIndexed { i, step -> line("${i + 1}. $step", 15f, mainText) }

    private fun open(next: Int) {
        val moved = next != tab
        val side = if (next > tab) 1 else -1
        tab = next
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
        tabs.forEachIndexed { i, it -> it.visibility = if (i == tab) View.VISIBLE else View.GONE }
        icons.forEachIndexed { i, icon ->
            val on = i == tab
            (nav.getChildAt(i) as Button).apply {
                isSelected = on
                setTextColor(if (on) mainText else muted)
                val pill = shape(if (on) olive else 0, 16).apply { setSize(dp(64), dp(32)) }
                val image = getDrawable(icon)!!.mutate().apply { setTint(if (on) ink else muted) }
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, LayerDrawable(arrayOf(pill, image)).apply {
                    setLayerSize(1, dp(24), dp(24))
                    setLayerGravity(1, Gravity.CENTER)
                }, null, null)
            }
        }
        if (!moved) return
        reveal = tab == 1
        if (shown) draw()
        if (shown) tabs[tab].apply {
            alpha = 0f
            translationX = side * dp(16).toFloat()
            animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
    }

    /** The rest is visible wherever the page is scrolled, and its end is felt. */
    private fun tick() {
        banner.removeCallbacks(ticking)
        val left = if (Workout.active(this) && Workout.resting(this)) Clocks.timerLeft(this) ?: 0L else null
        val typing = nav.visibility != View.VISIBLE
        val start = left == null && !typing && tab == 0 && !Workout.active(this) && Workout.book(this).days.getOrNull(day)?.exercises?.isNotEmpty() == true
        banner.visibility = if (left == null && !start) View.GONE else View.VISIBLE
        if (start) {
            banner.text = "Почати тренування"
            banner.setTextColor(ink)
            banner.background = RippleDrawable(ColorStateList.valueOf(0x446f8053), shape(olive, 28), null)
            banner.setOnClickListener { Workout.start(this, day) }
        }
        if (left != null) {
            val next = Workout.upcoming(this)
            val over = left == 0L
            // Still clickable, or a tap would go through to the exercise below.
            banner.setOnClickListener { if (over) Workout.tap(this, "skip") }
            banner.text = (if (over) "Час починати" else "Відпочинок ${GymBook.clock(((left + 999) / 1000).toInt())}") +
                if (next == null) "" else "\n$next"
            banner.setTextColor(if (over) ink else mainText)
            banner.background = shape(if (over) olive else inner, 28)
            if (over && counting) banner.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            if (!over) banner.postDelayed(ticking, 250L)
        }
        counting = left != null && left > 0L
    }

    private fun LinearLayout.copies() {
        val now = this@GymActivity
        val chosen = Backup.chosen(now)
        val at = prefs.getLong("copyAt", 0L)
        line("Копія записів", 20f, mainText)
        line(when {
            chosen == null -> GymText.COPY
            Backup.failed(now) -> GymText.COPY_FAILED
            at == 0L -> "Файл вибрано. Копія з’явиться після першого запису."
            else -> "Остання копія: " + DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.forLanguageTag("uk"))
                .format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))
        }, 15f, if (chosen != null && Backup.failed(now)) alert else muted)
        row().apply {
            button(if (chosen == null) "Вибрати місце" else "Змінити місце", chosen == null) {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "Тренування.txt"), 1)
            }
            button("Відновити з копії") {
                startActivity(Intent(now, GymTextActivity::class.java).putExtra("restore", true))
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == Activity.RESULT_OK) data?.data?.let {
            Backup.choose(this, it) { Toast.makeText(this, GymText.COPY_REFUSED, Toast.LENGTH_LONG).show() }
        }
    }

    private fun draw() {
        if (drag != null) return
        window.decorView.removeCallbacks(redraw)
        val book = Workout.book(this)
        val active = Workout.active(this)
        val exercises = book.days.getOrNull(day)?.exercises.orEmpty()
        head.removeAllViews()
        val light = Workout.light(this)
        easy.visibility = if (exercises.isEmpty()) View.GONE else View.VISIBLE
        easy.isSelected = light
        easy.setTextColor(if (light) ink else olive)
        easy.background = RippleDrawable(ColorStateList.valueOf(0x446f8053), shape(if (light) olive else inner, 28), null)
        easy.setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.leaf)!!.mutate().apply { setTint(if (light) ink else olive) }, null, null, null)
        if (book.days.isEmpty()) {
            head.line(GymText.EMPTY)
            head.button("Вставити нотатки") { startActivity(Intent(this, GymTextActivity::class.java)) }
            head.card { steps() }
        } else {
            val days = head.choice(book.days.mapIndexed { i, it ->
                (if (active && i == Workout.day(this)) "● " else "") + it.name to i
            }, day) { show(it) }
            if (active) days.getChildAt(Workout.day(this)).contentDescription = "${book.days[Workout.day(this)].name}, триває тренування"
            book.days.forEachIndexed { i, it ->
                days.getChildAt(i).setOnLongClickListener { _ ->
                    swiping = false
                    if (i != day) show(i)
                    rename("Назва дня", it.name, null)
                    true
                }
            }
            if (active) head.button("Завершити тренування") {
                val recorded = Workout.result(this) != null
                Workout.finish(this)
                if (recorded) open(1)
            }
            if (light) head.line(GymText.LIGHT, 14f)
            if (active && !prefs.getBoolean("enabled", false)) head.line("Капсулу вимкнено, тож підходи записати ніде. Увімкни її на екрані «Моя капсула».")
        }
        if (rows.map { it.name } != exercises.map { it.name } || rows.isEmpty()) {
            menu = null
            list.removeAllViews()
            rows = exercises.map { Row(it.name) }
        }
        rows.forEachIndexed { i, row -> row.update(exercises[i]) }
        if (Backup.failed(this)) head.line(GymText.COPY_FAILED + " Це у вкладці «Налаштування».", 15f, alert)
        if (tab == 1) {
            stats.removeAllViews()
            stats.progress(Workout.finished(this), reveal)
            reveal = false
        }
        tick()
        if (tab == 2) {
            copies.removeAllViews()
            copies.copies()
            limit.visibility = if (book.days.isEmpty()) View.GONE else View.VISIBLE
            limit.removeAllViews()
            limit.line(GymText.MIN, 20f, mainText)
            limit.line(GymText.min(book.min, true) + " Для окремої вправи число змінюється в «⋯».")
            limit.choice(listOf(6, 8, 10, 12).map { "$it" to it }, book.min) { Workout.save(this, Workout.book(this).copy(min = it)) }
        }
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(changed)
        shown = true
        draw()
        Backup.now(this)
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        banner.removeCallbacks(ticking)
        counting = false
        shown = false
        super.onPause()
    }
}

/** Past workouts in the order they were really done, and the way of every exercise. */
object GymText {
    const val MIN = "Скільки повторень треба, щоб стало важче"
    const val HARDER = "«Так само» повторить минулий раз, «Важче» додасть навантаження. Діє лише на один раз."
    const val REST = "Відлік почнеться сам після «Готово». У капсулі можна додати 30 с або почати раніше."
    const val LIGHT = "Де є минулі записи, план легший. На наступні плани, графіки й рекорди він не вплине. Вимкнеться сам."
    const val LOAD = "Що означає число в підході"
    const val EMPTY = "Додай першу вправу нижче або встав свої нотатки."
    const val COPY = "Записи є лише в цьому застосунку. Вибери файл, і він оновлюватиметься після кожного тренування. Щоб вберегти записи від втрати телефона, вибери хмару."
    const val COPY_FAILED = "Копія не оновилась. Записи в застосунку цілі. Вибери місце для копії ще раз."
    const val COPY_REFUSED = "У цьому файлі є записи, яких немає в застосунку. Спершу віднови їх або вибери іншу назву."
    const val NO_VISITS = "Тут будуть твої тренування. Старі нотатки без дат є на екрані «Прогрес», кнопка «Усі вправи»."
    val STEPS = listOf(
        "Вибери день кнопкою або свайпом убік і натисни «Почати тренування». План на сьогодні вже складено з минулих записів.",
        "Торкнися капсули біля камери. Постав, скільки робиш: кнопками − і + або торкнись числа й введи його. Після підходу натисни «Готово».",
        "Відпочинок почнеться сам. Щоб виправити зроблений підхід, торкнися його в капсулі, зміни й натисни «Зберегти». «Назад» нічого не змінить.",
        "Після останнього підходу вибери «Важче» або «Так само» на наступний раз і натисни «Наступна вправа».",
        "Є сили на більше? «Ще підхід» додасть підхід понад план. Наступного разу план буде на один довший, якщо кількість підходів у «⋯» не задано.",
        "«Важче» зсуває ваги: кожен підхід бере вагу наступного, останній росте. Було 40 · 45 · 50, стане 45 · 50 · 55. Якщо всі ваги однакові, ростуть усі.",
        "Погано почуваєшся? «Лайт» біля заголовка дасть менше підходів і ваги. Після нього план іде від останнього звичайного тренування. Минуле тренування можна позначити «Лайт» у календарі вкладки «Прогрес».",
        "Щоб перейменувати день, утримуй його назву. Вправу можна перейменувати в «⋯», там само вибрати кількість підходів.",
        "Щоб змінити порядок, утримуй картку вправи й перетягни. Перша вправа порівнюється з днями, коли теж була першою.",
        "Після «Завершити» побачиш підсумок. Щоб завершити раніше, торкнися назви вправи в капсулі й натисни «Завершити тренування». Порівняння з минулим разом, графіки й рекорди є у вкладці «Прогрес». Календар угорі відкриває всі тренування, там можна виправити підхід."
    )

    fun count(n: Int) = if (n == 0) "План повторює кількість підходів з останніх тренувань."
        else "У плані $n, з «Лайт» на один менше. Якщо минулого разу було більше, лишаються найважчі."

    fun min(reps: Int, common: Boolean) = (if (common) "Загальне правило" else "Лише для цієї вправи") +
        ": від $reps повторень в останньому підході наступного разу буде важче."

    fun count(n: Int, one: String, few: String, many: String) = when {
        n % 100 in 11..14 -> many
        n % 10 == 1 -> one
        n % 10 in 2..4 -> few
        else -> many
    }

    private fun size(gain: Double) = GymBook.number(Math.round(abs(gain) * 100) / 100.0)

    /** The sign follows the number on the machine: less counterweight is progress with a minus. */
    fun signed(e: Exercise, gain: Double) = (if (e.load == Load.HELP) -gain else gain)
        .let { (if (it > 0) "+" else "−") + size(it) }

    fun change(e: Exercise, gain: Double) = when {
        gain == 0.0 && e.load == Load.KG -> "Вага та сама"
        gain == 0.0 -> "Стільки ж"
        else -> (if (gain > 0) "Важче на " else "Легше на ") + size(gain) + " " + if (e.load == Load.LAPS) count(abs(gain).toInt(), "коло", "кола", "кіл") else "кг"
    }

    fun laps(set: GymSet) = count(set.weight.toInt(), "коло", "кола", "кіл")

    fun unit(e: Exercise, value: Double) = if (e.load == Load.LAPS) laps(GymSet(value, 1)) else e.load.unit

    fun sets(session: GymSession) = GymBook.show(session.sets).replace(" // ", " · ")

    fun set(e: Exercise, set: GymSet) = GymBook.number(set.weight) + (if (e.load == Load.LAPS) " " + laps(set) else " × ${set.reps}") + set.note

    fun load(load: Load) = when (load) {
        Load.KG -> "Скільки кг піднімаєш. 50 × 12 означає 50 кг і 12 повторень."
        Load.HELP -> "Скільки кг тобі допомагає тренажер. Менше число важче: було 40, стане 35."
        Load.LAPS -> "Скільки кіл робиш, без повторень. Було 6 кіл, наступного разу 7."
    }
}

/** The overlay cannot take a keyboard, so exact numbers are typed here. */
class SetActivity : OliveActivity() {
    companion object {
        /** Opens the card again after the numbers. */
        var done: (() -> Unit)? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val card = Workout.card(this) ?: return finish()
        val at = Workout.day(this) to Workout.index(this)
        val laps = card.load == Load.LAPS
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        show {
            line("${card.name}, підхід ${card.cursor + 1}", 20f, mainText)
            lateinit var weight: EditText
            var reps: EditText? = null
            row().apply {
                weight = weight(card.load, card.current.weight)
                if (!laps) reps = number("Повторень", "${card.current.reps}", 3, View.generateViewId())
            }
            // An untouched field may show a shortened number.
            val shown = "${weight.text}"
            fun save() {
                val kg = if ("${weight.text}" == shown) card.current.weight else GymBook.weight("${weight.text}", card.load)
                val times = reps?.let { "${it.text}".toIntOrNull()?.takeIf { n -> n > 0 } } ?: card.current.reps.takeIf { laps }
                if (kg == null) weight.error = "Перевір число"
                if (times == null) reps?.error = "Від 1 до 999"
                if (kg == null || times == null) return
                if (!Workout.type(this@SetActivity, at, card, kg, times))
                    Toast.makeText(this@SetActivity, "Підхід уже змінився. Спробуй ще раз.", Toast.LENGTH_LONG).show()
                finish()
            }
            row().apply {
                button("Застосувати", true) { save() }
                button("Скасувати") { finish() }
            }
            (reps?.takeIf { intent.getBooleanExtra("reps", false) } ?: weight).requestFocus()
        }
    }

    private var left = false

    override fun finish() {
        super.finish()
        if (!left) done?.invoke()
        left = true
    }

    override fun onStop() {
        super.onStop()
        left = true // The user went elsewhere, so the card must not pop up there.
        finish()
    }
}

/** Import, backup, renaming and deleting are all plain text editing. */
class GymTextActivity : OliveActivity() {
    private lateinit var input: EditText
    private var warned: String? = null
    private var loaded = ""

    companion object {
        var editing = false
            private set
    }

    override fun onDestroy() {
        super.onDestroy()
        editing = false
    }

    private fun shown(text: String) = if (GymBook.read(text).days.isEmpty()) "" else text

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("loaded", loaded)
    }

    // The capsule may record sets while this screen is in the background.
    override fun onResume() {
        super.onResume()
        val now = Workout.book(this).write()
        if (now == loaded || input.text.toString() != shown(loaded)) return
        loaded = now
        input.setText(shown(now))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editing = true
        loaded = savedInstanceState?.getString("loaded") ?: Workout.book(this).write()
        page {
            line("Усі записи", 32f, mainText)
            line("Назва вправи, під нею рядок на кожне тренування: 45х12 // 50х12. Назва дня пишеться після #, наприклад # Ноги. Позначки після | не змінюй. Найсвіжіше тренування внизу.")
            button("Зберегти", true) { save() }
            row().apply {
                button("Відкрити файл") { open() }
                button("Поділитися копією") {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, Workout.book(this@GymTextActivity).write()), null))
                }
            }
            Workout.kept(this@GymTextActivity).firstOrNull()?.let { old ->
                button("Записи до оновлення") {
                    input.setText(old.readText())
                    say("Це записи до останнього оновлення. Перевір їх і натисни «Зберегти»")
                }
            }
            input = field("Записи", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, shown(loaded))
            input.id = R.id.records
            input.gravity = Gravity.TOP
            input.minLines = 12
        }
        if (savedInstanceState == null && intent.getBooleanExtra("restore", false)) open()
    }

    private fun open() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType("text/*"), 1)

    private fun save() {
        val text = input.text.toString()
        val fresh = GymBook.read(text)
        val lost = Workout.book(this).missing(fresh)
        val current = Workout.book(this).write()
        val doubt = GymBook.doubt(text)
        val problem = when {
            current != loaded -> "Записи змінилися, поки цей текст був відкритий. Збереження зітре ці зміни."
            lost > 0 -> "Зміняться або зникнуть теперішні записи: $lost."
            doubt != null -> "Не все зрозуміло в рядку «${doubt.trim()}»."
            else -> null
        }
        if (problem != null && warned != text + current) {
            warned = text + current
            say("$problem Торкнися «Зберегти» ще раз, щоб підтвердити.")
            return
        }
        if (Workout.replace(this, fresh)) say("Збережено: вправ ${fresh.exercises.size}, записів ${fresh.exercises.sumOf { it.sessions.size }}")
        finish()
    }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data?.takeIf { resultCode == Activity.RESULT_OK } ?: return
        try {
            contentResolver.openInputStream(uri)?.use { input.setText(it.readBytes().decodeToString()) }
            say("Перевір записи й натисни «Зберегти»")
        } catch (_: java.io.IOException) { say("Не вдалося прочитати файл") }
    }
}
