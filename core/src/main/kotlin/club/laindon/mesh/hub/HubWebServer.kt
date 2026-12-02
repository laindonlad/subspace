package club.laindon.mesh.hub

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.update.Updates
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The hub's web page, for everyone the app cannot reach: iPhones, old handsets, and people
 * without a smartphone being helped by someone at the hub.
 *
 * It serves four things over the hub's own Wi-Fi, with no internet anywhere:
 *
 *  - the noticeboard, which is every `notice` record the hub currently holds, a room at a time;
 *  - a form to add to a room, signed by the hub itself since a browser has no keys;
 *  - a mailbox lookup, which answers only "how many messages are waiting", because the hub
 *    genuinely cannot read them. Collecting them needs the app and the private key;
 *  - the Android app itself, when this hub was given a copy to hand out ([app]). An Android phone
 *    that arrives with nothing installed can leave with the app, which is the whole point of a
 *    hub in a grid-down week: GitHub is not reachable and there is no app store either.
 *
 * Deliberately plain HTML with no scripts: it has to work on a 2014 browser.
 */
class HubWebServer(
    private val mailbox: Mailbox,
    port: Int = PORT,
    private val app: AppDownload? = null,
) : NanoHTTPD(port) {

    private val stamp = SimpleDateFormat("d MMM, HH:mm", Locale.UK)

    /** Every request has a thread of its own, and a SimpleDateFormat is for one at a time. */
    private fun stampOf(date: Date): String = synchronized(stamp) { stamp.format(date) }

    private val posts = Limit(POSTS_EACH, POSTS_ALL)
    private val lookups = Limit(LOOKUPS_EACH, LOOKUPS_ALL)

    /** So many in [WINDOW_MS] from one address, and so many from everyone, who are kept under "". */
    private class Limit(private val each: Int, private val all: Int) {
        private val lately = HashMap<String, ArrayDeque<Long>>()

        @Synchronized
        fun allows(address: String): Boolean {
            val now = System.currentTimeMillis()
            lately.values.forEach { while (it.isNotEmpty() && it.first() <= now - WINDOW_MS) it.removeFirst() }
            lately.values.removeAll { it.isEmpty() }
            if ((lately[address]?.size ?: 0) >= each || (lately[""]?.size ?: 0) >= all) return false
            listOf(address, "").forEach { lately.getOrPut(it) { ArrayDeque() }.addLast(now) }
            return true
        }
    }

    init {
        // NanoHTTPD gives every connection a thread for as long as it likes to stay.
        setAsyncRunner(object : DefaultAsyncRunner() {
            override fun exec(clientHandler: ClientHandler) {
                if (running.size >= MAX_CONNECTIONS) clientHandler.close() else super.exec(clientHandler)
            }
        })
    }

    override fun serve(session: IHTTPSession): Response = try {
        when {
            // The page is for the hub's own Wi-Fi. A phone also has an address on its mobile network.
            !isLocal(session.remoteIpAddress) -> refuse(Response.Status.FORBIDDEN, "Local network only.")
            session.method == Method.POST && session.uri == "/post" -> handlePost(session)
            session.uri == "/" || session.uri.isEmpty() -> board()
            session.uri == "/room" -> room(
                session.parameters["room"]?.firstOrNull().orEmpty(),
                session.parameters["q"]?.firstOrNull().orEmpty().trim().take(100),
                re = session.parameters["re"]?.firstOrNull(),
            )
            session.uri == "/m" -> lookup(
                session.parameters["code"]?.firstOrNull().orEmpty(), session.remoteIpAddress.orEmpty(),
            )
            session.uri == "/app" -> appPage()
            session.uri == "/" + AppDownload.FILE -> appFile()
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
        // Looked at before any of it is read: it is spooled to disk and then read back whole.
        val length = session.headers["content-length"]?.toLongOrNull()
        val form = session.headers["content-type"]?.substringBefore(';')?.trim().equals(FORM, ignoreCase = true)
        if (length == null || length !in 0..MAX_POST_BYTES || !form) {
            return refuse(Response.Status.BAD_REQUEST, "That is not something this page can post.")
        }
        val body = HashMap<String, String>()
        session.parseBody(body)
        val name = session.parameters["name"]?.firstOrNull()?.trim().orEmpty()
        val room = session.parameters["room"]?.firstOrNull().orEmpty()
        val text = session.parameters["text"]?.firstOrNull()?.trim().orEmpty()
        val re = session.parameters["re"]?.firstOrNull()?.takeIf { Wire.isMailboxId(it) }

        if (text.isBlank()) return room(room, message = "Write something first.", re = re)
        if (text.length > MAX_NOTICE_CHARS) return room(
            room, message = "Too long - keep it under $MAX_NOTICE_CHARS characters.", re = re,
        )

        // Each post is signed by the hub and goes to every phone, and nobody has to say who they are.
        if (!posts.allows(session.remoteIpAddress.orEmpty())) return room(
            room, message = "Too many posts just now. Wait a few minutes and try again.", re = re,
        )

        val who = if (name.isBlank()) "Anonymous" else name.take(40)
        // The room's owner may have closed it, or stopped this hub posting in it.
        val posted = runCatching { runBlocking { mailbox.postNotice(who + ": " + text, room, own = false, re = re) } }
        return room(room, message = posted.exceptionOrNull()?.message?.let { "Not posted. $it" } ?: "Posted.")
    }

    /** Hangs up as well, so that a body nobody is going to read is not taken for the next request. */
    private fun refuse(status: Response.Status, why: String): Response =
        newFixedLengthResponse(status, MIME_PLAINTEXT, why).apply { closeConnection(true) }

    /** The rooms, to choose one. */
    private fun board(message: String? = null): Response {
        val rooms = Rooms.list(runBlocking { mailbox.noticesNow() }, mailbox.addedRooms)
        val rows = rooms.joinToString("") {
            val latest = it.latest?.let { at -> ", latest " + stampOf(Date(at)) } ?: ""
            "<li><a href=\"/room?room=" + URLEncoder.encode(it.name, "UTF-8") + "\">" + esc(it.label) + "</a>" +
                "<span class=when>" + esc(noticeCount(it.count) + latest) + "</span></li>"
        }.let { "<ul class=board>" + it + "</ul>" }

        return html(
            """
            <h1>Subspace noticeboard</h1>
            <!-- "hub/PC", not "a phone": the same page is served by a phone hub and a PC node,
                 and :core cannot tell which it is running on. -->
            <p class=sub>This hub is <strong>${esc(mailbox.me.shortCode)}</strong>. No internet is
            involved: this page comes from a hub/PC in the building.</p>
            ${banner(message)}
            ${getTheApp()}
            <h2>Rooms</h2>
            $rows

            <h2>Add a room</h2>
            <form method=get action=/room>
              <label>Room name<input name=room maxlength=${Rooms.MAX_NAME} required></label>
              <button type=submit>Open</button>
            </form>
            <p class=note>Other people see a new room once something is posted in it.</p>

            <h2>Is there post waiting for me?</h2>
            <form method=get action=/m>
              <label>Mailbox code<input name=code placeholder="LDN-7K3F" maxlength=12></label>
              <button type=submit>Check</button>
            </form>
            """.trimIndent()
        )
    }

    /** On the front page, because somebody standing in the room with no app wants it first. */
    private fun getTheApp(): String = app?.let {
        "<h2>Haven't got the app?</h2>" +
            "<p><a href=/app>Get it from this hub</a>" +
            "<span class=when>Android only, " + megabytes(it.size) + ", no internet needed</span></p>"
    } ?: ""

    /**
     * The app, and how to let Android install it. The instructions matter: a sideloaded APK is
     * refused the first time by design, and the message Android shows does not say that trying
     * again is what comes next.
     */
    private fun appPage(): Response {
        val app = this.app ?: return html(
            "<h1>Get the app</h1>" +
                "<p>This hub has no copy of the app to hand out. Somebody who already has it can " +
                "send it to you over Bluetooth instead - it is in the app's About screen, under " +
                "\"Pass the app on\".</p>" +
                "<p><a href=/>Back to the board</a></p>"
        )
        return html(
            """
            <p><a href=/>Back to the board</a></p>
            <h1>Get the app</h1>
            <p class=sub>Version ${esc(app.version)}, ${megabytes(app.size)}, straight from this
            hub. Nothing here touches the internet.</p>
            <p><a class=get href="/${AppDownload.FILE}">Download for Android</a></p>
            <h2>Installing it</h2>
            <ol>
              <li>Open the download. Android will refuse it and say this source is not allowed.</li>
              <li>Take the <strong>Settings</strong> option on that message, allow it, then open the
                  download again.</li>
              <li>Start Subspace and type a name. There is nothing to sign up for and no account.</li>
            </ol>
            <p class=note>An iPhone cannot run it. iPhones use this page instead, whenever they are
            in range of a hub.</p>
            """.trimIndent()
        )
    }

    /** The bytes. Streamed, so a 16 MB app does not have to be held in memory to be handed over. */
    private fun appFile(): Response {
        val app = this.app ?: return newFixedLengthResponse(
            Response.Status.NOT_FOUND, MIME_PLAINTEXT, "This hub has no copy of the app.",
        )
        return newFixedLengthResponse(
            Response.Status.OK, Updates.APK_MIME, app.open(), app.size,
        ).apply {
            addHeader("Content-Disposition", "attachment; filename=\"" + AppDownload.FILE + "\"")
        }
    }

    /** Rounded, and never to zero: it is there to set an expectation, not to be exact. */
    private fun megabytes(bytes: Long): String =
        ((bytes + 524_288) / 1_048_576).coerceAtLeast(1).toString() + " MB"

    private fun noticeCount(n: Int) = if (n == 1) "1 notice" else "$n notices"

    private fun banner(message: String?) = message?.let { "<p class=flash>" + esc(it) + "</p>" } ?: ""

    /** One room, whether or not there is anything in it yet. */
    private fun room(
        asked: String, search: String = "", message: String? = null, re: String? = null,
    ): Response {
        val notices = runBlocking { mailbox.noticesNow() }
        val wanted = Rooms.clean(asked).ifEmpty { Rooms.GENERAL }
        val name = Rooms.list(notices, mailbox.addedRooms).firstOrNull { Rooms.same(it.name, wanted) }?.name ?: wanted
        val threads = Rooms.threads(notices, name)
        val found = if (search.isEmpty()) threads else Rooms.threads(notices, name, search)
        val here = "/room?room=" + URLEncoder.encode(name, "UTF-8")
        val answering = threads.firstOrNull { it.record.id == re && it.canReply }
        val rows = if (found.isEmpty()) {
            "<p class=empty>" + (if (search.isEmpty()) "Nothing in this room yet." else "Nothing found.") + "</p>"
        } else {
            found.take(MAX_SHOWN).joinToString("") { item ->
                val about = (if (item.record.verified) "" else "  -  " + Rooms.NOT_VERIFIED) +
                    (item.answers(search.isNotEmpty())?.let { "  -  $it" } ?: "")
                val level = if (search.isEmpty()) item.level else 0
                "<li class=l" + level + "><span class=when>" +
                    esc(stampOf(Date(item.record.created)) + about) + "</span>" +
                    "<span class=body>" + esc(item.post.text) + "</span>" +
                    (if (item.canReply) "<a class=reply href=\"" + here + "&amp;re=" + item.record.id + "#post\">Reply</a>" else "") +
                    "</li>"
            }.let { "<ul class=board>" + it + "</ul>" }
        }
        val older = found.size - MAX_SHOWN
        val more = if (older > 0) "<p class=note>and $older more. Search to find them.</p>" else ""
        val hidden = "<input type=hidden name=room value=\"" + esc(name) + "\">"
        val heading = if (answering == null) "<h2 id=post>Post in this room</h2>" else
            "<h2 id=post>Reply</h2><p class=sub>to: " + esc(Rooms.snippet(answering.post.text)) +
                " <a href=\"" + here + "\">Cancel</a></p>"
        val replyTo = answering?.let { "<input type=hidden name=re value=" + it.record.id + ">" } ?: ""

        return html(
            """
            <p><a href=/>All rooms</a></p>
            <h1>${esc(Rooms.label(name))}</h1>
            ${banner(message)}
            <form method=get action=/room>
              $hidden
              <label>Search this room<input name=q maxlength=100 value="${esc(search)}"></label>
              <button type=submit>Search</button>
            </form>
            $rows
            $more

            $heading
            <form method=post action=/post>
              $hidden
              $replyTo
              <label>Your name<input name=name maxlength=40 autocomplete=name></label>
              <label>Message<textarea name=text rows=4 maxlength=$MAX_NOTICE_CHARS required></textarea></label>
              <button type=submit>Post</button>
            </form>
            <p class=note>Anything posted here is public and signed by the hub, not by you.
            For private messages you need the app.</p>
            """.trimIndent()
        )
    }

    /**
     * Only ever a number, and the same answer for a code nobody has as for one with nothing waiting: there
     * are few enough codes to try them all, which must not add up to a list of who is here.
     */
    private fun lookup(rawCode: String, address: String): Response {
        val code = rawCode.trim().uppercase(Locale.UK)
        if (code.isBlank()) return board("Enter a mailbox code.")

        if (!lookups.allows(address)) return board("Too many checks just now. Wait a few minutes and try again.")

        val waiting = runBlocking { mailbox.waitingForCode(code) }
        val body = "<p class=count>" + waiting + " message" + (if (waiting == 1) "" else "s") + " waiting</p>" +
            "<p>The hub cannot read them: they are encrypted to your key. Open the app " +
            "near this hub to collect them, or ask at the desk for an assisted mailbox.</p>" +
            (if (waiting == 0) "<p class=note>If you expected some, check the code.</p>" else "")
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
          <title>Subspace</title>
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
            li.l1 { margin-left: 1rem; } li.l2 { margin-left: 2rem; }
            li.l3 { margin-left: 3rem; } li.l4 { margin-left: 4rem; }
            .reply { display: block; font-size: .85rem; }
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
            a.get { display: inline-block; margin: .25rem 0 .5rem; padding: .6rem 1.2rem;
                    border-radius: 6px; background: #2f7d58; color: #fff; text-decoration: none; }
            ol { padding-left: 1.3rem; } ol li { margin: .4rem 0; }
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
        private const val MAX_SHOWN = 100

        private const val FORM = "application/x-www-form-urlencoded"

        /** Room for the longest notice with every character escaped, and no more. */
        const val MAX_POST_BYTES = 16L * 1024
        const val MAX_CONNECTIONS = 40

        /** Posts in [WINDOW_MS], from one address and from all of them. */
        const val POSTS_EACH = 10
        const val POSTS_ALL = 60
        const val WINDOW_MS = 10 * 60_000L

        /** Checks for waiting post, the same. */
        const val LOOKUPS_EACH = 10
        const val LOOKUPS_ALL = 100

        /** On a network of this hub's own, rather than out on the internet. */
        fun isLocal(address: String?): Boolean {
            if (address.isNullOrEmpty()) return false
            val a = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return false
            val unique = a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC
            return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || unique
        }
    }
}
