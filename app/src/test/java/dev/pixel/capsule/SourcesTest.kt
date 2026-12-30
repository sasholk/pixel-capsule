package dev.pixel.capsule

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SourcesTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun plugAddressesStayLocal() {
        check(Shelly.parse("Лампа = 192.168.0.10") == Plug("Лампа", "http://192.168.0.10"))
        check(Shelly.parse("Лампа = 172.31.0.1") != null)
        for (bad in listOf("192.168.0.10", "A = 8.8.8.8", "A = 172.32.0.1", "A = 192.168.0.10/x",
            "A = 192.168.0.10@example.com", "A = 192.168.0.256", "A = 010.0.0.1", "A = example.com")) {
            check(Shelly.parse(bad) == null) { bad }
        }
    }

    private fun device(gen: Int, obeys: Boolean, block: (Plug) -> Unit) {
        var on = false
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        fun answer(uri: String): ByteArray {
            val command = "Switch.Set" in uri || "turn=" in uri
            if (command && obeys) on = uri.endsWith("true") || uri.endsWith("turn=on")
            return when {
                uri == "/shelly" -> if (gen == 1) """{"type":"SHPLG-S"}""" else """{"gen":$gen}"""
                gen == 1 -> """{"ison":$on}"""
                command -> """{"was_on":false}"""
                else -> """{"output":$on,"apower":12.4}"""
            }.toByteArray()
        }
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                socket.use {
                    val reader = it.getInputStream().bufferedReader()
                    val body = answer(reader.readLine().split(' ')[1])
                    while (reader.readLine().isNotEmpty()) { }
                    it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray() + body)
                }
            }
        }
        try { block(Plug("Тест", "http://127.0.0.1:${server.localPort}")) } finally { server.close() }
    }

    @Test fun plugStateIsReadBack() {
        device(3, true) {
            check(Shelly.status(it) == PlugState(false, 12.4))
            check(Shelly.set(it, true) == PlugState(true, 12.4))
        }
        device(1, true) {
            check(Shelly.set(it, true) == PlugState(true, null))
            check(Shelly.set(it, false) == PlugState(false, null))
        }
        for (gen in listOf(1, 3)) device(gen, false) { check(runCatching { Shelly.set(it, true) }.isFailure) }
    }

    @Test fun unknownPlugIsReadBeforeItIsSwitched() = device(3, true) { plug ->
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val switch = PlugSwitch(plug) {}
        fun settle() {
            val end = System.nanoTime() + 5_000_000_000L
            while (switch.busy && System.nanoTime() < end) { Thread.sleep(5); main.idle() }
            check(!switch.busy)
        }
        switch.press()
        switch.press() // Still waiting for the answer.
        settle()
        check(switch.state?.on == false)
        switch.press()
        settle()
        check(switch.state?.on == true)
    }

    @Test fun quietSignalOnlyVibrates() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun signal(quiet: Boolean): android.app.NotificationChannel {
            context.prefs.edit().putBoolean("signal", true).putBoolean("signalQuiet", quiet).commit()
            Clocks.startTimer(context, 1)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
            Alarm().onReceive(context, android.content.Intent())
            return manager.getNotificationChannel(manager.activeNotifications.single().notification.channelId)
        }
        signal(false).let { check(it.sound != null && it.shouldVibrate()) }
        signal(true).let { check(it.sound == null && it.shouldVibrate()) }
    }

    private val day = """[{"id":1,"from":"2026-12-28T22:00:00.000000Z","to":"2026-12-29T21:59:00.000000Z","series":[
        {"time_series_id":34,"outage_queue_id":7,"type":"OFF"},
        {"time_series_id":33,"outage_queue_id":7,"type":"OFF"},
        {"time_series_id":35,"outage_queue_id":7,"type":"PROBABLY_OFF"},
        {"time_series_id":40,"outage_queue_id":7,"type":"POSSIBLE_OUTAGE"},
        {"time_series_id":10,"outage_queue_id":8,"type":"OFF"}]}]"""

    private fun at(time: String) = Instant.parse("2026-12-29T${time}:00Z").toEpochMilli()

    @Test fun outageWindows() {
        val all = Grid.parse(day, 7)
        // Slot 33 is 16:00 in Kyiv, 14:00 UTC in winter.
        check(all == listOf(Outage(at("14:00"), at("15:00"), true), Outage(at("15:00"), at("15:30"), false)))
        check(Grid.relevant(all, at("13:29")) == null)
        val soon = Grid.item(checkNotNull(Grid.relevant(all, at("13:32"))), at("13:32"))
        check(soon.title == "Відключення о 16:00" && soon.value == "28 хв")
        val during = Grid.item(checkNotNull(Grid.relevant(all, at("14:00"))), at("14:00"))
        check(during.title == "Світло за графіком о 17:00" && during.value == "1:00")
        check(Grid.relevant(all, at("15:30")) == null)
    }

    @Test fun staleOrForeignScheduleIsNotShown() {
        val now = at("13:40")
        fun cache(at: Long, source: String) = context.prefs.edit()
            .putString("gridSource", "https://example.invalid/page").putString("gridQueue", "4.2")
            .putString("gridCache", org.json.JSONObject().put("for", source).put("at", at)
                .put("queue", 7).put("days", day).toString()).commit()
        cache(now - 3600_000L, "https://example.invalid 4.2")
        check(Grid.outages(context, now)?.size == 2)
        cache(now - 13 * 3600_000L, "https://example.invalid 4.2")
        check(Grid.outages(context, now) == null)
        cache(now, "https://example.invalid 1.1")
        check(Grid.outages(context, now) == null)
        check(Grid.origin("http://example.invalid") == null && Grid.origin("https://a@example.invalid") == null)
        check(Grid.queueId("""[{"id":7,"name":"4.2"}]""", "4.2") == 7)
    }

    @Test fun forcedRefreshAnswersDuringAnotherRequest() {
        context.prefs.edit().putString("gridSource", "https://127.0.0.1:1").putString("gridQueue", "1.1").commit()
        val answers = mutableListOf<Boolean>()
        Grid.refresh(context, force = true)
        Grid.refresh(context, force = true) { answers.add(it) }
        val deadline = System.nanoTime() + 8_000_000_000L
        while (answers.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        check(answers == listOf(false))
    }

    private fun post(pkg: String, summary: Boolean = false, own: Boolean = false): StatusBarNotification {
        val friend = Person.Builder().setName("Друг").build()
        val me = Person.Builder().setName("Я").build()
        val target = PendingIntent.getBroadcast(context, 0, Intent("reply.test"), PendingIntent.FLAG_MUTABLE)
        val note = Notification.Builder(context, "x").setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(Notification.MessagingStyle(me).addMessage("Кава?", 1L, if (own) null else friend))
            .addAction(Notification.Action.Builder(null, "Reply", target)
                .addRemoteInput(RemoteInput.Builder("answer").build()).build())
        note.setContentIntent(PendingIntent.getActivity(context, 0, Intent("chat.test"), PendingIntent.FLAG_IMMUTABLE))
        if (summary) note.setGroup("g").setGroupSummary(true)
        return StatusBarNotification(pkg, pkg, 1, null, 10001, 1, 0, note.build(), Process.myUserHandle(), 0L)
    }

    @Test fun onlyIncomingTelegramMessages() {
        val message = checkNotNull(Messages.read(post("org.telegram.messenger")))
        check(message.item.title == "Друг" && message.item.value == "Кава?" && message.item.short == "Telegram")
        check(Messages.open(context, message))
        check(org.robolectric.Shadows.shadowOf(context).nextStartedActivity.action == "chat.test")
        check(message.time == 1L)
        check(!Messages.fresh(message, 300_002L))
        check(Messages.fresh(message, 2L))
        check(!Messages.fresh(message, 3L))
        check(Messages.fresh(Message(message.key, 1L, message.item.copy(value = "І ще"), null), 3L))
        check(Messages.read(post("com.other.chat")) == null)
        check(Messages.read(post("org.telegram.messenger", summary = true)) == null)
        check(Messages.read(post("org.telegram.messenger", own = true)) == null)

        check(Messages.send(context, checkNotNull(message.reply), "Так"))
        val sent = shadowOf(context).broadcastIntents.last { it.action == "reply.test" }
        check(RemoteInput.getResultsFromIntent(sent).getCharSequence("answer") == "Так")
    }

    @Test fun carOnlyReactsToTransitions() {
        val seen = mutableListOf<String?>()
        val source = Connections(context) { kind, item -> if (kind == "car") seen.add(item?.short) }
        source.carState(true)
        source.start()
        source.carState(true)
        check(seen.isEmpty())
        source.carState(false)
        source.carState(true)
        check(seen == listOf(null, "Авто"))
        source.stop()
    }
}
