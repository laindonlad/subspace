package club.laindon.mesh.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import club.laindon.mesh.art.Art

/* Draws what `Art` in :core describes. The PC's counterpart is `Graphics.kt` in :desktop. */

internal fun rgb(value: Int, alpha: Float = 1f) = Color(0xFF000000.toInt() or value).copy(alpha = alpha)

private val vectors = HashMap<Art.Icon, ImageVector>()

private fun vector(icon: Art.Icon): ImageVector = vectors.getOrPut(icon) {
    ImageVector.Builder(
        defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = Art.GRID, viewportHeight = Art.GRID,
    ).apply {
        if (icon.line.isNotEmpty()) addPath(
            addPathNodes(icon.line),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = Art.STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        if (icon.solid.isNotEmpty()) addPath(addPathNodes(icon.solid), fill = SolidColor(Color.Black))
    }.build()
}

/** Decoration: whatever it means is said in words beside it. */
@Composable
fun Glyph(
    icon: Art.Icon,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
) = Icon(vector(icon), contentDescription = null, modifier = modifier.size(size), tint = tint)

/** A heading with its picture. */
@Composable
fun Section(icon: Art.Icon, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** What goes inside a button, in the button's own colour, so that it fades with it when disabled. */
@Composable
fun Labelled(icon: Art.Icon, text: String) {
    Glyph(icon, size = 18.dp, tint = LocalContentColor.current)
    Spacer(Modifier.width(6.dp))
    Text(text)
}

@Composable
fun Logo(size: Dp, modifier: Modifier = Modifier) {
    val bubble = remember { PathParser().parsePathString(Art.MARK_BUBBLE).toPath() }
    val line = remember { PathParser().parsePathString(Art.MARK_LINE).toPath() }
    val nodes = remember { PathParser().parsePathString(Art.MARK_NODES).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / Art.GRID, pivot = Offset.Zero) {
            drawPath(
                bubble,
                Brush.linearGradient(listOf(rgb(Art.MINT), rgb(Art.TEAL)), Offset(2f, 2f), Offset(22f, 22f)),
            )
            drawPath(
                line, rgb(Art.INK),
                style = Stroke(Art.MARK_LINE_WIDTH, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(nodes, rgb(Art.INK))
        }
    }
}

/** A round badge with an icon in it: what a room has where a person has initials. */
@Composable
fun IconDisc(icon: Art.Icon, tint: Color) {
    Box(
        Modifier
            .size(40.dp)
            .background(tint.copy(alpha = .16f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, size = 22.dp, tint = tint) }
}

/**
 * A person's initials, or a mast for a hub. The tick is the only part of it that means anything: see
 * `Art.colourOf`.
 */
@Composable
fun Avatar(mailboxId: String, name: String, trusted: Boolean, hub: Boolean) {
    Box(Modifier.size(40.dp)) {
        Box(
            Modifier
                .size(40.dp)
                .background(rgb(Art.colourOf(mailboxId)), if (hub) RoundedCornerShape(10.dp) else CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (hub) {
                Glyph(Art.HUB, size = 24.dp, tint = rgb(Art.INK))
            } else {
                // Not read out: the name is beside it.
                Text(
                    Art.initials(name),
                    color = rgb(Art.INK),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
        if (trusted) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(17.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape)
                    .padding(1.5.dp)
                    .background(rgb(Art.MINT), CircleShape)
                    .semantics { contentDescription = "Confirmed" },
                contentAlignment = Alignment.Center,
            ) { Glyph(Art.TICK, size = 11.dp, tint = rgb(Art.INK)) }
        }
    }
}

/** A small label with an icon, for what has become of a message. */
@Composable
fun Chip(icon: Art.Icon, text: String, colour: Color) {
    Row(
        Modifier
            .background(colour.copy(alpha = .15f), CircleShape)
            .padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, size = 14.dp, tint = colour)
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = colour)
    }
}

/** What an empty list shows instead of a blank space. */
@Composable
fun EmptyState(icon: Art.Icon, text: String) {
    val ring = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(140.dp)) {
                listOf(64, 48, 32).forEach { drawCircle(ring.copy(alpha = .10f), it.dp.toPx()) }
                fun dot(x: Int, y: Int, r: Dp, c: Color) =
                    drawCircle(c, r.toPx(), center + Offset(x.dp.toPx(), y.dp.toPx()))
                dot(-56, -24, 4.dp, ring)
                dot(44, -42, 5.dp, ring)
                dot(49, 33, 3.5.dp, rgb(Art.TEAL))
                dot(-37, 45, 3.dp, rgb(Art.TEAL))
            }
            Glyph(icon, size = 40.dp, tint = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * The town and the mesh over it. This device is the ringed node, and one of its links is lit for each
 * peer linked now, so the picture says something true. Nothing moves except one ripple as a peer links:
 * a screen that animates for ever is a battery that does not last.
 */
@Composable
fun Scene(running: Boolean, hub: Boolean, peers: Int, modifier: Modifier = Modifier) {
    val ripple = remember { Animatable(1f) }
    var before by remember { mutableIntStateOf(peers) }
    LaunchedEffect(peers) {
        val more = peers > before
        before = peers
        ripple.snapTo(if (more) 0f else 1f)
        if (more) ripple.animateTo(1f, tween(800))
    }
    Canvas(modifier) {
        drawRect(
            Brush.linearGradient(
                listOf(
                    rgb(if (running) Art.SKY_TOP else Art.SKY_TOP_OFF),
                    rgb(if (running) Art.SKY_LOW else Art.SKY_LOW_OFF),
                ),
                Offset.Zero, Offset(size.width * .4f, size.height),
            )
        )
        val lit = if (running) peers.coerceIn(0, Art.OWN_LINKS) else 0
        val span = minOf(size.width * Art.MESH_SHARE, size.height * Art.MESH_ASPECT)
        val left = size.width - size.height * Art.MESH_MARGIN - span
        fun at(i: Int) = Offset(left + Art.NODES[i].x * span, Art.NODES[i].y * size.height)
        Art.LINKS.forEachIndexed { i, (a, b) ->
            drawLine(
                if (i < lit) rgb(Art.MINT) else rgb(Art.SNOW, .16f), at(a), at(b),
                strokeWidth = (if (i < lit) 2.dp else 1.dp).toPx(),
            )
        }
        for (i in 1 until Art.NODES.size) {
            if (i <= lit) {
                drawCircle(rgb(Art.MINT, .25f), 8.dp.toPx(), at(i))
                drawCircle(rgb(Art.SNOW), 4.dp.toPx(), at(i))
            } else {
                drawCircle(rgb(Art.SNOW, .38f), 2.5.dp.toPx(), at(i))
            }
        }
        val me = if (!running) rgb(Art.SNOW, .4f) else if (hub) rgb(Art.AMBER) else rgb(Art.MINT)
        if (running) {
            drawCircle(me.copy(alpha = .12f), 18.dp.toPx(), at(0))
            drawCircle(me.copy(alpha = .22f), 11.dp.toPx(), at(0))
        }
        drawCircle(me, 5.5.dp.toPx(), at(0))
        if (ripple.value < 1f) drawCircle(
            me.copy(alpha = (1f - ripple.value) * .7f), (10 + ripple.value * 70).dp.toPx(), at(0),
            style = Stroke(2.dp.toPx()),
        )
        town()
    }
}

private fun DrawScope.town() {
    val h = size.height
    val tile = Path().apply {
        moveTo(0f, h)
        Art.ROOFS.forEach { (x, y) -> lineTo(x * h, h - y * h) }
        // A pixel over, so that no seam shows between one copy and the next.
        lineTo(Art.ROOFS_WIDTH * h + 1, h - Art.ROOFS.last().second * h)
        lineTo(Art.ROOFS_WIDTH * h + 1, h)
        close()
    }
    var x = 0f
    while (x < size.width) {
        translate(left = x) { drawPath(tile, rgb(Art.TOWN)) }
        x += Art.ROOFS_WIDTH * h
    }
}
