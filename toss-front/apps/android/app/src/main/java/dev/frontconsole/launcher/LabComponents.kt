package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

internal val LocalLabBusy = staticCompositionLocalOf { mutableStateOf(false) }

@Composable
internal fun LabBusy(busy: Boolean) {
    val flag = LocalLabBusy.current
    DisposableEffect(flag, busy) {
        if (busy) flag.value = true
        onDispose { if (busy) flag.value = false }
    }
}

@Composable
internal fun labForeground(): Boolean {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    return state.isAtLeast(Lifecycle.State.RESUMED)
}

@Composable
internal fun LabCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(Tokens.card, RoundedCornerShape(22.dp)).padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
}

@Composable
internal fun LabTitle(text: String) {
    Text(text, color = Tokens.text, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun LabHint(text: String) {
    Text(text, fontSize = 14.sp, lineHeight = 21.sp, color = Tokens.subdued)
}

@Composable
internal fun LabMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Tokens.subdued, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        Text(value, color = Tokens.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1.6f, fill = false))
    }
}

@Composable
internal fun LabError(text: String, retry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().background(Tokens.danger.copy(alpha = .08f), RoundedCornerShape(15.dp))
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(text, color = Tokens.danger, fontSize = 14.sp, lineHeight = 21.sp)
        if (retry != null) TextButton(retry, contentPadding = PaddingValues(horizontal = 2.dp)) {
            Text("다시 시도", color = Tokens.accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun LabButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                       primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    val bg = when {
        danger -> Tokens.danger.copy(alpha = .12f)
        primary -> Tokens.primary
        else -> Tokens.tint
    }
    val fg = when {
        danger -> Tokens.danger
        primary -> Color.White
        else -> Tokens.accent
    }
    Button(onClick, modifier.heightIn(min = 46.dp), enabled = enabled, shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
    }
}

@Composable
internal fun LabField(value: String, onValueChange: (String) -> Unit, label: String,
                      modifier: Modifier = Modifier, number: Boolean = false) {
    LabTextInput(value, onValueChange, label, modifier,
        type = if (number) KeyboardType.Number else KeyboardType.Text)
}

@Composable
internal fun LabTextInput(value: String, onValueChange: (String) -> Unit, label: String,
                          modifier: Modifier = Modifier, type: KeyboardType = KeyboardType.Text,
                          enabled: Boolean = true) {
    OutlinedTextField(value, onValueChange, modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(label, fontSize = 14.sp) }, singleLine = true, shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Tokens.accent, unfocusedBorderColor = Tokens.line,
            focusedLabelColor = Tokens.accent, unfocusedLabelColor = Tokens.subdued,
            focusedTextColor = Tokens.text, unfocusedTextColor = Tokens.text))
}
