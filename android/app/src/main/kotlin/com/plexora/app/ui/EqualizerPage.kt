package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.EqPreset
import com.plexora.core.EqSettings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val HIGH = 200.dp

/** The equalizer (viewEq). */
@Composable
fun EqualizerPage(model: AppModel) = Paged(model, "Equalizer", "Settings", Icons.Equalizer, back = true) {
    var eq by remember { mutableStateOf(model.player.sound.eq) }
    var naming by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<EqPreset?>(null) }
    fun set(new: EqSettings) {
        eq = new
        model.player.sound = model.player.sound.copy(eq = new)
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) {
        Column(Modifier.widthIn(max = 640.dp)) {
            Card(18) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Words("Equalizer", size = 16f, weight = 700)
                        Words(if (eq.on) eq.title else "Off", size = 13f, color = Colors.text2)
                    }
                    Toggle("Equalizer", eq.on) { set(eq.copy(on = it)) }
                }
            }
            FlowRow(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for (p in EqSettings.PRESETS) Chip(p.name, p.bands == eq.bands) { set(eq.copy(on = true, bands = p.bands)) }
                for (p in eq.mine) Chip(p.name, p.bands == eq.bands, { held = p }) { set(eq.copy(on = true, bands = p.bands)) }
                if ((EqSettings.PRESETS + eq.mine).none { it.bands == eq.bands }) Chip("Custom", true) {}
            }
            Row(Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Colors.surface).padding(start = 6.dp, end = 12.dp, top = 16.dp, bottom = 14.dp), Arrangement.spacedBy(4.dp)) {
                Column(Modifier.padding(top = 24.dp).size(34.dp, HIGH), Arrangement.SpaceBetween, Alignment.End) { for (t in listOf("+12", "0 dB", "−12")) Words(t, size = 10.5f, color = Colors.text2, lines = 1) }
                Row(Modifier.weight(1f).drawBehind {
                    val top = 24.dp.toPx()
                    val h = HIGH.toPx()
                    val dim = if (eq.on) 1f else 0.4f
                    drawLine(Color.White.copy(alpha = 0.14f * dim), Offset(0f, top + h / 2), Offset(size.width, top + h / 2), 1.dp.toPx())
                    val p = eq.bands.mapIndexed { i, v -> Offset((i + 0.5f) / eq.bands.size * size.width, top + h / 2 * (1 - v / EqSettings.RANGE)) }
                    val line = Path().apply {
                        moveTo(p[0].x, p[0].y)
                        for (i in 0 until p.lastIndex) {
                            val a = p[(i - 1).coerceAtLeast(0)]
                            val d = p[(i + 2).coerceAtMost(p.lastIndex)]
                            cubicTo(p[i].x + (p[i + 1].x - a.x) / 6, p[i].y + (p[i + 1].y - a.y) / 6, p[i + 1].x - (d.x - p[i].x) / 6, p[i + 1].y - (d.y - p[i].y) / 6, p[i + 1].x, p[i + 1].y)
                        }
                    }
                    val fill = Path().apply { addPath(line); lineTo(p.last().x, top + h / 2); lineTo(p[0].x, top + h / 2); close() }
                    drawPath(fill, Color(0xFF5B8FF5).copy(alpha = 0.2f * dim))
                    drawPath(line, Color(0xFF5B8FF5).copy(alpha = dim), style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round))
                }) {
                    eq.bands.forEachIndexed { i, v ->
                        val hz = EqSettings.HZ[i]
                        Band(if (hz >= 1000) "${hz / 1000}k" else "$hz", v, eq.on, Modifier.weight(1f)) { new -> set(eq.copy(on = true, bands = eq.bands.toMutableList().also { it[i] = new })) }
                    }
                }
            }
            Card(18, 12) {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Words("Preamp", weight = 600)
                    Words("${decibels(eq.preamp)} dB", size = 13f, color = Colors.text2)
                }
                Slide(eq.preamp, -EqSettings.RANGE..EqSettings.RANGE, "Preamp") { set(eq.copy(on = true, preamp = (it * 2).roundToInt() / 2f)) }
            }
            Card(18, 12) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                        Words("Keep it from distorting", weight = 700)
                        Words("Turns everything down by as much as the biggest boost, so loud songs don't crackle", size = 12.5f, color = Colors.text2, line = 1.4f)
                    }
                    Toggle("Keep it from distorting", eq.limit) { set(eq.copy(limit = it)) }
                }
            }
            FlowRow(Modifier.padding(top = 16.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp)) {
                Btn("Save as a preset", icon = Icons.Plus) { naming = true }
                Btn("Back to flat", kind = Kind.GHOST) { set(eq.copy(bands = EqSettings.PRESETS[0].bands, preamp = 0f)) }
            }
            Words("It shapes everything Plexora plays on this phone. Music cast to another player isn't changed. Hold a preset of your own to delete it.", size = 13f, color = Colors.text2)
        }
    }
    if (naming) NameDialog("Save as a preset", "", "Save", { naming = false }) { name ->
        set(eq.copy(on = true, mine = eq.mine.filterNot { it.name.equals(name.trim(), true) } + EqPreset(name.trim(), eq.bands)))
        model.say("Saved the preset \"${name.trim()}\".")
    }
    held?.let { p ->
        Menu(p.name, "", listOf(MenuItem(Icons.Trash, "Delete this preset") {
            set(eq.copy(mine = eq.mine - p))
            model.say("Deleted the preset \"${p.name}\".")
        }), { held = null })
    }
}

@Composable
private fun Card(round: Int, top: Int = 0, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.padding(top = top.dp).fillMaxWidth().clip(RoundedCornerShape(round.dp)).background(Colors.surface).padding(horizontal = 16.dp, vertical = 14.dp), content = content)

/** A switch (.tgl). */
@Composable
fun Toggle(name: String, on: Boolean, modifier: Modifier = Modifier, set: (Boolean) -> Unit) = Box(
    modifier.size(50.dp, 30.dp).clip(CircleShape).background(if (on) Colors.accent else Colors.raised).border(1.dp, if (on) Colors.accent else Colors.line2, CircleShape).toggleable(on, role = Role.Switch, onValueChange = set)
        .semantics { contentDescription = name }.padding(4.dp),
    if (on) Alignment.CenterEnd else Alignment.CenterStart,
) { Box(Modifier.size(22.dp).background(if (on) Colors.onAccent else Color(0xFFC8C8CC), CircleShape)) }

@Composable
internal fun Chip(name: String, on: Boolean, onHold: (() -> Unit)? = null, onClick: () -> Unit) = Box(
    Modifier.height(34.dp).clip(CircleShape).background(if (on) Colors.text else Color.Transparent).border(1.dp, if (on) Colors.text else Colors.line2, CircleShape)
        .combinedClickable(role = Role.RadioButton, onLongClick = onHold, onClick = onClick).semantics { selected = on }.padding(horizontal = 14.dp),
    Alignment.Center,
) { Words(name, size = 13.5f, weight = if (on) 800 else 400, color = if (on) Colors.onText else Colors.text, lines = 1) }

private fun decibels(v: Float): String {
    val sign = if (v > 0) "+" else if (v < 0) "−" else ""
    return sign + if (v % 1 == 0f) "${abs(v).toInt()}" else "%.1f".format(Locale.ROOT, abs(v))
}

/** One band's slider, upright: dragged by its knob, or anywhere on its track. */
@Composable
private fun Band(name: String, value: Float, on: Boolean, modifier: Modifier, set: (Float) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val change by rememberUpdatedState(set)
    Box(Modifier.height(24.dp).alpha(if (on) 1f else 0.4f)) { Words(decibels(value), size = 11f, weight = 700, color = Colors.accentText, lines = 1) }
    Box(
        Modifier.height(HIGH).widthIn(max = 34.dp).fillMaxWidth()
            .semantics {
                contentDescription = "$name hertz"
                stateDescription = "${decibels(value)} decibels"
                progressBarRangeInfo = ProgressBarRangeInfo(value, -EqSettings.RANGE..EqSettings.RANGE)
                setProgress { change(it.coerceIn(-EqSettings.RANGE, EqSettings.RANGE)); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    fun at(y: Float) = change((((1 - (y / size.height).coerceIn(0f, 1f)) * 2 - 1) * EqSettings.RANGE * 2).roundToInt() / 2f)
                    val down = awaitFirstDown()
                    // (the page mustn't scroll away under the finger)
                    down.consume()
                    at(down.position.y)
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        at(c.position.y)
                    }
                }
            },
        Alignment.TopCenter,
    ) {
        Box(Modifier.size(4.dp, HIGH).background(Color.White.copy(alpha = 0.1f), CircleShape))
        Box(Modifier.offset(y = HIGH * ((1 - value / EqSettings.RANGE) / 2) - 11.dp).size(22.dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape))
    }
    Words(name, Modifier.padding(top = 10.dp), 11f, color = Colors.text2, lines = 1)
}
