package com.dsh.watchreader

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(state: AppState, onBack: () -> Unit, onBackup: () -> Unit) {
    val activity = LocalContext.current as? Activity
    var themeDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 14.u, end = 14.u, top = 38.u, bottom = 26.u),
        verticalArrangement = Arrangement.spacedBy(4.u),
    ) {
        item("top") {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "设置",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "返回",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.u, vertical = 4.u),
                )
            }
        }

        item("appearanceSection") { section("外观") }
        item("theme") {
            valueRow("主题", THEME_NAMES[state.theme.coerceIn(0, THEME_NAMES.size - 1)]) { themeDialog = true }
        }
        item("fontSize") {
            sliderRow("字号", "${state.fontSize}", state.fontSize.toFloat(), 10f..32f) {
                state.updateFontSize(it.roundToInt())
            }
        }
        item("lineSpacing") {
            sliderRow("行距", "${state.lineSpacing}%", state.lineSpacing.toFloat(), 110f..240f) {
                state.updateLineSpacing(it.roundToInt())
            }
        }
        item("font") {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.u)) {
                Text("字体", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.u))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val labels = listOf("系统", "黑体", "宋体")
                    labels.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = state.fontFace == index,
                            onClick = { state.updateFontFace(index) },
                            shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }
        item("uiScale") {
            sliderRow("界面缩放", "${state.dpi}", state.dpi.toFloat(), Prefs.DPI_MIN.toFloat()..Prefs.DPI_MAX.toFloat()) {
                state.updateDpi(it.roundToInt())
            }
        }

        item("readingSection") { section("阅读") }
        item("tapPage") { switchRow("点按翻页", state.tapToPage) { state.updateTapToPage(it) } }
        item("cleanText") { switchRow("净化排版", state.cleanText) { state.updateCleanText(it) } }
        item("autoSpeed") {
            sliderRow("自动滚屏", "${state.autoSpeed} px/s", state.autoSpeed.toFloat(), 20f..400f) {
                state.updateAutoSpeed(it.roundToInt())
            }
        }
        item("crown") {
            sliderRow("表冠灵敏度", "${state.crownSensitivity}%", state.crownSensitivity.toFloat(), 10f..200f) {
                state.updateCrownSensitivity(it.roundToInt())
            }
        }
        item("crownReverse") { switchRow("表冠反向", state.crownReversed) { state.updateCrownReversed(it) } }
        item("touch") {
            sliderRow("触摸灵敏度", "${state.touchSensitivity}%", state.touchSensitivity.toFloat(), 50f..200f) {
                state.updateTouchSensitivity(it.roundToInt())
            }
        }

        item("displaySection") { section("显示与反馈") }
        item("brightness") {
            sliderRow(
                label = "亮度",
                value = if (state.brightness < 0) "跟随系统" else "${state.brightness}%",
                current = (if (state.brightness < 0) 0 else state.brightness).toFloat(),
                range = 0f..100f,
            ) {
                state.updateBrightness(it.roundToInt())
                activity?.window?.let(state::applyBrightness)
            }
        }
        item("haptics") { switchRow("震动反馈", state.haptics) { state.updateHaptics(it) } }
        item("hapticStrength") {
            sliderRow("震动强度", "${state.hapticStrength}%", state.hapticStrength.toFloat(), 10f..100f) {
                state.updateHapticStrength(it.roundToInt())
            }
        }

        item("aboutSection") { section("关于") }
        item("backup") {
            valueRow("阅读时长备份", "导出 / 恢复", onBackup)
        }
        item("version") {
            Text(
                text = "Summer Read 9.0 · Compose M3E",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.u, bottom = 8.u),
            )
        }
    }

    if (themeDialog) {
        AlertDialog(
            onDismissRequest = { themeDialog = false },
            title = { Text("主题") },
            text = {
                Column {
                    THEME_NAMES.forEachIndexed { index, name ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.u),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = state.theme == index,
                                onClick = {
                                    state.updateTheme(index)
                                    themeDialog = false
                                },
                            )
                            Text(name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { themeDialog = false }) { Text("完成") }
            },
        )
    }
}

@Composable
private fun section(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 10.u, bottom = 2.u),
    )
}

@Composable
private fun valueRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(vertical = 6.u, horizontal = 2.u),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.u),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun sliderRow(
    label: String,
    value: String,
    current: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.u)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = current.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
        )
    }
}
