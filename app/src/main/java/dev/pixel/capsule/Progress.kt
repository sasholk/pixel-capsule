package dev.pixel.capsule

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

enum class Outcome { BETTER, SAME, LOWER, OTHER_ORDER, FIRST, LIGHT }

/** Everything the progress screens show is derived from the records, nothing extra is stored. */
object Progress {
    /** An unknown place, as in imported notes, is not a reason to refuse a comparison. */
    fun comparable(a: GymSession, b: GymSession) = a.place == 0 || b.place == 0 || (a.place == 1) == (b.place == 1)

    private fun gain(e: Exercise, now: Double, before: Double) = if (e.load == Load.HELP) before - now else now - before

    private fun top(e: Exercise, s: GymSession) = e.best(s).let { best -> best to s.sets.filter { it.weight == best }.maxOf { it.reps } }

    fun outcome(e: Exercise, session: GymSession): Outcome {
        if (session.light) return Outcome.LIGHT
        val past = e.copy(sessions = e.sessions.filter { it.sets.isNotEmpty() && !it.light && it.date != session.date })
        val basis = past.basis(session.date, session.place == 1) ?: return Outcome.FIRST
        val before = basis.takeIf { comparable(session, it) }
            ?: past.sessions.takeLast(3).lastOrNull { comparable(session, it) } ?: return Outcome.OTHER_ORDER
        val (weight, reps) = top(e, session)
        val (oldWeight, oldReps) = top(e, before)
        val gain = gain(e, weight, oldWeight).let { if (it == 0.0) (reps - oldReps).toDouble() else it }
        return if (gain > 0) Outcome.BETTER else if (gain < 0) Outcome.LOWER else Outcome.SAME
    }

    /** The same sessions on the card and on the large chart. */
    fun shown(e: Exercise) = e.sessions.filter { it.sets.isNotEmpty() && !it.light }.takeLast(12)

    fun start(shown: List<GymSession>) = shown.dropLast(1).firstOrNull { comparable(it, shown.last()) }

    /** How much harder the last session is than the oldest comparable one of [shown], null when there is nothing to compare. */
    fun change(e: Exercise, shown: List<GymSession>): Double? = start(shown)?.let { gain(e, e.best(shown.last()), e.best(it)) }

    fun results(visit: GymVisit) = visit.done.map { (e, s) -> e to outcome(e, s) }

    fun headline(outcomes: List<Outcome>): String {
        val better = outcomes.count { it == Outcome.BETTER }
        return when {
            outcomes.isNotEmpty() && outcomes.all { it == Outcome.LIGHT } -> "Лайт: план і прогрес не змінились"
            outcomes.none { it == Outcome.BETTER || it == Outcome.SAME || it == Outcome.LOWER } -> "Поки немає з чим порівняти"
            better > 0 -> "$better ${GymText.count(better, "вправа", "вправи", "вправ")} краще, ніж минулого разу"
            Outcome.LOWER !in outcomes -> "Так само, як минулого разу"
            else -> "Цього разу без приросту"
        }
    }

    /** The card shown right after the workout of [date], null when nothing was recorded. */
    fun card(book: GymBook, date: String): LiveItem? {
        val visit = book.visits().firstOrNull { it.date == date } ?: return null
        val results = results(visit)
        val records = records(book).filter { it.date == date }.map { it.exercise }
        val better = results.count { it.second == Outcome.BETTER }
        return LiveItem("result", visit.days.joinToString(" + "), headline(results.map { it.second }),
            short = if (better > 0) "+$better" else "Готово", result = GymResult(results.map { (e, outcome) ->
                val record = records.any { it === e }
                Triple(e.name, if (record) "рекорд" else when (outcome) {
                    Outcome.BETTER -> "краще"
                    Outcome.SAME -> "так само"
                    Outcome.LOWER -> "нижче"
                    Outcome.OTHER_ORDER -> "інший порядок"
                    Outcome.FIRST -> "вперше"
                    Outcome.LIGHT -> "лайт"
                }, record || outcome == Outcome.BETTER)
            }))
    }

    data class Record(val exercise: Exercise, val set: GymSet, val date: String)

    /** A record is the hardest weight so far, or more repetitions with it. Two earlier sessions make it meaningful. */
    fun records(book: GymBook): List<Record> = book.exercises.mapNotNull { e ->
        val all = e.sessions.filter { it.sets.isNotEmpty() && !it.light }
        (all.lastIndex downTo 2).firstNotNullOfOrNull { i ->
            val earlier = all.take(i).flatMap { it.sets }
            val hardest = earlier.maxOf { gain(e, it.weight, 0.0) }
            all[i].takeIf { it.date.isNotEmpty() }?.sets
                ?.filter { set -> gain(e, set.weight, 0.0) >= hardest && earlier.none { it.weight == set.weight && it.reps >= set.reps } }
                ?.maxWithOrNull(compareBy({ gain(e, it.weight, 0.0) }, { it.reps }))
                ?.let { Record(e, it, all[i].date) }
        }
    }.sortedByDescending { it.date }

    /** Exercises of the last workout come first, then the ones with the longest history. */
    fun featured(book: GymBook): List<Exercise> {
        val last = book.visits().firstOrNull()?.done?.map { it.first }.orEmpty()
        val known = book.exercises.filter { shown(it).isNotEmpty() }
        return (last.filter { shown(it).size > 1 } + known.sortedByDescending { it.sessions.size }).distinctBy { System.identityHashCode(it) }.take(4)
    }

    /** Four whole weeks from Monday, the current one is last. Null marks the days ahead. */
    fun rhythm(book: GymBook, today: LocalDate): List<Boolean?> {
        val dates = book.visits().map { it.date }.toSet()
        val from = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(3)
        return List(28) { from.plusDays(it.toLong()) }.map { if (it > today) null else it.toString() in dates }
    }
}

/** The best weight of each session. Harder is always higher, so the axis of a counterweight is turned over. */
class ChartView(context: Context, private val e: Exercise, private val shown: List<GymSession>, private val large: Boolean) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        textAlign = Paint.Align.CENTER
        textSize = 14 * resources.displayMetrics.scaledDensity
    }
    private val line = Path()
    private var drawn = 1f
    private var animator: ValueAnimator? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun reveal() = apply {
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400
            interpolator = DecelerateInterpolator()
            addUpdateListener { drawn = it.animatedValue as Float; invalidate() }
            drawn = 0f
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthSpec),
        ((if (large) 130 else 44) * density + if (large) paint.textSize else 0f).toInt())

    override fun onDraw(canvas: Canvas) {
        if (shown.isEmpty()) return
        val values = shown.map { e.best(it) * if (e.load == Load.HELP) -1 else 1 }
        val low = values.min()
        val span = values.max() - low
        val dot = (if (large) 7 else 5) * density
        val side = if (large) maxOf(dot, listOf(shown.first(), shown.last()).maxOf { paint.measureText(GymBook.number(e.best(it))) } / 2) else dot
        val top = dot + if (large) paint.textSize + 8 * density else 0f
        val bottom = height - dot - if (large) 10 * density else 0f
        fun x(i: Int) = if (values.size == 1) (if (large) width / 2f else side) else side + i * (width - 2 * side) / (values.size - 1)
        fun y(i: Int) = if (span == 0.0) (top + bottom) / 2 else (bottom - (bottom - top) * ((values[i] - low) / span)).toFloat()
        line.rewind()
        values.indices.forEach { if (it == 0) line.moveTo(x(it), y(it)) else line.lineTo(x(it), y(it)) }
        val edge = if (values.size == 1) width.toFloat() else x(0) + (x(values.lastIndex) - x(0)) * drawn + side
        canvas.save()
        canvas.clipRect(0f, 0f, edge, height.toFloat())
        if (large && values.size > 1) {
            val area = Path(line).apply {
                lineTo(x(values.lastIndex), height.toFloat())
                lineTo(x(0), height.toFloat())
                close()
            }
            paint.style = Paint.Style.FILL
            paint.color = INNER
            canvas.drawPath(area, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (if (large) 4 else 3) * density
        paint.color = OLIVE
        canvas.drawPath(line, paint)
        paint.style = Paint.Style.FILL
        for (i in values.indices) {
            if (!large && i != values.lastIndex) continue
            paint.color = OLIVE
            canvas.drawCircle(x(i), y(i), dot, paint)
            if (!large) continue
            if (!Progress.comparable(shown[i], shown.last())) {
                paint.color = INNER
                canvas.drawCircle(x(i), y(i), dot - 3 * density, paint)
            }
            if (values.size > 6 && i != 0 && i != values.lastIndex) continue
            paint.color = TEXT
            canvas.drawText(GymBook.number(e.best(shown[i])), x(i), y(i) - dot - 6 * density, paint)
        }
        canvas.restore()
    }

    private companion object {
        const val OLIVE = 0xffd6e5a8.toInt()
        const val INNER = 0xff34392d.toInt()
        const val TEXT = 0xfff0f2e8.toInt()
    }
}

/** Seven days in a row, a filled square is a workout. */
private class RhythmView(context: Context, private val days: List<Boolean?>) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gap = 5 * resources.displayMetrics.density

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(width, ((width - 6 * gap) / 7 * 4 + 3 * gap).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val size = (width - 6 * gap) / 7
        days.forEachIndexed { i, done ->
            paint.color = if (done == true) 0xffd6e5a8.toInt() else 0xff34392d.toInt()
            paint.alpha = if (done == null) 90 else 255
            val x = i % 7 * (size + gap)
            val y = i / 7 * (size + gap)
            canvas.drawRoundRect(x, y, x + size, y + size, size / 3, size / 3, paint)
        }
    }
}

/** "4/6" on the same scalloped shape as the buttons of the player. */
private class BadgeView(context: Context, private val label: String) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val shape = Path().apply {
        for (i in 0 until 360 step 3) {
            val a = Math.toRadians(i.toDouble()).toFloat()
            val r = 44 + 3.5f * cos(12 * a)
            if (i == 0) moveTo(r, 0f) else lineTo(r * cos(a), r * sin(a))
        }
        close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(width / 96f, width / 96f)
        paint.color = 0xff1b2210.toInt()
        canvas.drawPath(shape, paint)
        paint.color = 0xffd6e5a8.toInt()
        paint.textSize = if (label.length > 3) 24f else 30f
        canvas.drawText(label, 0f, paint.textSize * .35f, paint)
    }
}

abstract class GymScreen : OliveActivity() {
    private val locale = Locale.forLanguageTag("uk")

    protected fun date(raw: String, pattern: String) = try {
        LocalDate.parse(raw).format(DateTimeFormatter.ofPattern(pattern, locale))
    } catch (_: java.time.DateTimeException) { raw }

    protected fun label(s: GymSession) = if (s.date.isEmpty()) "з нотаток" else date(s.date, "d MMM")

    protected fun change(e: Exercise, shown: List<GymSession>): String {
        val start = Progress.start(shown) ?: return "Поки немає з чим порівняти"
        val gain = Progress.change(e, shown)!!
        return GymText.change(e, gain) + (if (gain == 0.0) ", як і " else ", ніж ") + if (start.date.isEmpty()) (if (gain == 0.0) "в нотатках" else "у нотатках") else date(start.date, "d MMMM")
    }

    protected fun View.opens(action: () -> Unit) {
        foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x446f8053), null, shape(-1, 26))
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { action() }
    }

    /** One of two equal columns, as tall as its neighbour. */
    private fun LinearLayout.tile(block: LinearLayout.() -> Unit) = card(block).also {
        it.setPadding(dp(16), dp(12), dp(16), dp(14))
        it.layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
            topMargin = dp(12)
            gravity = Gravity.TOP
            if (childCount > 1) marginStart = dp(12)
        }
    }

    private fun TextView.single() = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    protected fun LinearLayout.progress(book: GymBook, animate: Boolean) {
        val visit = book.visits().firstOrNull()
        if (Workout.active(this@GymScreen)) line("Поточне тренування з’явиться тут після «Завершити тренування».", 15f)
        if (visit == null) card { line(GymText.NO_VISITS) } else summary(visit)
        for (pair in Progress.featured(book).chunked(2)) row().apply {
            isBaselineAligned = false
            pair.forEach { widget(it, book, animate) }
            if (pair.size == 1) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(12) })
        }
        button("Усі вправи") { startActivity(Intent(this@GymScreen, GymExerciseActivity::class.java)) }
        if (visit == null) return
        row().apply {
            isBaselineAligned = false
            tile {
                val days = Progress.rhythm(book, LocalDate.now())
                line("Тренувань за 4 тижні: ${days.count { it == true }}", 16f, mainText).contentDescription =
                    "Тренувань за 4 тижні: ${days.count { it == true }}"
                addView(RhythmView(context, days), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
            }
            tile {
                line("Рекорди", 16f, mainText)
                val records = Progress.records(book).take(4)
                if (records.isEmpty()) line("З’являться, коли перевершиш усі попередні рази, а їх буде хоча б два.", 14f)
                for ((e, set) in records) row().apply {
                    line(e.name, 14f, mainText).single().layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    line(GymBook.number(set.weight) + if (e.load == Load.LAPS) " " + GymText.laps(set) else " × ${set.reps}", 14f, olive).single()
                        .layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
                }
            }
        }
    }

    private fun LinearLayout.summary(visit: GymVisit) {
        val results = Progress.results(visit).map { (e, outcome) -> e.name to outcome }
        fun names(which: Outcome) = results.filter { it.second == which }.map { it.first }
        val better = names(Outcome.BETTER).size
        val compared = better + names(Outcome.SAME).size + names(Outcome.LOWER).size
        card {
            background = shape(olive, 32)
            setPadding(dp(20), dp(16), dp(20), dp(18))
            row().apply {
                column {
                    line("${visit.days.joinToString(" + ")}, ${date(visit.date, "d MMMM")}", 16f, ink)
                    line(Progress.headline(results.map { it.second }), 26f, ink)
                }.layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                if (compared > 0) addView(BadgeView(context, "$better/$compared"), LinearLayout.LayoutParams(dp(96), dp(96)).apply { marginStart = dp(12) })
            }
            if (compared > 0) row().apply {
                setPadding(0, dp(8), 0, dp(6))
                for (outcome in listOf(Outcome.BETTER, Outcome.SAME, Outcome.LOWER)) for (name in names(outcome)) addView(View(context).apply {
                    background = shape(if (outcome == Outcome.BETTER) ink else 0, 5).apply { if (outcome != Outcome.BETTER) setStroke(dp(2), ink) }
                }, LinearLayout.LayoutParams(0, dp(10), 1f).apply { if (childCount > 0) marginStart = dp(6) })
            }
            for ((label, which) in listOf("Так само" to Outcome.SAME, "Нижче" to Outcome.LOWER, "Інший порядок, не порівнюємо" to Outcome.OTHER_ORDER,
                "Вперше" to Outcome.FIRST, "Лайт" to Outcome.LIGHT)) names(which).let { if (it.isNotEmpty()) line("$label: ${it.take(3).joinToString(", ")}" + if (it.size > 3) " і ще ${it.size - 3}" else "", 14f, ink) }
            opens { startActivity(Intent(this@GymScreen, GymHistoryActivity::class.java)) }
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x336f8053), null, shape(-1, 32))
        }
    }

    private fun LinearLayout.widget(e: Exercise, book: GymBook, animate: Boolean) = tile {
        val shown = Progress.shown(e)
        val change = Progress.change(e, shown) ?: 0.0
        line(e.name, 16f, mainText).single()
        row().apply {
            val number = GymBook.number(e.best(shown.last()))
            val unit = if (e.load == Load.HELP) "противага" else GymText.unit(e, e.best(shown.last()))
            line("", 30f, mainText).single().apply {
                text = android.text.SpannableString("$number $unit").apply {
                    setSpan(android.text.style.RelativeSizeSpan(.5f), number.length, length, 0)
                }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            }
            if (change != 0.0) line(GymText.signed(e, change), 14f, if (change > 0) olive else muted).layoutParams =
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        }
        addView(ChartView(context, e, shown, false).apply { if (animate) reveal() }, MATCH_PARENT, WRAP_CONTENT)
        contentDescription = "${e.name}, ${GymBook.number(e.best(shown.last()))} ${GymText.unit(e, e.best(shown.last()))}. ${change(e, shown)}"
        opens {
            val day = book.days.indexOfFirst { d -> d.exercises.any { it === e } }
            startActivity(Intent(this@GymScreen, GymExerciseActivity::class.java)
                .putExtra("day", day).putExtra("index", book.days[day].exercises.indexOfFirst { it === e }))
        }
    }
}

/** One exercise on a large chart and the rest of the day below it. */
class GymExerciseActivity : GymScreen() {
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private var day = 0
    private var index = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        day = savedInstanceState?.getInt("day") ?: intent.getIntExtra("day", 0)
        index = savedInstanceState?.getInt("index") ?: intent.getIntExtra("index", 0)
        scroll = page {
            line("Вправи", 32f, mainText)
            body = column {}
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("day", day)
        outState.putInt("index", index)
    }

    override fun onResume() {
        super.onResume()
        draw(false)
    }

    private fun draw(animate: Boolean) {
        val book = Workout.finished(this)
        body.removeAllViews()
        if (book.exercises.isEmpty()) { body.card { line("Вправ ще немає. Додай першу у вкладці «Сьогодні».") }; return }
        day = day.coerceIn(book.days.indices)
        val list = book.days[day].exercises
        index = index.coerceIn(0, list.lastIndex.coerceAtLeast(0))
        body.choice(book.days.mapIndexed { i, it -> it.name to i }, day) { day = it; index = 0; draw(true) }
        if (list.isEmpty()) { body.card { line("У цьому дні ще немає вправ.") }; return }
        body.chart(list[index], animate)
        list.forEachIndexed { i, e ->
            val best = Progress.shown(e).lastOrNull()?.let { GymBook.number(e.best(it)) } ?: "—"
            val open = i == index
            body.row().apply {
                minimumHeight = dp(48)
                setPadding(dp(18), 0, dp(18), 0)
                background = shape(if (open) inner else 0, 24)
                (layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (i == 0) 12 else 4)
                isSelected = open
                line(e.name, 16f, mainText).layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                line(best, 16f, olive).layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                opens {
                    index = i
                    scroll.smoothScrollTo(0, 0)
                    draw(true)
                }
            }
        }
    }

    private fun LinearLayout.chart(e: Exercise, animate: Boolean) = card {
        background = shape(surface, 32)
        line(e.name, 18f, mainText)
        val done = e.sessions.filter { it.sets.isNotEmpty() }
        val shown = Progress.shown(e)
        if (shown.isEmpty()) { line(if (done.isEmpty()) "Ще немає записів" else "Поки лише «Лайт». Результат з’явиться після звичайного тренування."); return@card }
        val number = GymBook.number(e.best(shown.last()))
        line("", 44f, mainText).text = android.text.SpannableString("$number ${GymText.unit(e, e.best(shown.last()))}").apply {
            setSpan(android.text.style.RelativeSizeSpan(.38f), number.length, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(muted), number.length, length, 0)
        }
        val change = Progress.change(e, shown)
        line(change(e, shown), 16f, if ((change ?: 0.0) > 0) olive else muted)
        if (shown.size > 1) {
            addView(ChartView(context, e, shown, true).apply { if (animate) reveal() }, MATCH_PARENT, WRAP_CONTENT)
            row().apply {
                line(label(shown.first()), 14f).layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                line(label(shown.last()), 14f).layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            }
            if (e.load == Load.HELP) line("Лінія вгору означає менше противаги, тобто важче.", 14f)
            if (shown.any { !Progress.comparable(it, shown.last()) }) line("Порожня крапка: іншим був порядок вправ, тому не порівнюємо.", 14f)
        }
        fun LinearLayout.sessions(list: List<GymSession>) = list.forEach { s ->
            line((if (s.date.isEmpty()) "З нотаток" else date(s.date, "d MMM yyyy")) + (if (s.place > 0) " · була ${s.place}-ю" else "") + if (s.light) " · лайт" else "", 14f)
                .setPadding(0, dp(8), 0, 0)
            line(GymText.sets(s), 15f, mainText)
        }
        sessions(done.takeLast(2).reversed())
        if (done.size < 3) return@card
        val rest = column { visibility = View.GONE; sessions(done.dropLast(2).reversed()) }
        lateinit var more: Button
        more = button("Усі підходи") {
            smooth(body)
            rest.visibility = View.VISIBLE
            more.visibility = View.GONE
        }
    }
}

class GymHistoryActivity : GymScreen() {
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page {
            line("Усі тренування", 32f, mainText)
            body = column {}
        }
    }

    override fun onResume() {
        super.onResume()
        draw()
    }

    private fun edit(e: Exercise, session: GymSession, at: Int) {
        val old = session.sets[at]
        val laps = e.load == Load.LAPS
        lateinit var weight: EditText
        var reps: EditText? = null
        fun load() = GymBook.weight("${weight.text}", e.load)
        fun count() = reps?.let { it.text.toString().toIntOrNull()?.takeIf { n -> n > 0 } } ?: old.reps.takeIf { laps }
        // An untouched field may show a shortened number, and the record must keep the whole one.
        var shown = "" to ""
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            row().apply {
                weight = weight(e.load, old.weight)
                if (!laps) reps = number("Повторень", "${old.reps}", 3, View.generateViewId())
            }
            row().apply {
                for ((sign, up) in listOf("−" to false, "+" to true)) button(sign) {
                    weight.setText(GymBook.number(e.step(load() ?: old.weight, up)))
                }.contentDescription = (if (up) "Більше: " else "Менше: ") + if (laps) "кола" else "вага"
                reps?.let { field ->
                    for ((sign, by) in listOf("−" to -1, "+" to 1)) button(sign) {
                        field.setText("${((count() ?: old.reps) + by).coerceIn(1, 999)}")
                    }.contentDescription = (if (by > 0) "Більше: " else "Менше: ") + "повторення"
                }
            }
        }
        shown = "${weight.text}" to "${reps?.text}"
        val dialog = AlertDialog.Builder(this).setTitle("${e.name}, підхід ${at + 1}").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Зберегти", null).setNegativeButton("Скасувати", null)
            .setNeutralButton("Видалити підхід") { _, _ ->
                confirm("Видалити підхід ${GymText.set(e, old)}?", "${e.name}, ${date(session.date, "d MMMM")}. " + when {
                    session.sets.size > 1 -> "Решта підходів залишиться."
                    session.memo.isEmpty() -> "Це єдиний підхід вправи того дня."
                    else -> "Це єдиний підхід вправи того дня. Разом із ним зникне примітка: ${session.memo}"
                }) {
                    fix(session, at, null)
                }
            }.show()
        dialog.dress()
        // Its own listener keeps the dialog open until both numbers make sense.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val kg = if ("${weight.text}" == shown.first) old.weight else load()
            val times = if ("${reps?.text}" == shown.second) old.reps else count()
            if (kg == null) weight.error = "Перевір число"
            if (times == null) reps?.error = "Від 1 до 999"
            if (kg == null || times == null) return@setOnClickListener
            dialog.dismiss()
            if (kg != old.weight || times != old.reps) fix(session, at, old.copy(weight = kg, reps = times))
        }
    }

    private fun fix(session: GymSession, at: Int, set: GymSet?) {
        if (!Workout.fix(this, session, at, set)) Toast.makeText(this, "Записи щойно змінилися. Спробуй ще раз.", Toast.LENGTH_LONG).show()
        draw()
    }

    private fun draw() {
        body.removeAllViews()
        val visits = Workout.book(this).visits()
        if (visits.isEmpty()) body.card { line(GymText.NO_VISITS) }
        else body.line("Помилка в записі? Торкнися підходу, щоб виправити його.", 15f)
        for (visit in visits) body.card {
            line(date(visit.date, "d MMMM, EEEE"), 20f, mainText)
            line("${visit.days.joinToString(" + ")} · підходів ${visit.done.sumOf { it.second.sets.size }}" + if (visit.done.any { it.second.light }) " · лайт" else "")
            visit.done.forEachIndexed { i, (exercise, session) ->
                line("${i + 1}. ${exercise.name}", 16f, mainText)
                session.sets.indices.chunked(4).forEach { line ->
                    row().apply {
                        for (at in line) button(GymText.set(exercise, session.sets[at])) { edit(exercise, session, at) }.contentDescription =
                            "${exercise.name}, підхід ${at + 1}: ${GymText.set(exercise, session.sets[at])}. Виправити"
                        for (i in 0 until childCount) getChildAt(i).setPadding(dp(4), dp(10), dp(4), dp(10))
                        repeat(4 - line.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) }) }
                    }
                }
            }
            if (!Workout.running(this@GymHistoryActivity, visit.date)) {
                val light = visit.done.all { it.second.light }
                fun mark() {
                    Workout.setLight(this@GymHistoryActivity, visit.date, !light)
                    draw()
                }
                button(if (light) "✓ Лайт" else "Позначити «Лайт»", light) {
                    if (light || visit.done.none { it.second.light }) mark()
                    else confirm("Позначити «Лайт» увесь день?", "Зараз так позначені лише деякі вправи. Повернути саме їх потім не вийде.", "Позначити") { mark() }
                }
            }
            button("Видалити тренування") {
                val title = date(visit.date, "d MMMM")
                confirm("Видалити тренування за $title?", "Зникнуть підходи цього дня. Вправи й інші дні залишаться.") {
                    Workout.save(this@GymHistoryActivity, Workout.book(this@GymHistoryActivity).removeVisit(visit.date))
                    draw()
                }
            }
        }
    }
}
