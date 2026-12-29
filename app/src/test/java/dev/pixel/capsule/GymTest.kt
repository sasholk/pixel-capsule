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
