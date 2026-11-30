package club.laindon.mesh.hub

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.crypto.Identity
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The hub's web page, for everyone the app cannot reach: iPhones, old handsets, and people
 * without a smartphone being helped by someone at the club.
 *
 * It serves three things over the hub's own Wi-Fi, with no internet anywhere:
 *
 *  - the noticeboard, which is every `notice` record the hub currently holds;
 *  - a form to add to the board, signed by the hub itself since a browser has no keys;
 *  - a mailbox lookup, which answers only "how many messages are waiting", because the hub
 *    genuinely cannot read them. Collecting them needs the app and the private key.
 *
 * Deliberately plain HTML with no scripts: it has to work on a 2014 browser.
 */
class HubWebServer(
    private val mailbox: Mailbox,
    port: Int = PORT,
) : NanoHTTPD(port) {

    private val stamp = SimpleDateFormat("d MMM, HH:mm", Locale.UK)

    override fun serve(session: IHTTPSession): Response = try {
        when {
            session.method == Method.POST && session.uri == "/post" -> handlePost(session)
            session.uri == "/" || session.uri.isEmpty() -> board(null)
            session.uri == "/m" -> lookup(session.parameters["code"]?.firstOrNull().orEmpty())
            else -> newFixedLengthResponse(
                Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found",
            )
        }
    } catch (e: Exception) {
        newFixedLengthResponse(
            Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Error: " + e.message,
        )
    }

    private fun handlePost(session: IHTTPSession): Response {
        val body = HashMap<String, String>()
        session.parseBody(body)
        val name = session.parameters["name"]?.firstOrNull()?.trim().orEmpty()
        val text = session.parameters["text"]?.firstOrNull()?.trim().orEmpty()

        if (text.isBlank()) return board("Write something first.")
        if (text.length > MAX_NOTICE_CHARS) return board("Too long - keep it under $MAX_NOTICE_CHARS characters.")

        val who = if (name.isBlank()) "Anonymous" else name.take(40)
        runBlocking { mailbox.postNotice(who + ": " + text) }
        return board("Posted to the board.")
    }

    private fun board(message: String?): Response {
        val notices = runBlocking { mailbox.noticesNow() }
        val rows = if (notices.isEmpty()) {
            "<p class=empty>Nothing on the board yet.</p>"
        } else {
            notices.joinToString("") { r ->
                val text = r.text ?: String(r.body, Charsets.UTF_8)
                "<li><span class=when>" + esc(stamp.format(Date(r.created))) + "</span>" +
                    "<span class=body>" + esc(text) + "</span></li>"
            }.let { "<ul class=board>" + it + "</ul>" }
        }

        val banner = message?.let { "<p class=flash>" + esc(it) + "</p>" } ?: ""

        return html(
            """
            <h1>Laindon Club noticeboard</h1>
            <p class=sub>This hub is <strong>${esc(mailbox.me.shortCode)}</strong>. No internet is
            involved: this page comes from a phone in the building.</p>
            $banner
            $rows

            <h2>Add to the board</h2>
            <form method=post action=/post>
              <label>Your name<input name=name maxlength=40 autocomplete=name></label>
              <label>Message<textarea name=text rows=4 maxlength=$MAX_NOTICE_CHARS required></textarea></label>
              <button type=submit>Post</button>
            </form>
            <p class=note>Anything posted here is public and signed by the hub, not by you.
            For private messages you need the app.</p>

            <h2>Is there post waiting for me?</h2>
            <form method=get action=/m>
              <label>Mailbox code<input name=code placeholder="LDN-7K3F" maxlength=12></label>
              <button type=submit>Check</button>
            </form>
            """.trimIndent()
        )
    }

    private fun lookup(rawCode: String): Response {
        val code = rawCode.trim().uppercase(Locale.UK)
        if (code.isBlank()) return board("Enter a mailbox code.")

        val contact = runBlocking { mailbox.findByShortCode(code) }
        val body = when {
            contact == null ->
                "<p>This hub does not know the code <strong>" + esc(code) + "</strong>. " +
                    "Either nothing has arrived for it yet, or the code is wrong.</p>"

            else -> {
                val waiting = runBlocking { mailbox.waitingFor(contact.mailboxId) }
                "<p><strong>" + esc(contact.name) + "</strong> (" +
                    esc(Identity.shortCodeFor(contact.mailboxId)) + ")</p>" +
                    "<p class=count>" + waiting + " message" + (if (waiting == 1) "" else "s") +
                    " waiting</p>" +
                    "<p>The hub cannot read them: they are encrypted to your key. Open the app " +
                    "near this hub to collect them, or ask at the desk for an assisted mailbox.</p>"
            }
        }
        return html("<h1>Mailbox " + esc(code) + "</h1>" + body + "<p><a href=/>Back to the board</a></p>")
    }

    private fun html(inner: String): Response = newFixedLengthResponse(
        Response.Status.OK, "text/html; charset=utf-8",
        """
        <!doctype html>
        <html lang=en-GB>
        <head>
          <meta charset=utf-8>
          <meta name=viewport content="width=device-width, initial-scale=1">
          <title>Laindon Club mesh</title>
          <style>
            body { font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
                   margin: 0 auto; padding: 20px 16px 48px; max-width: 34rem;
                   background: #10171c; color: #e8f1ec; line-height: 1.5; }
            h1 { font-size: 1.4rem; margin: 0 0 .25rem; }
            h2 { font-size: 1.05rem; margin: 2rem 0 .5rem; color: #7fe0b0; }
            .sub, .note { color: #9fb3aa; font-size: .9rem; }
            .flash { background: #17412f; border: 1px solid #2f7d58; padding: .5rem .75rem;
                     border-radius: 6px; }
            .empty { color: #9fb3aa; }
            ul.board { list-style: none; padding: 0; margin: 1rem 0; }
            ul.board li { border-top: 1px solid #22313a; padding: .6rem 0; }
            .when { display: block; color: #7f9a90; font-size: .78rem; }
            .body { white-space: pre-wrap; }
            .count { font-size: 1.6rem; color: #7fe0b0; margin: .25rem 0; }
            label { display: block; margin: .6rem 0; font-size: .9rem; }
            input, textarea { width: 100%; box-sizing: border-box; margin-top: .25rem;
                              padding: .5rem; border-radius: 6px; border: 1px solid #2c3d46;
                              background: #0b1115; color: #e8f1ec; font: inherit; }
            button { margin-top: .5rem; padding: .55rem 1.1rem; border-radius: 6px; border: 0;
                     background: #2f7d58; color: #fff; font: inherit; }
            a { color: #7fe0b0; }
          </style>
        </head>
        <body>
        $inner
        </body>
        </html>
        """.trimIndent(),
    )

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        const val PORT = 8080
        const val MAX_NOTICE_CHARS = 280
    }
}
