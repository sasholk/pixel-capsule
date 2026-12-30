package dev.pixel.capsule

import android.app.AlarmManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GymTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val notes = """
        ПЕРШИЙ/ДЕНЬ
        Станок А
        40х12//45х12//50х10//55х9
        Станок Б 20х12 // 20х12 // 20х7
        Бруси | противага
        50х10 // 50х10+3 | місце 1
        60х10 // 60х10
        ДРУГИЙ
        Випади | кола
        6х10 // 7х10
    """.trimIndent()

    private fun weights(sets: List<GymSet>) = sets.map { it.weight }

    @Test fun nextDayFollowsTheLastTrainedOne() {
        val book = GymBook.read(notes)
        assertNull(book.next())
        fun trained(from: GymBook, day: Int, date: String) = from.change(day, 0) {
            it.copy(sessions = it.sessions + GymSession(listOf(GymSet(10.0, 8)), date, 1))
        }
        val first = trained(book, 0, "2026-12-20")
        assertEquals(1, first.next())
        assertEquals(0, trained(first, 1, "2026-12-22").next())
        assertEquals("A day without exercises is skipped", 2, first.copy(days = first.days.toMutableList().apply { add(1, GymDay("Порожній")) }).next())
    }

    @Before fun clean() {
        File(context.filesDir, "gym.txt").delete()
        context.prefs.edit().clear().commit()
        Workout.forget()
    }

    @Test fun notesSurviveTheTextFormat() {
        val book = GymBook.read(notes)
        assertEquals(listOf("Перший/день", "Другий"), book.days.map { it.name })
        assertEquals(listOf("Станок А", "Станок Б", "Бруси", "Випади"), book.exercises.map { it.name })
        assertEquals("+3", book.exercises[2].sessions[0].sets[1].note)
        assertEquals(book, GymBook.read(book.write()))
        val added = book.add(1, "TRX 20х12")
        assertEquals("TRX", GymBook.read(added.write()).days[1].exercises.last().name)
    }

    @Test fun weightGrowsByTheRule() {
        val (ladder, equal, dips, laps) = GymBook.read(notes).exercises
        assertEquals(listOf(45.0, 50.0, 55.0, 60.0), weights(ladder.plan("", false, 8)))
        assertEquals(listOf(40.0, 45.0, 50.0, 55.0), weights(ladder.plan("", false, 12)))
        assertEquals(listOf(20.0, 20.0, 20.0), weights(equal.plan("", false, 8)))
        assertEquals(listOf(22.5, 22.5, 22.5), weights(equal.copy(min = 6).plan("", false, 8)))
        val told = ladder.sessions[0].copy(harder = false)
        assertEquals(listOf(40.0, 45.0, 50.0, 55.0), weights(ladder.copy(sessions = listOf(told)).plan("", false, 8)))
        // Less counterweight is harder, and the first place is compared with the first place.
        assertEquals(listOf(45.0, 45.0), weights(dips.plan("", true, 8)))
        assertEquals(listOf(55.0, 55.0), weights(dips.plan("", false, 8)))
        assertEquals(listOf(7.0, 8.0), weights(laps.plan("", false, 8)))
    }

    @Test fun nothingIsLostSilently() {
        assertNull(GymBook.doubt(notes))
        assertNull(GymBook.doubt(GymBook.read(notes).write()))
        assertNull(GymBook.doubt("Гравітрон 40x10 // 27,5x8 | противага"))
        assertEquals("40х12//50//55х9", GymBook.doubt("40х12//50//55х9"))
        assertEquals("40х12, 45х10", GymBook.doubt("40х12, 45х10"))
        val added = GymBook.read(notes).add(0, "Гравітрон 40х10 | противага | болить плече").exercises.first { it.name == "Гравітрон" }
        assertEquals(Load.HELP, added.load)
        assertEquals("болить плече", GymBook.read(GymBook(listOf(GymDay("Д", listOf(added)))).write()).exercises[0].sessions[0].memo)
    }

    @Test fun shortDayKeepsThePlan() {
        val e = GymBook.read("А\n40х12//45х12//50х10\n45х12").exercises[0]
        assertEquals(listOf(45.0, 50.0, 55.0), weights(e.plan("", false, 8)))
    }

    @Test fun chosenCountShapesThePlan() {
        val book = GymBook.read("# Д\nА | підходів 3\n40х12//45х12//50х12//55х10\n45х12//50х12\nБ | противага | підходів 2\n60х9//50х9//55х9\nВ | підходів 5\n20х5//20х5")
        assertEquals(book, GymBook.read(book.write()))
        val (a, b, c) = book.exercises
        // The missed third set comes from the day before, already without its easiest set.
        assertEquals(listOf(50.0, 55.0, 60.0), weights(a.plan("", false, 8)))
        assertEquals(listOf(50.0, 55.0), weights(b.plan("", false, 12)))
        assertEquals(List(5) { 20.0 }, weights(c.plan("", false, 8)))
        // The capsule shows the next time right after the last set, also after one more than chosen.
        assertEquals(listOf(50.0, 55.0, 60.0), weights(a.next(a.sessions[0], true)))
        assertTrue(!a.harder(GymSession(GymBook.sets("45х12//50х12//55х5//20х15")), 8))
        assertEquals(2, Exercise("Г", count = 2).plan("", false, 8).size)
    }

    @Test fun renamingKeepsTheRecords() {
        val book = GymBook.read(notes)
        val named = book.rename(0, null, "Верх")!!.rename(0, 0, "Жим / нахил 2")!!
        assertEquals(listOf("Верх", "Другий"), named.days.map { it.name })
        assertEquals(book.exercises.map { it.sessions }, named.exercises.map { it.sessions })
        assertEquals(named, GymBook.read(named.write()))
        for (bad in listOf("", "Жим | противага", "# Жим", "Жим 50х12", "вага росте від 5", "А\nБ", "Жим *")) assertNull(bad, book.rename(0, 0, bad))
    }

    @Test fun renamingDuringAWorkoutKeepsTheTypedWeight() {
        Workout.save(context, GymBook.read("# Д\nА\n40х12//40х5"))
        Workout.start(context, 0)
        Workout.command(context, "w+")
        val typed = Workout.card(context)!!.current
        Workout.adjust(context, Workout.book(context).rename(0, 0, "Б")!!)
        val card = Workout.card(context)!!
        assertEquals("Б", card.name)
        assertEquals(45.0, typed.weight, 0.0)
        assertEquals(typed, card.current)
    }

    @Test fun lastChartLabelIsWhole() {
        val sets = listOf(100.0, 75.0, 100.0).map { GymSession(listOf(GymSet(it, 10))) }
        val chart = ChartView(context, Exercise("А", sessions = sets), sets, true)
        chart.measure(android.view.View.MeasureSpec.makeMeasureSpec(320, android.view.View.MeasureSpec.EXACTLY), 0)
        chart.layout(0, 0, 320, chart.measuredHeight)
        val image = Bitmap.createBitmap(320, chart.height, Bitmap.Config.ARGB_8888).also { chart.draw(Canvas(it)) }
        fun lit(columns: IntRange) = columns.count { x -> (0 until 14).any { y -> image.getPixel(x, y) ushr 24 > 128 } }
        assertTrue(lit(0..159) > 0)
        assertEquals(lit(0..159).toDouble(), lit(160..319).toDouble(), 1.0)
    }

    @Test fun orderAndHistory() {
        Workout.save(context, GymBook.read("""
            # А
            Перша
            30х12 | місце 1 | 2026-12-01
            40х12 | місце 1 | 2026-12-03
            Бруси | противага
            60х10 | місце 2 | 2026-12-01
            50х10 | місце 1 | 2026-12-05
            70х10 | місце 2 | 2026-12-07
            Третя
            20х12 | місце 1 | 2026-12-07
        """.trimIndent()))
        fun plan(name: String) = Workout.plan(context, Workout.book(context).exercises.first { it.name == name })[0].weight
        assertEquals(45.0, plan("Перша"), 0.0)
        assertEquals(65.0, plan("Бруси"), 0.0)
        Workout.start(context, 0)
        assertEquals(45.0, plan("Перша"), 0.0)
        Workout.select(context, 2)
        Workout.move(context, 0, 1, 0)
        assertEquals("Третя", Workout.card(context)!!.name)
        Workout.move(context, 0, 2, 0)
        assertEquals("Третя", Workout.card(context)!!.name)
        Workout.finish(context)
        Workout.move(context, 0, 1, 0)
        assertEquals(45.0, plan("Бруси"), 0.0)
        val visits = Workout.book(context).visits()
        assertEquals(listOf("2026-12-07", "2026-12-05", "2026-12-03", "2026-12-01"), visits.map { it.date })
        assertEquals(listOf("Третя", "Бруси"), visits[0].done.map { it.first.name })
        val left = Workout.book(context).removeVisit("2026-12-07")
        assertEquals(3, left.visits().size)
        assertEquals(3, left.exercises.size)
        Workout.start(context, 0)
        Workout.select(context, 2)
        val open = Workout.card(context)!!.name
        Workout.remove(context, 0, 0)
        assertEquals(open, Workout.card(context)!!.name)
        assertEquals(2, Workout.book(context).exercises.size)
    }

    @Test fun capsuleTapsAndTimers() {
        Workout.save(context, GymBook.read(notes))
        Clocks.startTimer(context, 600)
        Workout.start(context, 0)
        assertNull(Workout.card(context)!!.rest)
        Workout.finish(context)
        assertNotNull(Clocks.timerLeft(context))
        Workout.start(context, 0)
        Workout.command(context, "w+")
        Workout.save(context, Workout.book(context).move(0, 0, 1))
        assertEquals(20.0, Workout.card(context)!!.current.weight, 0.0)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        repeat(3) { Workout.tap(context, "ok") }
        assertEquals(1, Workout.card(context)!!.done)
        assertNotNull(Workout.card(context)!!.rest)
        // The rest ends right under the finger.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(90_200))
        Workout.tap(context, "ok")
        assertEquals(1, Workout.card(context)!!.done)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        Workout.tap(context, "ok")
        assertEquals(2, Workout.card(context)!!.done)
    }

    @Test fun oneMoreSet() {
        Workout.save(context, GymBook.read("# Д\nПерша\n20х12\nДруга | противага\n30х12"))
        Workout.start(context, 0)
        fun card() = Workout.card(context)!!
        fun send(vararg commands: String) = commands.forEach { Workout.command(context, it) }
        assertEquals("Перша · 22.5 кг × 12", Workout.upcoming(context))
        send("ok")
        assertEquals("Друга · 25 кг противаги × 12", Workout.upcoming(context))
        shot("over-rest")
        send("extra")
        assertNull(card().next)
        assertEquals(2, card().sets.size)
        assertEquals("Перша · 22.5 кг × 12", Workout.upcoming(context))
        send("extra")
        assertNotNull(card().next)
        send("skip", "extra", "r-")
        shot("extra")
        send("ok")
        assertNotNull(card().next)
        assertEquals(listOf(GymSet(22.5, 12), GymSet(22.5, 11)), Workout.book(context).exercises[0].sessions.last().sets)
        send("following", "ok")
        assertNull(Workout.upcoming(context))
    }

    @Test fun restoringIsHonest() {
        val now = GymBook.read("# Д\nА\n20х12 | місце 1 | 2026-12-29")
        assertEquals(1, now.missing(GymBook.read("# Д\nА\n10х12\n15х12")))
        assertEquals(0, now.missing(GymBook.read("# Д\nА\n10х12\n20х12 | 2026-12-29")))
        Workout.save(context, GymBook.read("# Д\nА\n10х12\nБ\n20х12"))
        Workout.start(context, 0)
        Workout.replace(context, GymBook.read("# Г\nВ\n5х5\n# Д\nБ\n20х12\nА\n10х12"))
        assertEquals("А", Workout.card(context)!!.name)
        Workout.replace(context, GymBook.read("# Г\nВ\n5х5"))
        assertFalse(Workout.active(context))
    }

    @Test fun progressComparesOnlyWhatIsComparable() {
        val book = GymBook.read("""
            # А
            Перша
            30х12
            35х10
            40х8 | місце 1 | 2026-12-01
            40х10 | місце 1 | 2026-12-08
            Бруси | противага
            50х10 | місце 2 | 2026-12-01
            45х10 | місце 2 | 2026-12-08
            Третя
            20х12 | місце 1 | 2026-12-01
            15х12 | місце 3 | 2026-12-08
            Четверта
            20х12 | місце 3 | 2026-12-01
            20х11 | місце 4 | 2026-12-08
            Нова
            10х12 | місце 5 | 2026-12-08
        """.trimIndent())
        val visit = book.visits().first()
        assertEquals(listOf(Outcome.BETTER, Outcome.BETTER, Outcome.OTHER_ORDER, Outcome.LOWER, Outcome.FIRST),
            visit.done.map { Progress.outcome(it.first, it.second) })
        val (first, dips, third) = book.exercises
        assertEquals(10.0, Progress.change(first, first.sessions)!!, 0.0)
        assertEquals(5.0, Progress.change(dips, dips.sessions)!!, 0.0)
        assertEquals("−5", GymText.signed(dips, 5.0))
        assertNull(Progress.change(third, third.sessions))
        // Undated notes set the bar, and two earlier sessions are needed.
        assertEquals(listOf(GymSet(40.0, 10)), Progress.records(book).map { it.set })
        val matched = GymBook.read("А\n40х12\n30х12\n40х12 | 2026-12-08\n45х5 | 2026-12-09")
        assertEquals(listOf(GymSet(45.0, 5)), Progress.records(matched).map { it.set })
        val lighter = GymBook.read("А\n40х12\n40х12\n20х15 | 2026-12-08")
        assertTrue(Progress.records(lighter).isEmpty())
        val mixed = GymBook.read("А\n35х10\n40х10 | місце 1 | 2026-12-01\n40х10 | місце 2 | 2026-12-08").exercises[0]
        assertEquals(Outcome.BETTER, Progress.outcome(mixed, mixed.sessions.last()))
        val days = Progress.rhythm(book, java.time.LocalDate.parse("2026-12-09"))
        assertEquals(2, days.count { it == true })
        assertEquals(4, days.count { it == null })
        assertEquals(true, days[22])
    }

    @Test fun fixingOneSetTouchesNothingElse() {
        val text = "# День\nА\n40х10+3 // 40х10+3 | місце 1 | 2026-12-01 | важче | болить плече\n40х10+3 // 40х10+3 | місце 1 | 2026-12-03\nБ | кола\n6х10 | місце 2 | 2026-12-03"
        val book = GymBook.read(text)
        val session = book.exercises[0].sessions[0]
        val fixed = book.fix(session, 1, session.sets[1].copy(weight = 42.5, reps = 9))!!
        assertEquals(book.write().replaceFirst("// 40х10+3", "// 42.5х9+3"), fixed.write())
        assertEquals(fixed, GymBook.read(fixed.write()))
        assertNull("The capsule has replaced this session meanwhile", fixed.fix(session, 0, null))
        assertEquals(book.write().replaceFirst("40х10+3 // 40х10+3", "40х10+3"), book.fix(session, 0, null)!!.write())
        val laps = book.exercises[1].sessions[0]
        val removed = book.fix(laps, 0, null)!!
        assertEquals(listOf(2, 0), removed.exercises.map { it.sessions.size })
        assertEquals(removed, GymBook.read(removed.write()))
    }

    @Test fun fixingDuringAWorkoutKeepsItsState() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 | місце 1 | 2026-01-03\nБ\n20х10\nВ\n30х10"))
        Workout.start(context, 0)
        Workout.command(context, "w+")
        val typed = Workout.card(context)!!.current
        assertTrue(Workout.fix(context, Workout.book(context).exercises[0].sessions[0], 0, GymSet(40.0, 8)))
        assertEquals(typed, Workout.card(context)!!.current)
        Workout.command(context, "ok")
        Workout.select(context, 1)
        Workout.command(context, "ok")
        fun today(index: Int) = Workout.today(context, Workout.book(context).exercises[index])!!
        assertTrue(Workout.fix(context, today(0), 0, null))
        Workout.select(context, 2)
        Workout.command(context, "ok")
        assertEquals(listOf(2, 3), listOf(today(1).place, today(2).place))
    }

    @Test fun workoutHushesOnlyALoudRinger() {
        val audio = context.getSystemService(AudioManager::class.java)
        val loud = AudioManager.RINGER_MODE_NORMAL
        val vibrate = AudioManager.RINGER_MODE_VIBRATE
        val silent = AudioManager.RINGER_MODE_SILENT
        Workout.save(context, GymBook.read("# День\nА\n40х10"))
        fun after(before: Int, during: Int? = null, end: () -> Unit = { Workout.finish(context) }): Pair<Int, Int> {
            audio.ringerMode = before
            Workout.start(context, 0)
            val hushed = audio.ringerMode
            during?.let { audio.ringerMode = it }
            end()
            return hushed to audio.ringerMode
        }
        assertEquals(vibrate to loud, after(loud))
        assertEquals("It was quiet before", vibrate to vibrate, after(vibrate))
        assertEquals(silent to silent, after(silent))
        assertEquals("Chosen by hand", vibrate to silent, after(loud, silent))
        assertEquals("Loud and then quiet again by hand", vibrate to vibrate, after(loud, loud) {
            Workout.command(context, "w+")
            audio.ringerMode = vibrate
            Workout.finish(context)
        })
        assertEquals("A forgotten workout", vibrate to loud, after(loud) {
            val alarms = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
            val pending = shadowOf(alarms.single { shadowOf(it.operation).savedIntent.action == Hush.ACTION }.operation)
            Alarm().onReceive(context, pending.savedIntent)
        })
        context.prefs.edit().putBoolean("hush", false).commit()
        assertEquals(loud to loud, after(loud))
    }

    @Test fun typedWeightIsRecordedAndBecomesAStep() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10\nБ\n20х10"))
        Workout.start(context, 0)
        val card = Workout.card(context)!!
        assertEquals(42.5, GymBook.weight("42,5", Load.KG)!!, 0.0)
        assertEquals(listOf(null, null, null), listOf(GymBook.weight("", Load.KG), GymBook.weight("1000", Load.KG), GymBook.weight("0", Load.LAPS)))
        assertFalse("Another exercise", Workout.type(context, 0 to 1, card, 42.5, 9))
        assertTrue(Workout.type(context, 0 to 0, card, 42.5, 9))
        Workout.command(context, "ok")
        val done = Workout.book(context).exercises[0]
        assertEquals(listOf(GymSet(42.5, 9)), done.sessions.last().sets)
        assertEquals(42.5, done.step(40.0, true), 0.0)
        assertFalse("The next set is on already", Workout.type(context, 0 to 0, card, 99.0, 9))
    }

    @Test fun previousResultIsNotFilledFromOlderWorkouts() {
        Workout.save(context, GymBook.read("# День\nА | підходів 3\n40х12 // 45х12 // 50х10 | місце 1 | 2026-01-01\n40х12 // 45х9 | місце 1 | 2026-01-03"))
        Workout.start(context, 0)
        val was = List(3) { Workout.card(context)!!.was.also { Workout.command(context, "ok") } }
        assertEquals(listOf(GymSet(40.0, 12), GymSet(45.0, 9), null), was)
    }

    @Test fun fourSetsFitOneLineOfTheCard() {
        Workout.save(context, GymBook.read("# День\nСтанок із довгою назвою\n21х12 // 23.5х12 // 26х18 // 28.5х15"))
        val activity = org.robolectric.Robolectric.buildActivity(GymActivity::class.java).setup().get()
        val found = arrayListOf<android.view.View>()
        val root = activity.window.decorView
        root.findViewsWithText(found, "Було ", android.view.View.FIND_VIEWS_WITH_TEXT)
        val info = found.filterIsInstance<android.widget.TextView>().single()
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }.let { image ->
            File("build/reports/player/row.png").apply { parentFile!!.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertEquals("${info.text}", 2, info.lineCount)
    }

    @Test fun lightDayDoesNotTouchTheNextPlanOrProgress() {
        val text = "# День\nА\n20х12 // 25х12 // 30х10 // 35х9 | місце 1 | 2026-01-01"
        val before = GymBook.read(text).exercises[0]
        val book = GymBook.read("$text\n20х12 // 25х30 // 30х8 | місце 1 | 2026-01-03 | легкий день")
        val e = book.exercises[0]
        assertEquals(book, GymBook.read(book.write()))
        assertNull(GymBook.doubt(book.write()))
        assertEquals(before.plan("2026-01-05", true, 8), e.plan("2026-01-05", true, 8))
        assertEquals(before.sessions[0], e.basis("2026-01-05", true))
        assertEquals(Outcome.LIGHT, Progress.outcome(e, e.sessions[1]))
        assertEquals(Progress.shown(before), Progress.shown(e))
        val after = e.copy(sessions = e.sessions + GymSession(listOf(GymSet(40.0, 9)), "2026-01-05", 1))
        assertEquals("Better than the normal day", Outcome.BETTER, Progress.outcome(after, after.sessions[2]))
        assertTrue("Two earlier sessions are needed, a light one does not count", Progress.records(GymBook(listOf(GymDay("День", listOf(after))))).isEmpty())
        assertFalse("An old remark is not a light day", GymBook.read("$text | легко").exercises[0].sessions[0].light)
        val only = GymBook.read("# День\nА\n40х12 // 40х12 | 2026-01-03 | легкий день").exercises[0]
        for (light in listOf(true, false)) assertEquals(listOf(40.0, 40.0), weights(only.plan("2026-01-05", true, 8, light)))
        val odd = GymBook.read("# День\nА\n40х12 | 2026-01-01\n42.5х3 | 2026-01-03 | легкий день").exercises[0]
        assertEquals(listOf(45.0), weights(odd.plan("2026-01-05", true, 8)))
        assertEquals("The light day is still a workout", 2, book.visits().size)
    }

    @Test fun lightPlanIsEasier() {
        fun light(line: String) = weights(GymBook.read("# День\n$line").exercises[0].plan("2026-01-05", true, 8, true))
        assertEquals(listOf(20.0, 25.0, 30.0), light("А\n20х12 // 25х12 // 30х10 // 35х9"))
        assertEquals(listOf(35.0, 35.0), light("А\n40х12 // 40х12 // 40х12"))
        assertEquals("Less help is harder", listOf(60.0, 55.0), light("А | противага\n60х10 // 55х10 // 50х10"))
        assertEquals(listOf(55.0), light("А | противага\n50х10 // 50х10"))
        assertEquals(listOf(6.0), light("А | кола\n7х1"))
        assertEquals("There is nothing easier", listOf(2.5), light("А\n2.5х10"))
    }

    @Test fun lightDayCanStartInTheMiddle() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10\nБ\n20х10 // 25х10 // 30х10"))
        Workout.start(context, 0)
        repeat(2) { Workout.command(context, "ok") }
        Workout.setLight(context, true)
        val done = Workout.card(context)!!
        assertFalse("A finished exercise stays normal", done.light)
        assertEquals(listOf(50.0, 55.0), weights(done.next!!))
        Workout.select(context, 1)
        assertEquals(listOf(20.0, 25.0), weights(Workout.card(context)!!.sets))
        repeat(2) { Workout.command(context, "ok") }
        val card = Workout.card(context)!!
        assertTrue(card.light && card.finish)
        assertEquals("As if the light day never was", listOf(25.0, 30.0, 35.0), weights(card.next!!))
        assertEquals(listOf(false, true), Workout.book(context).exercises.map { it.sessions.last().light })
        Workout.finish(context)
        assertFalse(Workout.light(context))
        context.prefs.edit().putString("gymLight", "2026-01-01").commit()
        assertFalse("Forgotten long ago", Workout.light(context))
    }

    @Test fun lightDaySwitchedOnByMistakeIsUndone() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10 // 50х10"))
        Workout.setLight(context, true)
        Workout.start(context, 0)
        Workout.command(context, "ok")
        fun marked() = Workout.book(context).exercises[0].sessions.last().light
        assertTrue(marked())
        Workout.setLight(context, false)
        assertFalse(marked() || Workout.card(context)!!.light)
        assertEquals("The set itself stays", listOf(GymSet(40.0, 10)), Workout.book(context).exercises[0].sessions.last().sets)
        Workout.setLight(context, true)
        repeat(2) { Workout.command(context, "ok") }
        Workout.setLight(context, false)
        assertTrue("A finished light exercise stays light", marked())
    }

    @Test fun pastWorkoutCanBeMarkedLight() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10 | місце 1 | 2026-01-01\n30х5 | місце 1 | 2026-01-03\nБ\n20х10 | місце 2 | 2026-01-03"))
        val before = Workout.book(context)
        Workout.setLight(context, "2026-01-03", true)
        assertEquals(listOf(listOf(false, true), listOf(true)), Workout.book(context).exercises.map { e -> e.sessions.map { it.light } })
        assertEquals("The plan grows from the normal day", listOf(45.0, 50.0), weights(Workout.plan(context, Workout.book(context).exercises[0])))
        Workout.setLight(context, "2026-01-03", false)
        assertEquals(before, Workout.book(context))
    }

    @Test fun correctionIsLeftWithoutSaving() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10"))
        Workout.start(context, 0)
        Workout.command(context, "ok")
        val waiting = Workout.card(context)!!
        for (change in listOf(listOf("edit0"), listOf("edit0", "w+"))) {
            change.forEach { Workout.command(context, it) }
            assertTrue(Workout.card(context)!!.editing)
            Workout.command(context, "back")
            assertEquals("The same rest and the same next set", waiting.copy(rest = null), Workout.card(context)!!.copy(rest = null))
            assertNotNull(Workout.card(context)!!.rest)
        }
    }

    @Test fun deletingASetAsksFirst() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10"))
        Workout.start(context, 0)
        fun send(vararg commands: String) = commands.forEach { Workout.command(context, it) }
        fun count() = Workout.book(context).exercises[0].sessions.last().sets.size
        send("ok", "ok", "edit0", "drop", "w+", "drop")
        assertEquals("Another button takes the question back", 2, count())
        send("back", "edit1", "drop")
        assertEquals(2, count())
        send("drop")
        assertEquals(1, count())
    }

    @Test fun recordsArePutAsideBeforeANewVersionReadsThem() {
        val raw = "# День\nА | щось нове\n40х10 // 45х10"
        java.io.File(context.filesDir, "gym.txt").writeText(raw)
        for (old in 1..3) java.io.File(context.filesDir, "gym-$old.txt").writeText("$old")
        context.prefs.edit().remove("gymVersion").commit()
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        context.shadowVersion(9)
        Workout.forget()
        Workout.save(context, Workout.book(context).copy(min = 10))
        assertEquals(listOf("gym-9.txt", "gym-3.txt", "gym-2.txt"), Workout.kept(context).map { it.name })
        assertEquals("Exactly as it was, unknown words too", raw, Workout.kept(context)[0].readText())
        Workout.forget()
        Workout.book(context)
        assertEquals("Only once for a version", raw, Workout.kept(context)[0].readText())
        context.prefs.edit().remove("gymVersion").commit()
        Workout.forget()
        Workout.book(context)
        assertEquals("A good copy is never replaced", raw, Workout.kept(context)[0].readText())
        context.shadowVersion(version)
    }

    @Test fun expiredWorkoutEndsItsLightDay() {
        Workout.save(context, GymBook.read("# День\nА\n40х10 // 45х10"))
        Workout.setLight(context, true)
        Workout.start(context, 0)
        assertTrue(Workout.light(context))
        context.prefs.edit().putLong("gymAt", System.currentTimeMillis() - 7 * 3600_000L).commit()
        assertFalse(Workout.light(context))
        Workout.start(context, 0)
        assertFalse(Workout.light(context))
    }

    @Test fun finishedWorkoutHasAResult() {
        fun done(e: Exercise, weight: Double, date: String, place: Int) =
            e.copy(sessions = e.sessions + GymSession(listOf(GymSet(weight, 10)), date, place))
        val empty = GymBook.read("# День\nА\n40х10\nБ\n20х10\nВ")
        assertNull(Progress.card(empty, "2026-12-20"))
        val book = empty.change(0, 0) { done(done(it, 40.0, "2026-12-18", 1), 45.0, "2026-12-20", 1) }
            .change(0, 1) { done(it, 20.0, "2026-12-20", 2) }.change(0, 2) { done(it, 5.0, "2026-12-20", 3) }
        val card = Progress.card(book, "2026-12-20")!!
        assertEquals("1 вправа краще, ніж минулого разу", card.value)
        assertEquals(listOf(Triple("А", "рекорд", true), Triple("Б", "так само", false), Triple("В", "вперше", false)), card.result!!.lines)
    }

    @Test fun deletingTheOnlyExerciseKeepsOtherDaysOpen() {
        Workout.save(context, GymBook.read("# А\nПерша\n30х12\n# Б\nДруга\n20х12"))
        Workout.start(context, 0)
        Workout.remove(context, 0, 0)
        assertEquals(22.5, Workout.plan(context, Workout.book(context).exercises[0])[0].weight, 0.0)
    }

    @Test fun progressWaitsForTheEndOfTheWorkout() {
        Workout.save(context, GymBook.read("# А\nПерша\n30х12 | місце 1 | 2026-12-01"))
        Workout.start(context, 0)
        Workout.command(context, "ok")
        assertEquals(1, Workout.finished(context).visits().size)
        assertEquals(2, Workout.book(context).visits().size)
        Workout.finish(context)
        assertEquals(2, Workout.finished(context).visits().size)
    }

    @Test fun copyFollowsTheRecords() {
        val file = File(context.cacheDir, "copy.txt").apply { writeText("x".repeat(5000)) }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun settle(what: String, ready: () -> Boolean) {
            repeat(200) { main.idle(); if (ready()) return; Thread.sleep(10) }
            fail(what)
        }
        Workout.save(context, GymBook.read(notes))
        val older = File(context.cacheDir, "older.txt").apply { writeText("# Д\nСтара\n10х12\n15х12") }
        var refused = false
        Backup.choose(context, android.net.Uri.fromFile(older)) { refused = true }
        settle("older copy refused") { refused }
        assertEquals("# Д\nСтара\n10х12\n15х12", older.readText())
        assertNull(Backup.chosen(context))
        Backup.choose(context, android.net.Uri.fromFile(file)) { fail() }
        settle("first copy") { file.readText() == Workout.book(context).write() && context.prefs.getLong("copyAt", 0) > 0 }
        Workout.start(context, 0)
        Workout.command(context, "ok")
        assertNotEquals(Workout.book(context).write(), file.readText())
        // Nobody finished the workout by hand.
        main.idleFor(6, java.util.concurrent.TimeUnit.MINUTES)
        settle("quiet copy") { file.readText() == Workout.book(context).write() }
        val good = file.readText()
        Workout.save(context, GymBook())
        Backup.now(context)
        Thread.sleep(100)
        assertEquals(good, file.readText())
        Workout.save(context, GymBook.read(good))
        Backup.choose(context, android.net.Uri.fromFile(File(context.cacheDir, "missing/copy.txt"))) { fail() }
        settle("failure is visible") { Backup.failed(context) }
    }

    @Test fun workoutFromTheCapsule() {
        Workout.save(context, GymBook.read(notes))
        assertNull(Workout.item(context))
        Workout.start(context, 0)
        fun card() = Workout.card(context)!!
        fun send(vararg commands: String) = commands.forEach { Workout.command(context, it) }
        assertEquals(45.0, card().current.weight, 0.0)
        send("r-", "ok")
        assertEquals(1, card().done)
        assertNotNull(card().rest)
        shot("rest")
        send("edit0", "w+", "ok", "skip")
        shot("set")
        // A new process must continue from the file.
        Workout.forget()
        assertEquals(GymSet(50.0, 11), card().sets[0])
        send("ok", "ok", "ok")
        assertEquals(true, card().harder)
        shot("over")
        send("same")
        assertEquals(listOf(50.0, 50.0, 55.0, 60.0), weights(card().next!!))
        assertEquals(1, Workout.book(context).exercises[0].sessions.last().place)
        send("following")
        assertEquals("Станок Б", card().name)
        Workout.finish(context)
        assertNull(Workout.item(context))
    }

    private fun shot(name: String) {
        val panel = ActivityPanel(context, {}, {}, {})
        val density = context.resources.displayMetrics.density
        val width = (396 * density).toInt()
        val height = (370 * density).toInt()
        panel.topBar = (48 * density).toInt()
        panel.bind(Workout.item(context)!!, 1)
        panel.layout(0, 0, width, height)
        panel.performClick()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(2, java.util.concurrent.TimeUnit.SECONDS)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bitmap))
        File("build/reports/gym").apply { mkdirs() }.resolve("$name.png").outputStream()
            .use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        panel.clear()
    }
}

private fun android.content.Context.shadowVersion(version: Long) =
    org.robolectric.Shadows.shadowOf(packageManager).getInternalMutablePackageInfo(packageName).setLongVersionCode(version)
