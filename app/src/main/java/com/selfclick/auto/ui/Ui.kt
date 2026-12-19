package com.selfclick.auto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 从系统设置页返回时刷新权限状态 */
@Composable
fun OnResumeRefresh(onResume: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

object C {
    val Bg = Color(0xFF0B0E14)
    val S1 = Color(0xFF141922)
    val S2 = Color(0xFF1C2331)
    val S3 = Color(0xFF242D3D)
    val Accent = Color(0xFF3B82F6)
    val AccentSoft = Color(0x333B82F6)
    val Green = Color(0xFF3DDC97)
    val Red = Color(0xFFEF4444)
    val Amber = Color(0xFFF59E0B)
    val T1 = Color(0xFFE8EEF8)
    val T2 = Color(0xFF93A1B5)
    val T3 = Color(0xFF5F6B7D)
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(C.S1)
            .padding(padding.dp),
        content = content
    )
}

@Composable
fun SectionTitle(text: String, trailing: String? = null, onTrailing: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = C.T2, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        if (trailing != null) {
            Text(
                trailing, color = C.Accent, fontSize = 12.5.sp,
                modifier = Modifier.clickable(enabled = onTrailing != null) { onTrailing?.invoke() }
            )
        }
    }
}

@Composable
fun Btn(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    height: Int = 44,
    onClick: () -> Unit
) {
    val bg = when {
        danger -> Color(0xFF3A1B1F)
        primary -> C.Accent
        else -> C.S2
    }
    val fg = when {
        danger -> Color(0xFFFF9C9C)
        primary -> Color.White
        else -> C.T1
    }
    Box(
        modifier
            .height(height.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) bg else C.S2.copy(alpha = 0.5f))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (enabled) fg else C.T3, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SmallBtn(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(C.S2)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { Text(text, color = C.T2, fontSize = 12.sp) }
}

@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) C.AccentSoft else C.S2)
            .border(1.dp, if (selected) C.Accent.copy(alpha = 0.8f) else Color(0x14FFFFFF), RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = if (selected) Color(0xFF93C5FD) else C.T2, fontSize = 12.5.sp)
    }
}

@Composable
fun Stepper(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    unit: String = "",
    valueText: String? = null,
    onChange: (Int) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = C.T1, fontSize = 13.5.sp)
            Text(valueText ?: "$value$unit", color = C.T3, fontSize = 11.sp)
        }
        SmallBtn("−") { onChange((value - step).coerceIn(min, max)) }
        Text(
            if (valueText != null) value.toString() else "$value",
            color = C.T1,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(56.dp)
        )
        SmallBtn("+") { onChange((value + step).coerceIn(min, max)) }
    }
}

@Composable
fun SliderRow(label: String, value: Int, range: IntRange, unit: String, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = C.T1, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
            Text("$value$unit", color = C.Accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = C.Accent,
                activeTrackColor = C.Accent,
                inactiveTrackColor = C.S3
            ),
            modifier = Modifier.height(28.dp)
        )
    }
}

@Composable
fun SwitchRow(
    title: String,
    sub: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = C.T1, fontSize = 13.5.sp)
            if (sub != null) Text(sub, color = C.T3, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = C.Accent,
                uncheckedThumbColor = C.T2,
                uncheckedTrackColor = C.S3
            )
        )
    }
}

@Composable
fun SegRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(C.S2)
            .padding(3.dp)
    ) {
        options.forEachIndexed { i, s ->
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (i == selected) C.Accent else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    s, fontSize = 12.5.sp,
                    color = if (i == selected) Color.White else C.T2,
                    fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
fun EmptyHint(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(C.S1)
            .padding(vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, color = C.T3, fontSize = 12.5.sp, textAlign = TextAlign.Center) }
}
