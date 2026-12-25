package dev.frontconsole.launcher

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

internal class ShortcutPlacement(existing: List<WidgetEntity>) {
    private val tools = existing.filter { it.pageId == "tools" }
    private val occupied = tools.filter { it.kind == "shortcut" }.mapNotNull { it.refId }.toSet()
    private val slot = run {
        val tile = WidgetEntity(pageId = "tools", kind = "shortcut", col = 0, row = 0, width = 1, height = 1)
        (0 until 20).asSequence().map { tile.copy(col = it % 4, row = it / 4) }
            .firstOrNull { fits(it, tools, 4, 5) }
    }

    val full get() = slot == null
    fun forComponent(refId: String): WidgetEntity? =
        if (refId.isBlank() || refId in occupied) null else slot?.copy(refId = refId)
}

private val ResolveInfo.component get() = ComponentName(activityInfo.packageName, activityInfo.name)
private data class InstalledApp(val refId: String, val label: String, val info: ResolveInfo)

@Suppress("DEPRECATION")
private fun Context.launchers(targetPackage: String? = null): List<ResolveInfo> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(targetPackage)
    return packageManager.queryIntentActivities(intent, 0).filter {
        val info = it.activityInfo
        val permission = info.permission
        info.exported && info.packageName != packageName &&
            (permission == null || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
    }
}

private fun Context.describe(info: ResolveInfo): InstalledApp {
    val label = runCatching { info.loadLabel(packageManager).toString().trim() }.getOrNull()
    return InstalledApp(info.component.flattenToString(), label.orEmpty().ifBlank { info.activityInfo.packageName }, info)
}

// Re-query the launchable components on every launch. A stored activity can
// become private, be removed, or share its package with a different launcher.
private fun Context.resolveShortcut(refId: String?): ResolveInfo? {
    val component = refId?.let { ComponentName.unflattenFromString(it) } ?: return null
    return launchers(component.packageName).firstOrNull { it.component == component }
}

internal fun launchNetHunter(context: Context, terminal: Boolean) {
    val pkg = if (terminal) "com.offsec.nhterm" else "com.offsec.nethunter"
    val entry = runCatching { context.launchers(pkg).firstOrNull()?.component }.getOrNull()
    launchShortcut(context, entry?.flattenToString())
}

internal fun launchShortcut(context: Context, refId: String?) {
    val opened = runCatching {
        val app = context.resolveShortcut(refId) ?: return@runCatching false
        context.startActivity(Intent.makeMainActivity(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        true
    }.getOrDefault(false)
    if (!opened) Toast.makeText(context, "앱을 열 수 없어요. 설치 상태를 확인해 주세요.", Toast.LENGTH_SHORT).show()
}

// The launcher can stay in the foreground while an app is installed or removed.
@Composable
private fun packageRevision(packageName: String? = null): Int {
    val context = LocalContext.current
    var revision by remember(context, packageName) { mutableIntStateOf(0) }
    DisposableEffect(context, packageName) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val observer = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (packageName == null || intent.data?.schemeSpecificPart == packageName) revision++
            }
        }
        ContextCompat.registerReceiver(context, observer, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(observer) }
    }
    return revision
}

@Composable
private fun AppIcon(app: InstalledApp, size: Dp) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, app) {
        value = withContext(Dispatchers.IO) {
            runCatching { app.info.loadIcon(context.packageManager).toBitmap(144, 144).asImageBitmap() }.getOrNull()
        }
    }
    val image = icon
    if (image != null) Image(image, contentDescription = null, modifier = Modifier.size(size))
    else Pictogram("apps", Modifier.size(size))
}

@Composable
internal fun AppShortcutTile(refId: String?) {
    val context = LocalContext.current
    val revision = packageRevision(refId?.substringBefore('/'))
    var loaded by remember(context, refId) { mutableStateOf(false) }
    val resolved by produceState<InstalledApp?>(null, context, refId, revision) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.resolveShortcut(refId)?.let { context.describe(it) } }.getOrNull()
        }
        loaded = true
    }
    val app = resolved
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = maxHeight < 92.dp
        val font = if (compact) 12 else 14
        val size = minOf(maxHeight * .48f, maxWidth * .54f, 58.dp)
        Column(Modifier.padding(horizontal = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (app != null) AppIcon(app, size) else Pictogram("apps", Modifier.size(size))
            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
            Text(app?.label ?: if (loaded) "앱 없음" else "", color = if (app == null) Tokens.subdued else Tokens.text,
                fontWeight = FontWeight.SemiBold, fontSize = font.sp, lineHeight = (font + 4).sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun InstalledAppsDialog(onDismiss: () -> Unit, onPickShortcut: (() -> Unit)? = null) {
    AppListDialog(onDismiss, onPickShortcut)
}

@Composable
internal fun AppShortcutPicker(existing: List<WidgetEntity>, onDismiss: () -> Unit, onAdd: (WidgetEntity) -> Unit) {
    val placement = remember(existing) { ShortcutPlacement(existing) }
    var picked by remember(existing) { mutableStateOf<WidgetEntity?>(null) }
    val target = picked
    if (target != null) {
        ConsoleDialog("바로가기 위치", { picked = null }, "추가", placeWidget(target, existing) != null,
            onConfirm = { onAdd(target) }) {
            item { WidgetPositionPicker(target, existing) { picked = it } }
        }
    } else if (placement.full) {
        ConsoleDialog("앱 바로가기 추가", onDismiss) {
            item { Text("도구 탭에 빈칸이 없어요. 위젯 크기를 줄이거나 하나를 삭제해 주세요.", color = Tokens.subdued) }
        }
    } else AppListDialog(onDismiss, placement = placement, onAdd = { picked = it })
}

@Composable
private fun AppListDialog(onDismiss: () -> Unit, onPickShortcut: (() -> Unit)? = null,
                          placement: ShortcutPlacement? = null, onAdd: ((WidgetEntity) -> Unit)? = null) {
    val context = LocalContext.current
    val revision = packageRevision()
    val apps by produceState<List<InstalledApp>?>(null, context, revision) {
        value = withContext(Dispatchers.IO) {
            val order = Collator.getInstance()
            runCatching {
                context.launchers().map { context.describe(it) }.distinctBy { it.refId }
                    .sortedWith(compareBy(order) { app: InstalledApp -> app.label }.thenBy { it.refId })
            }.getOrDefault(emptyList())
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = apps?.filter { it.label.contains(query.trim(), ignoreCase = true) }
    ConsoleDialog(if (placement == null) "설치 앱" else "앱 바로가기 추가", onDismiss) {
        if (onPickShortcut != null) item {
            FilledTonalButton(onClick = onPickShortcut, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(15.dp), colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Tokens.tint, contentColor = Tokens.accent)) {
                Text("도구에 앱 바로가기 추가  ·  1×1", fontWeight = FontWeight.SemiBold)
            }
        }
        if (placement != null) item {
            Text("앱을 고르면 도구 탭에 1×1 크기로 추가돼요.", color = Tokens.subdued, fontSize = 15.sp)
        }
        item { Input(query, "앱 검색", Modifier.fillMaxWidth().padding(vertical = 8.dp)) { query = it } }
        if (shown.isNullOrEmpty()) item {
            Text(when {
                shown == null -> "앱을 불러오고 있어요"
                query.isBlank() -> "실행할 수 있는 앱이 없어요"
                else -> "검색 결과가 없어요"
            }, Modifier.padding(vertical = 18.dp), color = Tokens.subdued)
        }
        items(shown.orEmpty(), key = { it.refId }) { app ->
            val tile = placement?.forComponent(app.refId)
            val added = placement != null && tile == null
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(15.dp))
                .clickable(enabled = !added, onClickLabel = if (placement == null) "실행" else "바로가기 추가") {
                    if (tile != null) onAdd?.invoke(tile)
                    else {
                        launchShortcut(context, app.refId)
                        onDismiss()
                    }
                }.padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app, 36.dp)
                Text(app.label, Modifier.weight(1f).padding(horizontal = 14.dp), color = Tokens.text,
                    fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (placement != null) Text(if (added) "추가됨" else "추가",
                    color = if (added) Tokens.subdued else Tokens.accent,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
