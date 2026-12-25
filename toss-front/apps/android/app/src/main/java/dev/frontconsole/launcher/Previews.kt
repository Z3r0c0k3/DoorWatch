package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview

@Composable
private fun PreviewLauncher(mode: Appearance, compact: Boolean) {
    FrontTheme(mode) {
        val pages = listOf("notes" to "메모", "calendar" to "일정", "home" to "홈", "pc" to "인프라 제어", "tools" to "도구")
            .mapIndexed { i, (id, name) -> PageEntity(id, name, i) }
        Column(Modifier.fillMaxSize().background(Tokens.background)) {
            Header("홈", mode, false, true, compact, {}, {}, {}, {})
            Box(Modifier.weight(1f)) {
                ConsolePage(defaultHome(), emptyList(), PcState.SYNCED, false, WidgetActions())
            }
            Navigation(pages, 2, false, compact, {}, {})
        }
    }
}

@Preview(name = "프론트2 · 라이트", widthDp = 552, heightDp = 883)
@Composable private fun LightHome() = PreviewLauncher(Appearance.LIGHT, false)

@Preview(name = "프론트2 · 다크", widthDp = 552, heightDp = 883)
@Composable private fun DarkHome() = PreviewLauncher(Appearance.DARK, false)

@Preview(name = "작은 화면", widthDp = 360, heightDp = 640)
@Preview(name = "가로 화면", widthDp = 883, heightDp = 552)
@Composable private fun CompactHome() = PreviewLauncher(Appearance.SYSTEM, true)
