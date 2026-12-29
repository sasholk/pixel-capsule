package dev.pixel.capsule

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
