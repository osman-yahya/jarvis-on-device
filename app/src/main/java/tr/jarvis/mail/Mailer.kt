package tr.jarvis.mail

import java.util.Properties
import javax.mail.Authenticator
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.FlagTerm

/** Gmail over SMTP (send) and IMAP (read) with an app password. The password never leaves this class. */
class Mailer(private val user: String, private val appPassword: String) {

    data class Item(val uid: Long, val from: String, val subject: String, val date: Long, val snippet: String, val unread: Boolean)

    val configured get() = user.isNotBlank() && appPassword.length >= 16

    private val auth = object : Authenticator() {
        override fun getPasswordAuthentication() = PasswordAuthentication(user, appPassword)
    }

    fun send(to: String, subject: String, body: String) {
        val props = Properties().apply {
            put("mail.smtp.host", "smtp.gmail.com"); put("mail.smtp.port", "465")
            put("mail.smtp.ssl.enable", "true"); put("mail.smtp.auth", "true")
            put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "20000"); put("mail.smtp.writetimeout", "20000")
        }
        val msg = MimeMessage(Session.getInstance(props, auth)).apply {
            setFrom(InternetAddress(user, "Jarvis", "UTF-8"))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, true))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
        }
        Transport.send(msg)
    }

    private fun <T> inbox(block: (Folder) -> T): T {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.connectiontimeout", "15000"); put("mail.imaps.timeout", "20000")
        }
        val store = Session.getInstance(props).getStore("imaps")
        store.connect("imap.gmail.com", 993, user, appPassword)
        try {
            val f = store.getFolder("INBOX")
            f.open(Folder.READ_ONLY)
            try { return block(f) } finally { f.close(false) }
        } finally { store.close() }
    }

    /** Newest first. Reading is read-only: nothing is marked as seen. */
    fun recent(count: Int, unreadOnly: Boolean): List<Item> = inbox { f ->
        val msgs = if (unreadOnly) f.search(FlagTerm(Flags(Flags.Flag.SEEN), false)) else {
            val n = f.messageCount
            if (n == 0) emptyArray() else f.getMessages(maxOf(1, n - count + 1), n)
        }
        val last = msgs.takeLast(count).toTypedArray()
        f.fetch(last, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
        val uids = f as UIDFolder
        last.reversed().map { m ->
            Item(uids.getUID(m), fromOf(m), m.subject.orEmpty(), m.sentDate?.time ?: 0L,
                text(m).replace(Regex("\\s+"), " ").take(300), !m.isSet(Flags.Flag.SEEN))
        }
    }

    fun read(uid: Long): Item? = inbox { f ->
        val m = (f as UIDFolder).getMessageByUID(uid) ?: return@inbox null
        Item(uid, fromOf(m), m.subject.orEmpty(), m.sentDate?.time ?: 0L, text(m).take(4000), !m.isSet(Flags.Flag.SEEN))
    }

    private fun fromOf(m: Message): String = (m.from?.firstOrNull() as? InternetAddress)?.let { a ->
        if (a.personal.isNullOrBlank()) a.address else "${a.personal} <${a.address}>"
    } ?: "?"

    /** Plain text of a message: text/plain preferred, HTML stripped as a fallback. */
    private fun text(p: Part): String = when {
        p.isMimeType("text/plain") -> p.content as? String ?: ""
        p.isMimeType("text/html") -> (p.content as? String ?: "").replace(Regex("(?is)<(script|style).*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace("&amp;", "&")
        p.isMimeType("multipart/alternative") -> {
            val mp = p.content as Multipart
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            (parts.firstOrNull { it.isMimeType("text/plain") } ?: parts.firstOrNull())?.let { text(it) } ?: ""
        }
        p.isMimeType("multipart/*") -> {
            val mp = p.content as Multipart
            (0 until mp.count).map { mp.getBodyPart(it) }.filter { Part.ATTACHMENT != it.disposition }.joinToString("\n") { text(it) }
        }
        else -> ""
    }
}
