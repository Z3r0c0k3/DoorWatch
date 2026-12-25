package dev.frontconsole.launcher

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: ConsoleViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val mode by model.appearance.collectAsStateWithLifecycle()
            val voiceEnabled by model.figureVoice.collectAsStateWithLifecycle()
            mode?.let {
                FrontTheme(it, this) {
                    ProvideFigureVoice(voiceEnabled) { Launcher(model, this, it) }
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) model.requestHome()
    }
}

@Composable
private fun Launcher(model: ConsoleViewModel, activity: ComponentActivity, mode: Appearance) {
    val keepScreenOn by model.keepScreenOn.collectAsStateWithLifecycle()
    LaunchedEffect(keepScreenOn) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (keepScreenOn) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }
    val hub = model.hub
    val running by hub.active.collectAsStateWithLifecycle()
    val portal by hub.portal.state.collectAsStateWithLifecycle()
    val devices by model.devices.collectAsStateWithLifecycle()
    val synced by hub.lastSync.collectAsStateWithLifecycle()
    var showTheme by rememberSaveable { mutableStateOf(false) }
    val last = synced?.takeIf { (id, _) -> devices.any { it.deviceId == id && !it.revoked } }?.second
    val fresh by produceState(false, last, running) {
        val remaining = (last ?: 0L) + 75_000L - android.os.SystemClock.elapsedRealtime()
        value = running && last != null && remaining > 0
        if (value) { delay(remaining); value = false }
    }
    val pc = when {
        !running -> PcState.STOPPED
        fresh -> PcState.SYNCED
        devices.any { !it.revoked } -> PcState.WAITING
        else -> PcState.UNPAIRED
    }
    val pages by model.pages.collectAsStateWithLifecycle()
    val widgets by model.widgets.collectAsStateWithLifecycle()
    val notes by model.notes.collectAsStateWithLifecycle()
    val homePage by model.homePage.collectAsStateWithLifecycle()
    val resumeLast by model.resumeLast.collectAsStateWithLifecycle()
    val homeRequest by model.homeRequest.collectAsStateWithLifecycle()
    val startId by produceState<String?>(null, model) { value = model.startingPage() }
    if (startId == null || pages.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Tokens.background))
        return
    }
    var edit by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showApps by remember { mutableStateOf(false) }
    var showShortcutPicker by rememberSaveable(homeRequest) { mutableStateOf(false) }
    var showWeather by rememberSaveable(homeRequest) { mutableStateOf(false) }
    var scheduleDialog by rememberSaveable(homeRequest) { mutableStateOf("") }
    val schedule = rememberSchedule()
    var showFigure by rememberSaveable(homeRequest) { mutableStateOf(false) }
    var showStudio by rememberSaveable(homeRequest) { mutableStateOf(false) }
    val figure by model.figure.collectAsStateWithLifecycle()
    LaunchedEffect(figure.kind) { if (!figure.kind.interactive) showStudio = false }
    var showHub by remember { mutableStateOf(false) }
    var showLab by rememberSaveable(homeRequest) { mutableStateOf(false) }
    val doorWatch = rememberDoorWatch()
    var showDoorWatch by rememberSaveable(homeRequest) { mutableStateOf(false) }
    var panel by rememberSaveable(homeRequest) { mutableStateOf("") }
    var noteDraft by remember { mutableStateOf<NoteEntity?>(null) }
    var newNoteKind by remember { mutableStateOf("") }
    var composingNote by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.id == startId }.coerceAtLeast(0),
        pageCount = { pages.size })
    val voice = LocalFigureVoice.current
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(pager.currentPage, showStudio, showFigure, showLab, homeRequest, edit, focused) {
        voice.stop()
    }
    LaunchedEffect(homeRequest) {
        if (homeRequest > 0 && !resumeLast && pages.isNotEmpty())
            pager.animateScrollToPage(pages.indexOfFirst { it.id == homePage }.coerceAtLeast(0))
    }
    LaunchedEffect(pager.settledPage) {
        pages.getOrNull(pager.settledPage)?.let { model.setLastPage(it.id) }
    }
    val configuration = LocalConfiguration.current
    val compact = configuration.screenWidthDp < 440 || configuration.screenHeightDp < 720
    val actions = remember(homeRequest) {
        WidgetActions(
            enterEdit = { edit = true },
            editNote = { noteDraft = it; composingNote = true },
            addNote = { kind -> noteDraft = null; newNoteKind = kind; composingNote = true },
            apps = { showApps = true },
            weather = { showWeather = true },
            schedule = { kind ->
                val target = model.pages.value.indexOfFirst { it.id == "calendar" }
                if (kind == "next" && target >= 0) {
                    schedule.selectNext()
                    scope.launch { pager.animateScrollToPage(target) }
                } else scheduleDialog = kind
            },
            figure = { showFigure = true },
            studio = { showStudio = true },
            hub = { showHub = true },
            infrastructure = { kind ->
                when (kind) {
                    "sync" -> showHub = true
                    "homelab" -> showLab = true
                    "doorwatch" -> showDoorWatch = true
                    "nethunter", "nethunter_terminal" -> launchNetHunter(activity, kind == "nethunter_terminal")
                    "pc_controls", "clipboard" -> panel = kind
                }
            },
            save = model::putWidget, remove = model::removeWidget
        )
    }
    BackHandler(enabled = edit) { edit = false }
    if (showLab) {
        HomeLab(onExit = { showLab = false })
    } else if (showStudio && figure.kind.interactive) {
        FigureStudio(figure, onBack = { showStudio = false }, onSettings = actions.figure)
    } else Column(Modifier.fillMaxSize().background(if (edit) Tokens.background else Tokens.card)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        .background(Tokens.background).safeDrawingPadding()) {
        Header(pages.getOrNull(pager.currentPage)?.title ?: "", mode, edit, running, compact,
            onPages = { showPages = true }, onHub = actions.hub,
            onTheme = { showTheme = true }, onEdit = { edit = !edit }, updates = model.updates)
        if (pages.isNotEmpty()) {
            HorizontalPager(state = pager, userScrollEnabled = !edit, key = { pages[it].id },
                modifier = Modifier.weight(1f)) { index ->
                val page = pages[index]
                CompositionLocalProvider(LocalFigure provides figure, LocalSchedule provides schedule,
                    LocalPortal provides hub.portal, LocalDoorWatch provides doorWatch) {
                    ConsolePage(widgets.filter { it.pageId == page.id }, notes, pc, edit, actions)
                }
            }
            Navigation(pages, pager.currentPage, edit, compact,
                onPage = { scope.launch { pager.animateScrollToPage(it) } }, onAdd = { showAdd = true })
        }
    }
    if (showDoorWatch) DoorWatchDialog(doorWatch) { showDoorWatch = false }
    DoorWatchAlerts(doorWatch)
    if (showTheme) ThemeDialog(mode, model::setAppearance, keepScreenOn, model::setKeepScreenOn) { showTheme = false }
    if (showFigure) FigureDialog(figure, model.repo) { showFigure = false }
    if (composingNote) NoteDialog(noteDraft, newNoteKind, onDismiss = { composingNote = false },
        onSave = { body, pin, check -> model.saveNote(noteDraft, body, pin, check); composingNote = false },
        onDelete = { noteDraft?.let(model::deleteNote); composingNote = false })
    if (showWeather) WeatherDialog(onDismiss = { showWeather = false })
    if (scheduleDialog.isNotEmpty()) ScheduleDialog(schedule, scheduleDialog,
        onPage = { scheduleDialog = it }, onDismiss = { scheduleDialog = "" })
    if (showApps) InstalledAppsDialog(onDismiss = { showApps = false },
        onPickShortcut = if (pages.getOrNull(pager.currentPage)?.id == "tools") ({
            showApps = false
            showShortcutPicker = true
        }) else null)
    if (showShortcutPicker) AppShortcutPicker(widgets.filter { it.pageId == "tools" },
        onDismiss = { showShortcutPicker = false },
        onAdd = { model.putWidget(it); showShortcutPicker = false })
    if (panel.isNotEmpty()) PortalDialog(panel, hub.portal, portal, running,
        openHub = { panel = ""; showHub = true }, onDismiss = { panel = "" })
    if (showHub) HubDialog(hub, model.devices, onDismiss = { showHub = false }, onRevoke = { id ->
        scope.launch {
            model.repo.dao.revokeDevice(id)
            hub.forgetDevice(id)
        }
    })
    if (showPages) PageDialog(pages, homePage, resumeLast,
        onDismiss = { showPages = false }, onAdd = model::addPage, onMove = model::movePage,
        onRemove = model::removePage, onHome = model::setHomePage, onResume = model::setResumeLast)
    if (showAdd) {
        val page = pages.getOrNull(pager.currentPage)
        if (page != null) AddWidgetDialog(page, widgets.filter { it.pageId == page.id },
            onDismiss = { showAdd = false }, onAdd = { model.putWidget(it); showAdd = false })
    }
}

private fun overlaps(a: WidgetEntity, b: WidgetEntity): Boolean =
    a.col < b.col + b.width && a.col + a.width > b.col && a.row < b.row + b.height && a.row + a.height > b.row

internal fun fits(widget: WidgetEntity, all: List<WidgetEntity>, columns: Int, rows: Int): Boolean =
    widget.col >= 0 && widget.row >= 0 && widget.col + widget.width <= columns && widget.row + widget.height <= rows &&
        all.none { it.id != widget.id && overlaps(it, widget) }
