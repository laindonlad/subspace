package club.laindon.mesh.sim

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.concurrent.withLock
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** The site in three dimensions. Drag to turn, right-drag to slide, wheel to zoom, click a person. */
class MapView(private val run: Runner) : JComponent() {

    private var yaw = Math.toRadians(28.0)
    private var tilt = Math.toRadians(38.0)
    private var scale = 4.0
    private var ox = 0.0
    private var oy = 0.0
    private var fitted: World? = null
    private var mouse: Point? = null
    private var backdrop: BufferedImage? = null
    private var backdropKey = ""

    private class Flash(val hop: Hop, val until: Long)
    private val flashes = ArrayList<Flash>()

    init {
        val m = object : MouseAdapter() {
            private var from: Point? = null
            private var pressed: Point? = null
            override fun mousePressed(e: MouseEvent) { from = e.point; pressed = e.point }
            override fun mouseDragged(e: MouseEvent) {
                val f = from ?: return
                val dx = e.x - f.x
                val dy = e.y - f.y
                if (SwingUtilities.isLeftMouseButton(e)) {
                    yaw += dx * 0.008
                    tilt = (tilt + dy * 0.006).coerceIn(Math.toRadians(8.0), Math.toRadians(90.0))
                } else {
                    ox += dx
                    oy += dy
                }
                from = e.point
            }
            override fun mouseReleased(e: MouseEvent) {
                val p = pressed ?: return
                if (hypot((e.x - p.x).toDouble(), (e.y - p.y).toDouble()) < 4 && SwingUtilities.isLeftMouseButton(e)) {
                    run.lock.withLock { run.chosen = under(e.point)?.takeIf { it.mid >= 0 } }
                }
            }
            override fun mouseMoved(e: MouseEvent) { mouse = e.point }
            override fun mouseExited(e: MouseEvent) { mouse = null }
            override fun mouseWheelMoved(e: MouseWheelEvent) {
                val f = Math.pow(1.12, -e.preciseWheelRotation)
                val cx = width / 2.0
                val cy = height / 2.0
                ox = (ox - (e.x - cx)) * f + (e.x - cx)
                oy = (oy - (e.y - cy)) * f + (e.y - cy)
                scale *= f
            }
        }
        addMouseListener(m)
        addMouseMotionListener(m)
        addMouseWheelListener(m)
    }

    fun fit() { fitted = null }

    fun fromAbove() { tilt = Math.toRadians(90.0); yaw = 0.0; fitted = null }

    fun fromTheSide() { tilt = Math.toRadians(14.0); yaw = Math.toRadians(8.0); fitted = null }

    // ---- where a point lands on the screen --------------------------------

    private var mx = 0.0
    private var my = 0.0
    private var lift = 1.0

    private fun sx(x: Double, y: Double) = width / 2.0 + ox + scale * ((x - mx) * cos(yaw) - (y - my) * sin(yaw))
    private fun depth(x: Double, y: Double) = (x - mx) * sin(yaw) + (y - my) * cos(yaw)
    private fun sy(x: Double, y: Double, z: Double) =
        height / 2.0 + oy + scale * (depth(x, y) * sin(tilt) - z * lift * cos(tilt))

    private fun frame(w: World) {
        mx = w.w / 2
        my = w.h / 2
        lift = w.lift
        if (fitted === w || width == 0) return
        fitted = w
        scale = 1.0
        ox = 0.0
        oy = 0.0
        var x0 = 1e9; var x1 = -1e9; var y0 = 1e9; var y1 = -1e9
        fun see(x: Double, y: Double, z: Double) {
            x0 = min(x0, sx(x, y)); x1 = maxOf(x1, sx(x, y))
            y0 = min(y0, sy(x, y, z)); y1 = maxOf(y1, sy(x, y, z))
        }
        for (x in listOf(0.0, w.w)) for (y in listOf(0.0, w.h)) see(x, y, w.ground(x, y))
        for (b in w.buildings) for (x in listOf(b.x0, b.x1)) for (y in listOf(b.y0, b.y1)) see(x, y, b.top)
        val s = min((width - 50) / (x1 - x0), (height - 150) / (y1 - y0))
        val cx = (x0 + x1) / 2 - width / 2.0
        val cy = (y0 + y1) / 2 - height / 2.0
        scale = s
        ox = -cx * s
        oy = -cy * s + 15
    }

    private fun under(p: Point): Person? = run.sim.people
        .filter { it.onAir || it.isHub || (it.mid < 0 && !(it.place.away && !it.walking)) }
        .minByOrNull { hypot(sx(it.x, it.y) - p.x, sy(it.x, it.y, it.z) - p.y) + if (it.mid < 0) 4 else 0 }
        ?.takeIf { hypot(sx(it.x, it.y) - p.x, sy(it.x, it.y, it.z) - p.y) < 11 }

    // ---- drawing ------------------------------------------------------------

    override fun paintComponent(g0: Graphics) {
        val g = Look.smooth(g0)
        g.color = Look.BACK
        g.fillRect(0, 0, width, height)
        run.lock.withLock {
            val sim = run.sim
            frame(sim.world)
            g.drawImage(ground(sim.world), 0, 0, null)
            links(g, sim)
            if (run.show == Show.MESSAGE) tree(g, sim)
            flashes(g, sim)
            dots(g, sim)
            hubs(g, sim)
            words(g, sim)
            mouse?.let { m -> under(m)?.let { about(g, sim, it, m) } }
        }
        run.loading?.let {
            g.color = Color(0, 0, 0, 150)
            g.fillRect(0, 0, width, height)
            g.color = Look.INK
            g.font = Look.BIG
            g.drawString(it, (width - g.fontMetrics.stringWidth(it)) / 2, height / 2)
        }
    }

    private fun poly(vararg p: Triple<Double, Double, Double>): Path2D = Path2D.Double().apply {
        p.forEachIndexed { i, (x, y, z) -> if (i == 0) moveTo(sx(x, y), sy(x, y, z)) else lineTo(sx(x, y), sy(x, y, z)) }
        closePath()
    }

    private fun slab(b: Building, z: Double) =
        poly(Triple(b.x0, b.y0, z), Triple(b.x1, b.y0, z), Triple(b.x1, b.y1, z), Triple(b.x0, b.y1, z))

    /** Streets and buildings do not move, so they are drawn once for each point of view. */
    private fun ground(w: World): BufferedImage {
        val key = "$yaw $tilt $scale $ox $oy $width $height ${System.identityHashCode(w)}"
        backdrop?.let { if (key == backdropKey) return it }
        val img = BufferedImage(maxOf(1, width), maxOf(1, height), BufferedImage.TYPE_INT_ARGB)
        val g = Look.smooth(img.createGraphics())
        g.stroke = BasicStroke((7 * scale).toFloat().coerceIn(1f, 40f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.color = Color(0x22, 0x26, 0x2b)
        fun street(x0: Double, y0: Double, x1: Double, y1: Double) {
            val p = Path2D.Double()
            for (i in 0..24) {
                val x = x0 + (x1 - x0) * i / 24
                val y = y0 + (y1 - y0) * i / 24
                val z = w.ground(x, y)
                if (i == 0) p.moveTo(sx(x, y), sy(x, y, z)) else p.lineTo(sx(x, y), sy(x, y, z))
            }
            g.draw(p)
        }
        w.xs.forEach { street(it, w.ys.first(), it, w.ys.last()) }
        w.ys.forEach { street(w.xs.first(), it, w.xs.last(), it) }

        g.stroke = Look.THIN
        val edge = Color(0x9a, 0xa8, 0xbc, 85)
        val inner = Color(0x9a, 0xa8, 0xbc, 34)
        val hubAt = w.hubs.map { it.at.b }
        for (b in w.buildings.sortedBy { depth(it.cx, it.cy) }) {
            val tint = if (b in hubAt) Color(0xff, 0xd8, 0x80) else Color(0x8c, 0x9c, 0xb4)
            val corners = listOf(b.x0 to b.y0, b.x1 to b.y0, b.x1 to b.y1, b.x0 to b.y1)
            g.color = Look.faint(tint, 26)
            g.fill(slab(b, b.base))
            for (i in 0..3) {
                val (ax, ay) = corners[i]
                val (bx, by) = corners[(i + 1) % 4]
                if (depth((ax + bx) / 2, (ay + by) / 2) < depth(b.cx, b.cy)) continue // facing away
                g.color = Look.faint(tint, 24)
                g.fill(poly(Triple(ax, ay, b.base), Triple(bx, by, b.base), Triple(bx, by, b.top), Triple(ax, ay, b.top)))
            }
            g.color = Look.faint(tint, 20)
            g.fill(slab(b, b.top))
            if (b.storey * lift * cos(tilt) * scale > 5) {
                g.color = inner
                for (f in 1 until b.floors) g.draw(slab(b, b.base + f * b.storey))
            }
            g.color = edge
            g.draw(slab(b, b.base))
            g.draw(slab(b, b.top))
            for ((x, y) in corners) g.draw(Line2D.Double(sx(x, y), sy(x, y, b.base), sx(x, y), sy(x, y, b.top)))
            g.font = Look.SMALL
            if (w.buildings.size < 10) {
                g.color = Look.SOFT
                val tw = g.fontMetrics.stringWidth(b.name)
                g.drawString(b.name, (sx(b.cx, b.cy) - tw / 2).toFloat(), (sy(b.cx, b.cy, b.top) - 6).toFloat())
            }
            if (w.buildings.size < 4 && b.floors > 3 && tilt < 1.2) {
                g.color = Look.SOFT
                val (x, y) = corners.minByOrNull { sx(it.first, it.second) }!!
                for (f in 0 until b.floors) {
                    val z = b.base + (f + 0.35) * b.storey
                    val t = if (f == 0) "ground" else "floor $f"
                    g.drawString(t, (sx(x, y) - g.fontMetrics.stringWidth(t) - 7).toFloat(), sy(x, y, z).toFloat())
                }
            }
        }
        g.dispose()
        backdrop = img
        backdropKey = key
        return img
    }

    private fun px(p: Person) = lerp(p.px, p.x)
    private fun py(p: Person) = lerp(p.py, p.y)
    private fun pz(p: Person) = lerp(p.pz, p.z)
    private fun lerp(a: Double, b: Double) = a + (b - a) * run.fraction
    private fun at(p: Person) = sx(px(p), py(p)) to sy(px(p), py(p), pz(p))

    private fun line(g: Graphics2D, a: Person, b: Person) {
        val (ax, ay) = at(a)
        val (bx, by) = at(b)
        g.draw(Line2D.Double(ax, ay, bx, by))
    }

    private fun links(g: Graphics2D, sim: Sim) {
        g.stroke = Look.THIN
        val faint = (2600 / (sim.links.size + 60)).coerceIn(7, 30)
        for (l in sim.links) {
            g.color = if (l.coded) Color(0x98, 0x87, 0xef, faint + 12) else Color(0xb0, 0xc4, 0xde, faint)
            line(g, l.a, l.b)
        }
        // Meetings now: thin while they get through to each other, solid while mail is passing.
        for (s in sim.meshes[run.shown.ordinal].sessions) {
            val sending = s.phase == 2 && (s.i < s.out.size || s.j < s.back.size)
            g.stroke = if (sending) Look.TWO else Look.THIN
            g.color = Look.faint(if (sending) Look.INK else Color(0x7f, 0xb6, 0xe8), if (sending) 190 else 70)
            line(g, s.link.a, s.link.b)
        }
    }

    /** How the followed message got to everyone who has it. */
    private fun tree(g: Graphics2D, sim: Sim) {
        val hops = sim.meshes[run.shown.ordinal].hops.getOrNull(run.followed) ?: return
        val to = sim.letters[run.followed].to
        g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (h in hops) {
            g.color = Look.faint(if (h.to == to) Look.GOOD else Look.HOT, if (hops.size > 80) 70 else 130)
            g.draw(Line2D.Double(sx(h.fx, h.fy), sy(h.fx, h.fy, h.fz), sx(h.tx, h.ty), sy(h.tx, h.ty, h.tz)))
        }
    }

    private fun sx(x: Float, y: Float) = sx(x.toDouble(), y.toDouble())
    private fun sy(x: Float, y: Float, z: Float) = sy(x.toDouble(), y.toDouble(), z.toDouble())

    /** A dot running along the line for every message just handed over. */
    private fun flashes(g: Graphics2D, sim: Sim) {
        val now = System.currentTimeMillis()
        sim.meshes[run.shown.ordinal].fresh?.let { f ->
            f.forEach { if (flashes.size < 500) flashes += Flash(it, now + FLASH_MS) }
            f.clear()
        }
        flashes.removeAll { it.until < now }
        for (f in flashes) {
            val t = 1 - (f.until - now) / FLASH_MS.toDouble()
            val h = f.hop
            val x = sx(h.fx, h.fy) + (sx(h.tx, h.ty) - sx(h.fx, h.fy)) * t
            val y = sy(h.fx, h.fy, h.fz) + (sy(h.tx, h.ty, h.tz) - sy(h.fx, h.fy, h.fz)) * t
            g.color = Look.faint(Color(0xff, 0xe0, 0xb0), (230 * (1 - t * 0.5)).toInt())
            g.fill(Ellipse2D.Double(x - 2.2, y - 2.2, 4.4, 4.4))
        }
    }

    private fun dots(g: Graphics2D, sim: Sim) {
        val mesh = sim.meshes[run.shown.ordinal]
        val rec = mesh.letterRec.getOrElse(run.followed) { -1 }
        val letter = sim.letters.getOrNull(run.followed)
        val most = maxOf(10, mesh.boxes.indices.filter { !sim.members[it].isHub }.maxOf { mesh.boxes[it].live.size })
        val small = if (sim.members.size > 220) 3.0 else 3.8
        for (p in sim.people) {
            if (p.isHub) continue
            if (p.place.away && !p.walking) continue
            val (x, y) = at(p)
            if (p.mid < 0) {
                g.color = Color(0x78, 0x7e, 0x88, 90)
                g.fill(Ellipse2D.Double(x - 1.2, y - 1.2, 2.4, 2.4))
                continue
            }
            var r = small
            val box = mesh.boxes[p.mid]
            val colour = when (run.show) {
                Show.MESSAGE -> when {
                    rec < 0 -> REST
                    letter!!.to == p.mid && box.has.get(rec) -> { r += 1.5; Look.GOOD }
                    carries(box, rec) -> { r += 0.8; if (mesh.spare(p.mid, box.live.getValue(rec)) > 0) Look.HOT else Look.HELD }
                    box.has.get(rec) -> Look.faint(Look.GOOD, 170)
                    else -> REST
                }
                Show.LOAD -> Look.ramp(box.live.size.toDouble() / most)
                Show.HEIGHT -> Look.ramp(p.height / 40)
                Show.PHONE -> Look.SERIES[p.kind.ordinal.coerceAtMost(4)]
            }
            g.color = Look.BACK
            g.fill(Ellipse2D.Double(x - r - 1, y - r - 1, 2 * r + 2, 2 * r + 2))
            if (p.asleep) { // a ring: in the carrier's colour if it has the message
                val holds = run.show == Show.MESSAGE && carries(box, rec)
                g.color = if (holds) colour else Color(0x60, 0x66, 0x70)
                g.stroke = if (holds) Look.TWO else Look.THIN
                val s = if (holds) r else 2.5
                g.draw(Ellipse2D.Double(x - s, y - s, 2 * s, 2 * s))
            } else {
                g.color = colour
                g.fill(Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r))
            }
            if (run.show == Show.MESSAGE && letter != null && (p.mid == letter.from || p.mid == letter.to)) {
                g.color = if (p.mid == letter.from) Look.INK else Look.GOOD
                g.stroke = Look.TWO
                g.draw(Ellipse2D.Double(x - 8, y - 8, 16.0, 16.0))
                g.font = Look.SMALL
                g.color = Look.INK
                g.drawString(if (p.mid == letter.from) "from" else "to", (x + 10).toFloat(), (y + 4).toFloat())
            }
            if (p === run.chosen) {
                g.color = Look.INK
                g.stroke = Look.THIN
                g.draw(Rectangle2D.Double(x - 8, y - 8, 16.0, 16.0))
            }
        }
    }

    private fun carries(box: Mesh.Box, rec: Int) = box.live[rec]?.let { !it.delivered } ?: false

    private fun hubs(g: Graphics2D, sim: Sim) {
        val mesh = sim.meshes[run.shown.ordinal]
        val rec = mesh.letterRec.getOrElse(run.followed) { -1 }
        for (p in sim.members) {
            if (!p.isHub) continue
            val (x, y) = at(p)
            val d = Path2D.Double().apply { moveTo(x, y - 8); lineTo(x + 8, y); lineTo(x, y + 8); lineTo(x - 8, y); closePath() }
            val box = mesh.boxes[p.mid]
            g.color = if (run.show == Show.MESSAGE && rec >= 0 && box.live.containsKey(rec)) Look.HOT
                else if (run.show == Show.MESSAGE && rec >= 0 && box.has.get(rec)) Look.GOOD else Color(0xff, 0xd8, 0x80)
            g.fill(d)
            g.color = Look.BACK
            g.stroke = Look.TWO
            g.draw(d)
            g.font = Look.SMALL
            g.color = Look.INK
            g.drawString(p.name + " (" + box.live.size + ")", (x + 12).toFloat(), (y + 4).toFloat())
        }
    }

    private fun words(g: Graphics2D, sim: Sim) {
        g.font = Look.BIG
        g.color = Look.INK
        g.drawString(Look.clock(sim.now), 18, 32)
        g.font = Look.PLAIN
        g.color = Look.SOFT
        val mesh = sim.meshes[run.shown.ordinal]
        val on = sim.members.count { it.onAir }
        g.drawString(
            "%s  ·  running at ×%.0f  ·  %d phones and hubs on the air  ·  %d pairs in range  ·  %d meetings now  ·  a meeting takes about %s"
                .format(sim.world.title, run.actual, on, sim.links.size, mesh.sessions.size,
                    Look.span(if (mesh.finished == 0L) Double.NaN else mesh.meetSecs / mesh.finished)),
            18, 52,
        )
        g.color = Look.of(run.shown)
        g.fillRect(18, 63, 10, 10)
        g.color = Look.INK
        g.drawString("Showing: " + run.shown.label, 34, 73)
        g.color = Look.SOFT
        g.drawString(run.shown.detail, 34, 90)

        val l = sim.letters.getOrNull(run.followed)
        if (l != null && run.show == Show.MESSAGE) {
            val rec = mesh.letterRec[l.index]
            val holders = mesh.boxes.count { b -> b.live[rec]?.let { !it.delivered } ?: false }
            val gone = sim.members.count { !it.isHub && it.place.away && !it.walking && carries(mesh.boxes[it.mid], rec) }
            val reached = mesh.hops[l.index].size
            val at = mesh.deliveredAt[l.index]
            val text = if (l.notice) "Hub notice, sent %s ago: %d devices have it".format(Look.span(sim.now - l.at), holders)
                else "Message from %s to %s, sent %s ago: ".format(where(sim, l.from), where(sim, l.to), Look.span(sim.now - l.at)) +
                    (if (at >= 0) "delivered after " + Look.span(at - l.at) else "not delivered yet") +
                    ". Handed over $reached times; phones and hubs still holding it: $holders" +
                    (if (gone > 0) ", $gone of them off the map." else ".")
            g.font = Look.PLAIN
            g.color = Color(0x19, 0x1c, 0x20, 220)
            val w = g.fontMetrics.stringWidth(text) + 24
            g.fillRoundRect(12, height - 66, w, 28, 8, 8)
            g.color = Look.INK
            g.drawString(text, 24, height - 47)
        }
        legend(g)
    }

    private fun where(sim: Sim, i: Int): String {
        val p = sim.members[i]
        return p.name + " (" + (p.b?.let { it.name + (if (it.floors > 1) ", floor " + it.floorAt(p.z) else "") }
            ?: if (p.place.away && !p.walking) "gone home" else "outside") + ")"
    }

    private fun legend(g: Graphics2D) {
        g.font = Look.SMALL
        var x = 18.0
        val y = height - 18.0
        fun item(c: Color, label: String, shape: Int = 0) {
            g.color = c
            g.stroke = Look.THIN
            when (shape) {
                1 -> g.draw(Ellipse2D.Double(x, y - 8, 6.0, 6.0))
                2 -> g.draw(Line2D.Double(x - 2, y - 4, x + 10, y - 4))
                else -> g.fill(Ellipse2D.Double(x, y - 9, 8.0, 8.0))
            }
            g.color = Look.SOFT
            g.drawString(label, (x + 13).toFloat(), y.toFloat())
            x += g.fontMetrics.stringWidth(label) + 30
        }
        when (run.show) {
            Show.MESSAGE -> {
                item(Look.HOT, "carrying, can pass on"); item(Look.HELD, "carrying, none to spare")
                item(Look.GOOD, "delivered, or knows so"); item(REST, "has not got it")
            }
            Show.LOAD -> { item(Look.ramp(0.0), "few messages held"); item(Look.ramp(0.5), "half the most"); item(Look.ramp(0.99), "most") }
            Show.HEIGHT -> { item(Look.ramp(0.0), "ground"); item(Look.ramp(0.5), "20 m"); item(Look.ramp(0.99), "40 m") }
            Show.PHONE -> Kind.entries.take(5).forEachIndexed { i, k -> item(Look.SERIES[i], k.label) }
        }
        item(Color(0x80, 0x86, 0x90), "ring: app stopped", 1)
        item(Color(0x78, 0x7e, 0x88, 130), "iPhone, or no app")
        item(Color(0xb0, 0xc4, 0xde, 150), "in range", 2)
        item(Color(0x98, 0x87, 0xef), "long-range only", 2)
    }

    private fun about(g: Graphics2D, sim: Sim, p: Person, at: Point) {
        val box = if (p.mid >= 0) sim.meshes[run.shown.ordinal].boxes[p.mid] else null
        val lines = listOfNotNull(
            p.name + if (p.isHub) "" else ", " + p.role.label,
            p.kind.label + if (p.longRange) ", long range" else "",
            (p.b?.let { it.name + ", floor " + it.floorAt(p.z) } ?: "Outside") + ", %.0f m up".format(p.height),
            if (p.mid < 0) "Takes no part" else if (p.asleep) "App stopped by the phone" else p.degree.toString() + " in range, meets %.0f new an hour".format(p.reach),
            if (p.mid >= 0 && p.kind == Kind.NO_PLAY) "No Play services: can only meet a PC hub" else null,
            box?.let { "Holding ${it.live.size}, has passed on ${it.passed}" },
            if (p.isHub) null else box?.let { followedLine(sim, p, it) },
            if (p.mid >= 0 && !p.isHub) "Click, then Send, to write from here" else null,
        )
        g.font = Look.SMALL
        val w = lines.maxOf { g.fontMetrics.stringWidth(it) } + 20
        val h = lines.size * 16 + 12
        val x = (at.x + 16).coerceAtMost(width - w - 6)
        val y = (at.y + 12).coerceAtMost(height - h - 6)
        g.color = Color(0x22, 0x26, 0x2b, 240)
        g.fillRoundRect(x, y, w, h, 8, 8)
        g.color = Look.INK
        lines.forEachIndexed { i, s -> g.drawString(s, x + 10, y + 18 + i * 16) }
    }

    /** What this phone may still do with the message being followed. */
    private fun followedLine(sim: Sim, p: Person, box: Mesh.Box): String? {
        if (run.show != Show.MESSAGE) return null
        val mesh = sim.meshes[run.shown.ordinal]
        val rec = mesh.letterRec.getOrElse(run.followed) { -1 }
        if (rec < 0 || sim.letters[run.followed].to == p.mid || !carries(box, rec)) return null
        return when (val n = mesh.spare(p.mid, box.live.getValue(rec))) {
            Mesh.NO_LIMIT -> "Has the message, gives it to everyone"
            0 -> "Has the message, none to spare: waits for the recipient, a hub or a phone nearer one"
            else -> "Has the message, $n more ${if (n == 1) "copy" else "copies"} to give"
        }
    }

    private companion object {
        const val FLASH_MS = 700L
        val REST = Color(0x6f, 0x86, 0xa3)
    }
}
