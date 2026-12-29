package dev.pixel.capsule

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.*
import android.widget.*

class GymActivity : OliveActivity() {
    private var scroll: ScrollView? = null
    private var menu = -1
    private var typed = ""
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "gym") draw() }

    private fun <T> LinearLayout.choice(options: List<Pair<String, T>>, selected: T?, pick: (T) -> Unit) = row().apply {
        for ((label, value) in options) button(label, value == selected) { pick(value) }.apply {
            isSelected = value == selected
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
    }

    private fun weights(sets: List<GymSet>) = sets.joinToString(" · ") { GymBook.number(it.weight) }

    private fun edit(day: Int, index: Int, change: (Exercise) -> Exercise) =
        Workout.save(this, Workout.book(this).change(day, index, change))

    private fun LinearLayout.exercise(day: Int, index: Int, e: Exercise, last: Int) = card {
        val now = this@GymActivity
        val today = Workout.today(now, e)
        val plan = Workout.plan(now, e)
        val count = today?.sets?.size ?: 0
        row().apply {
            val open = {
                if (!Workout.active(now)) Workout.start(now, day)
                Workout.select(now, index)
            }
            addView(LinearLayout(now).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(48)
                setOnClickListener { open() }
                line(e.name, 18f, if (Workout.active(now) && index == Workout.index(now)) olive else mainText)
                line(when {
                    count > 0 -> "Сьогодні ${weights(today!!.sets)}" + if (count >= plan.size) " · готово" else " · $count/${plan.size}"
                    e.sessions.isEmpty() -> "Нова вправа"
                    else -> "План ${weights(plan)}"
                })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val more = button("⋯") { menu = if (menu == index) -1 else index; draw() }
            more.contentDescription = "Налаштувати: ${e.name}"
            more.layoutParams = LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginStart = dp(8) }
        }
        if (menu != index) return@card
        val basis = Workout.basis(now, e)
        if (basis != null && basis.sets.isNotEmpty()) {
            line("Сьогодні. Минулого разу ${GymBook.show(basis.sets)}")
            choice(listOf("Важче" to true, "Так само" to false), e.harder(basis, Workout.book(now).min)) {
                Workout.setHarder(now, day, index, basis, it)
            }
        }
        line("Вага росте від, повторень")
        choice(listOf("Як усі" to 0, "6" to 6, "8" to 8, "10" to 10, "12" to 12), e.min) { min -> edit(day, index) { it.copy(min = min) } }
        line("Відпочинок")
        choice(listOf("1:00" to 60, "1:30" to 90, "2:00" to 120, "3:00" to 180), e.rest) { rest -> edit(day, index) { it.copy(rest = rest) } }
        line("Число в підході")
        choice(Load.entries.map { it.label to it }, e.load) { load -> edit(day, index) { it.copy(load = load) } }
        row().apply {
            button("Вище") { move(day, index, index - 1) }.isEnabled = index > 0
            button("Нижче") { move(day, index, index + 1) }.isEnabled = index < last
        }
    }

    private fun move(day: Int, from: Int, to: Int) {
        val current = Workout.index(this)
        menu = to
        Workout.save(this, Workout.book(this).move(day, from, to))
        if (current == from) Workout.select(this, to) else if (current == to) Workout.select(this, from)
    }

    private fun draw() {
        val book = Workout.book(this)
        val day = Workout.day(this)
        val active = Workout.active(this)
        val top = scroll?.scrollY ?: 0
        scroll = page {
            line("Тренування", 32f, mainText)
            if (book.days.isEmpty()) line("Встав свої нотатки або додай першу вправу нижче.")
            else {
                choice(book.days.mapIndexed { i, it -> it.name to i }, day) { menu = -1; Workout.showDay(this@GymActivity, it) }
                if (active) button("Завершити тренування") { Workout.finish(this@GymActivity) }
                else if (book.days[day].exercises.isNotEmpty())
                    button("Почати тренування", true) { Workout.start(this@GymActivity, day) }
                if (active && !prefs.getBoolean("enabled", false)) line("Капсулу вимкнено. Увімкни її на екрані «Моя капсула».")
            }
            val list = book.days.getOrNull(day)?.exercises.orEmpty()
            list.forEachIndexed { i, e -> exercise(day, i, e, list.lastIndex) }
            card {
                val input = field("Нова вправа, наприклад: Планка 20х12 // 25х12",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, typed)
                button("Додати") {
                    val next = book.add(day, input.text.toString())
                    if (next === book) input.error = "Напиши назву вправи"
                    else { typed = ""; input.setText(""); Workout.save(this@GymActivity, next) }
                }
                input.setOnFocusChangeListener { _, _ -> typed = input.text.toString() }
            }
            if (book.days.isNotEmpty()) card {
                line("Коли вага росте", 20f, mainText)
                line("Досить стільки повторень в останньому підході. Для окремої вправи поріг змінюється в «⋯».")
                choice(listOf(6, 8, 10, 12).map { "$it" to it }, book.min) { Workout.save(this@GymActivity, book.copy(min = it)) }
            }
            button("Усі записи текстом") { startActivity(Intent(this@GymActivity, GymTextActivity::class.java)) }
        }
        scroll?.post { scroll?.scrollTo(0, top) }
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(changed)
        draw()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        super.onPause()
    }
}

/** Import, backup, renaming and deleting are all plain text editing. */
class GymTextActivity : OliveActivity() {
    private lateinit var input: EditText
    private var warned: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page {
            line("Усі записи", 32f, mainText)
            line("Назва вправи, під нею рядок на кожне тренування: 45х12 // 50х12. Новий день починається з #. Найсвіжіше тренування внизу.")
            button("Зберегти", true) { save() }
            row().apply {
                button("Відкрити файл") {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("text/*"), 1)
                }
                button("Поділитися копією") {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, Workout.book(this@GymTextActivity).write()), null))
                }
            }
            val book = Workout.book(this@GymTextActivity)
            input = field("Записи", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, if (book.days.isEmpty()) "" else book.write())
            input.id = R.id.records
            input.gravity = Gravity.TOP
            input.minLines = 12
        }
    }

    private fun save() {
        val text = input.text.toString()
        val fresh = GymBook.read(text)
        fun count(book: GymBook) = book.exercises.sumOf { it.sessions.size }
        val now = count(fresh)
        val before = count(Workout.book(this))
        if (now < before && warned != text) {
            warned = text
            say("Стане менше записів: $now замість $before. Торкнися «Зберегти» ще раз, щоб підтвердити.")
            return
        }
        Workout.save(this, fresh)
        say("Збережено: вправ ${fresh.exercises.size}, тренувань $now")
        finish()
    }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data?.takeIf { resultCode == Activity.RESULT_OK } ?: return
        try {
            contentResolver.openInputStream(uri)?.use { input.setText(it.readBytes().decodeToString()) }
        } catch (_: java.io.IOException) { say("Не вдалося прочитати файл") }
    }
}
