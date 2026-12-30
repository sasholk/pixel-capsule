package dev.pixel.capsule

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast

/** Kept in memory only while its card is visible. Never stored or logged. */
class Message(val key: String, val time: Long, val item: LiveItem, val reply: Notification.Action?,
              val chat: PendingIntent? = null)

object Messages {
    private val packages = setOf("org.telegram.messenger", "org.telegram.messenger.web")

    private val seen = mutableMapOf<String, Pair<Long, Int>>()

    // Pushes can arrive minutes late. Telegram may also repost other chats together with a new message. Show each message once, while it is new.
    fun fresh(message: Message, now: Long = System.currentTimeMillis()): Boolean {
        val stamp = message.time to message.item.value.hashCode()
        val last = seen[message.key]
        // Telegram times have one-second precision, so equal times still need the text compared.
        if (now - message.time > 300_000L || last == stamp || (last != null && message.time < last.first)) return false
        seen[message.key] = stamp
        return true
    }

    fun read(sbn: StatusBarNotification): Message? {
        val note = sbn.notification
        if (sbn.packageName !in packages || sbn.isOngoing ||
            note.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val title = note.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        // Without a chat name (also a copy redacted by Android) there is nobody to show or answer.
        if (title.isBlank() || title == "Telegram") return null
        val chat = Notification.MessagingStyle.Message.getMessagesFromBundleArray(
            note.extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Parcelable::class.java))
        // Replying updates the notification with the owner's own message, which has no sender.
        if (chat.isNotEmpty() && chat.last().senderPerson == null) return null
        val text = (chat.lastOrNull()?.text ?: note.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val reply = note.actions?.firstOrNull { action ->
            action.actionIntent != null && action.remoteInputs?.any { it.allowFreeFormInput } == true
        }
        return Message(sbn.key, chat.lastOrNull()?.timestamp ?: note.`when`, LiveItem("message", title, text, short = "Telegram",
            action = if (reply == null) null else "Відповісти"), reply, note.contentIntent)
    }

    /** Opens the same chat as a tap on the notification. */
    fun open(context: Context, message: Message): Boolean = try {
        message.chat?.send(context, 0, null, null, null, null, ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle())
        message.chat != null
    } catch (_: PendingIntent.CanceledException) { false }

    fun send(context: Context, action: Notification.Action, text: String): Boolean {
        val inputs = action.remoteInputs ?: return false
        val values = Bundle()
        inputs.filter { it.allowFreeFormInput }.forEach { values.putCharSequence(it.resultKey, text) }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, values)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return try {
            action.actionIntent.send(context, 0, intent)
            true
        } catch (_: PendingIntent.CanceledException) { false }
    }
}

class ReplyActivity : OliveActivity() {
    companion object {
        var pending: Message? = null
        var active = false
            private set
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val message = pending
        pending = null
        val action = message?.reply ?: return finish()
        active = true
        // A tap beside the window must not lose the typed text.
        setFinishOnTouchOutside(false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        show {
            line(message.item.title, 20f, mainText)
            line(message.item.value).maxLines = 4
            val input = field("Відповідь", InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            row().apply {
                button("Надіслати", true) { submit(input, action) }
                button("Скасувати") { finish() }
            }
            input.requestFocus()
        }
    }

    private fun submit(input: EditText, action: Notification.Action) {
        val text = input.text.toString().trim()
        if (text.isEmpty()) { input.error = "Введи відповідь"; return }
        if (Messages.send(this, action, text)) finish()
        else Toast.makeText(this, "Не надіслано. Відкрий Telegram.", Toast.LENGTH_LONG).show()
    }

    override fun onStop() {
        super.onStop()
        active = false
        finish()
    }
}
