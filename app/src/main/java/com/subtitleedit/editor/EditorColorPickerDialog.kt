package com.subtitleedit.editor

import android.app.Activity
import android.graphics.Color
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.EditorWindowButtons
import com.subtitleedit.util.SubtitleColorOps
import kotlin.math.roundToInt

/** Compose owns the form and its validation. The drawing controls retain their gestures and keyboard handling. */
internal class EditorColorPickerDialog(private val activity: Activity) {
    fun show(initialColor: Int, recentColors: List<Int>, onConfirm: (Int) -> Unit) =
        activity.documentDialog { dialog ->
            val state = remember { ColorInput(initialColor) }
            EditorWindow("选择颜色", dialog::dismiss, 640.dp, actions = {
                EditorWindowButtons(dialog::dismiss, {
                    dialog.dismiss()
                    onConfirm(state.color)
                }, state.valid)
            }) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val wide = maxWidth >= 500.dp
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (wide) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Wheel(state, Modifier.width(224.dp))
                                Channels(state, Modifier.weight(1f))
                            }
                        } else {
                            Wheel(state, Modifier.fillMaxWidth())
                            Channels(state, Modifier.fillMaxWidth())
                        }
                        val columns = if (wide) 8 else 4
                        recentColors.take(8).chunked(columns).forEach { colors ->
                            Row {
                                colors.forEach { argb ->
                                    ColorSample(argb, "#${SubtitleColorOps.toArgbHex(argb)}",
                                        Modifier.weight(1f).height(48.dp).clickable(role = Role.Button) { state.select(argb) })
                                }
                                repeat(columns - colors.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }

    @Composable
    private fun Wheel(state: ColorInput, modifier: Modifier) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            AndroidView(
                factory = { ColorWheelView(it).apply { onColorSelected = state::wheel } },
                modifier = Modifier.size(184.dp),
                update = { it.setHsv(state.hue, state.saturation, state.brightness) }
            )
            ColorSample(state.color, "当前颜色", Modifier.fillMaxWidth().height(40.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("V", Modifier.width(24.dp))
                AndroidView(
                    factory = { ColorGradientSliderView(it).apply {
                        contentDescription = "明度"
                        onValueChanged = state::value
                    } },
                    modifier = Modifier.weight(1f).height(48.dp),
                    update = {
                        it.setGradient(Color.BLACK, state.hsv(1f), state.brightness, state.hsv(state.brightness))
                    }
                )
            }
        }
    }

    @Composable
    private fun Channels(state: ColorInput, modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("R", "G", "B", "A").forEachIndexed { index, label ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.width(24.dp))
                    AndroidView(
                        factory = { ColorGradientSliderView(it).apply {
                            contentDescription = label
                            onValueChanged = { fraction -> state.select(state.withChannel(index, (fraction * 255).roundToInt())) }
                        } },
                        modifier = Modifier.weight(1f).height(48.dp),
                        update = {
                            it.setGradient(state.withChannel(index, 0), state.withChannel(index, 255),
                                state.channel(index) / 255f, state.color)
                        }
                    )
                    val input = state.inputs[index]
                    OutlinedTextField(
                        input, { state.edit(index, it) },
                        Modifier.width(88.dp).semantics { contentDescription = "$label 数值" },
                        singleLine = true, isError = input.toIntOrNull()?.let { it in 0..255 } != true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            }
            OutlinedTextField(
                state.hex, state::editHex, Modifier.fillMaxWidth(),
                label = { Text("HEX") }, isError = SubtitleColorOps.parseArgb(state.hex) == null,
                singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
            )
        }
    }

    private class ColorInput(initial: Int) {
        var color by mutableIntStateOf(initial)
            private set
        var hue by mutableFloatStateOf(0f)
        var saturation by mutableFloatStateOf(0f)
        var brightness by mutableFloatStateOf(1f)
        var hex by mutableStateOf("")
        val inputs = mutableStateListOf("", "", "", "")
        val valid get() = inputs.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true } &&
            SubtitleColorOps.parseArgb(hex) != null

        init { select(initial) }

        private fun shift(index: Int) = (2 - index + 4) % 4 * 8
        fun channel(index: Int) = color ushr shift(index) and 255
        fun withChannel(index: Int, value: Int): Int {
            val bit = shift(index)
            return (color and (255 shl bit).inv()) or (value.coerceIn(0, 255) shl bit)
        }

        fun edit(index: Int, input: String) {
            if (input.length > 3 || !input.all(Char::isDigit)) return
            inputs[index] = input
            val channel = input.toIntOrNull()?.takeIf { it in 0..255 } ?: return
            select(withChannel(index, channel), index)
        }

        fun editHex(input: String) {
            if (input.length > 9) return
            hex = input
            SubtitleColorOps.parseArgb(input)?.let { select(it, preserveHex = true) }
        }

        fun hsv(value: Float) = Color.HSVToColor(floatArrayOf(hue, saturation, value))

        fun wheel(h: Float, s: Float) {
            hue = h
            saturation = s
            value(brightness.takeIf { it > 0f } ?: 1f)
        }

        fun value(v: Float) {
            brightness = v
            select(Color.HSVToColor(Color.alpha(color), floatArrayOf(hue, saturation, v)), derive = false)
        }

        fun select(argb: Int, preserve: Int = -1, preserveHex: Boolean = false, derive: Boolean = true) {
            color = argb
            if (derive) {
                val hsv = FloatArray(3)
                Color.colorToHSV(argb, hsv)
                // Keep the wheel position while dimming a colour to black.
                if (hsv[2] > 0f && hsv[1] > 0f) hue = hsv[0]
                if (hsv[2] > 0f) saturation = hsv[1]
                brightness = hsv[2]
            }
            for (index in inputs.indices) if (index != preserve) inputs[index] = channel(index).toString()
            if (!preserveHex) hex = "#${SubtitleColorOps.toArgbHex(color)}"
        }
    }
}

@Composable
internal fun ColorSample(argb: Int, label: String, modifier: Modifier) {
    AndroidView(
        factory = { ColorPreviewView(it) },
        modifier = modifier.semantics { contentDescription = label },
        update = { it.color = argb }
    )
}
