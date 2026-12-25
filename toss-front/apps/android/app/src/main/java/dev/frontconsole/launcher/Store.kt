package dev.frontconsole.launcher

import android.content.Context
import androidx.room.*
import androidx.room.withTransaction
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import java.util.UUID
import org.json.JSONObject

@Entity(tableName = "pages")
data class PageEntity(@PrimaryKey val id: String, val title: String, val position: Int)

@Entity(tableName = "widgets")
data class WidgetEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val pageId: String,
    val kind: String,
    val col: Int,
    val row: Int,
    val width: Int,
    val height: Int,
    val refId: String? = null
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val body: String,
    val pinned: Boolean = false,
    val checklist: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    val revision: Long = 1,
    val changeId: String = UUID.randomUUID().toString(),
    val deleted: Boolean = false,
    val conflictOf: String? = null
)

@Entity(tableName = "hub_events")
data class HubEventEntity(@PrimaryKey(autoGenerate = true) val sequence: Long = 0, val noteJson: String)

@Entity(tableName = "applied_changes")
data class AppliedChangeEntity(@PrimaryKey val changeId: String)

@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(@PrimaryKey val deviceId: String, val tokenHash: String, val revoked: Boolean = false)

@Dao interface ConsoleDao {
    @Query("SELECT * FROM pages ORDER BY position") fun pages(): Flow<List<PageEntity>>
    @Query("SELECT * FROM widgets") fun widgets(): Flow<List<WidgetEntity>>
    @Query("SELECT * FROM widgets") suspend fun allWidgets(): List<WidgetEntity>
    @Query("UPDATE pages SET title = '인프라 제어' WHERE id = 'pc'") suspend fun renameInfrastructure()
    @Query("SELECT * FROM widgets WHERE pageId = 'home'") suspend fun homeWidgets(): List<WidgetEntity>
    @Query("SELECT * FROM widgets WHERE pageId = :id") suspend fun pageWidgets(id: String): List<WidgetEntity>
    @Query("SELECT EXISTS(SELECT 1 FROM pages WHERE id = :id)") suspend fun hasPage(id: String): Boolean
    @Query("SELECT * FROM notes WHERE deleted = 0 ORDER BY pinned DESC, updatedAt DESC") fun notes(): Flow<List<NoteEntity>>
    @Query("SELECT COUNT(*) FROM pages") suspend fun pageCount(): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putPage(page: PageEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putWidget(widget: WidgetEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putNote(note: NoteEntity)
    @Query("DELETE FROM widgets WHERE id = :id") suspend fun removeWidget(id: String)
    @Query("DELETE FROM pages WHERE id = :id") suspend fun removePage(id: String)
    @Query("DELETE FROM widgets WHERE pageId = :pageId") suspend fun removePageWidgets(pageId: String)
    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1") suspend fun note(id: String): NoteEntity?
    @Insert suspend fun addEvent(event: HubEventEntity)
    @Query("SELECT * FROM hub_events WHERE sequence > :after ORDER BY sequence LIMIT 200") suspend fun eventsAfter(after: Long): List<HubEventEntity>
    @Query("SELECT EXISTS(SELECT 1 FROM applied_changes WHERE changeId = :id)") suspend fun seenChange(id: String): Boolean
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun markChange(change: AppliedChangeEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDevice(device: PairedDeviceEntity)
    @Query("SELECT * FROM paired_devices WHERE deviceId = :id LIMIT 1") suspend fun device(id: String): PairedDeviceEntity?
    @Query("SELECT * FROM paired_devices ORDER BY deviceId") fun devices(): Flow<List<PairedDeviceEntity>>
    @Query("UPDATE paired_devices SET revoked = 1 WHERE deviceId = :id") suspend fun revokeDevice(id: String)
}

@Database(entities = [PageEntity::class, WidgetEntity::class, NoteEntity::class,
    HubEventEntity::class, AppliedChangeEntity::class, PairedDeviceEntity::class], version = 1, exportSchema = true)
abstract class ConsoleDatabase : RoomDatabase() { abstract fun dao(): ConsoleDao }

fun NoteEntity.toProtocolJson(): JSONObject = JSONObject().apply {
    put("id", id); put("body", body); put("pinned", pinned); put("checklist", checklist)
    put("revision", revision); put("change_id", changeId); put("deleted", deleted)
    put("conflict_of", conflictOf ?: JSONObject.NULL)
}

val Context.consoleSettings by preferencesDataStore(name = "console_settings")
object SettingsKeys {
    val appearance = stringPreferencesKey("appearance")
    val keepScreenOn = booleanPreferencesKey("keep_screen_on")
    val figure = stringPreferencesKey("figure")
    val fullBody = booleanPreferencesKey("figure_full_body")
    val figureVoice = booleanPreferencesKey("figure_voice_enabled")
    val customModel = stringPreferencesKey("custom_model")
    val homePresetUpdated = booleanPreferencesKey("home_preset_updated")
    val tasksMoved = booleanPreferencesKey("tasks_moved")
    val portalLayout = booleanPreferencesKey("portal_layout_v1")
    val doorWatchWidget = booleanPreferencesKey("doorwatch_widget_v1")
    val homePage = stringPreferencesKey("home_page")
    val resumeLast = booleanPreferencesKey("resume_last")
    val lastPage = stringPreferencesKey("last_page")
}

class ConsoleRepository(context: Context) {
    val database = Room.databaseBuilder(context, ConsoleDatabase::class.java, "front-console.db").build()
    val dao = database.dao()
    private val settings = context.consoleSettings
    internal val keepScreenOn = settings.data.map { it[SettingsKeys.keepScreenOn] ?: true }
    internal suspend fun setKeepScreenOn(enabled: Boolean) {
        settings.edit { it[SettingsKeys.keepScreenOn] = enabled }
    }
    internal val figure = settings.data.map { prefs ->
        FigureModel(Figure.entries.find { it.name == prefs[SettingsKeys.figure] } ?: Figure.ELLEN,
            prefs[SettingsKeys.customModel], fullBody = prefs[SettingsKeys.fullBody] ?: false)
    }
    internal val figureVoice = settings.data.map { it[SettingsKeys.figureVoice] ?: true }
    internal suspend fun setFigure(model: FigureModel, voiceEnabled: Boolean) {
        settings.edit {
            it[SettingsKeys.figureVoice] = voiceEnabled
            it[SettingsKeys.figure] = model.kind.name
            it[SettingsKeys.fullBody] = model.fullBody
            model.customId?.let { id -> it[SettingsKeys.customModel] = id }
        }
    }
    internal val appearance = settings.data.map { prefs ->
        Appearance.entries.firstOrNull { it.name == prefs[SettingsKeys.appearance] } ?: Appearance.SYSTEM
    }
    internal suspend fun setAppearance(value: Appearance) {
        settings.edit { it[SettingsKeys.appearance] = value.name }
    }
    val homePage = settings.data.map { it[SettingsKeys.homePage] ?: "home" }
    val resumeLast = settings.data.map { it[SettingsKeys.resumeLast] ?: false }
    val lastPage = settings.data.map { it[SettingsKeys.lastPage] ?: "home" }
    suspend fun setHomePage(id: String) = settings.edit { it[SettingsKeys.homePage] = id }.let { Unit }
    suspend fun setResumeLast(value: Boolean) = settings.edit { it[SettingsKeys.resumeLast] = value }.let { Unit }
    suspend fun setLastPage(id: String) = settings.edit { it[SettingsKeys.lastPage] = id }.let { Unit }
    suspend fun startingPage(): String {
        val prefs = settings.data.first()
        return if (prefs[SettingsKeys.resumeLast] == true) prefs[SettingsKeys.lastPage] ?: "home"
        else prefs[SettingsKeys.homePage] ?: "home"
    }
    suspend fun saveLocal(note: NoteEntity) = database.withTransaction {
        dao.putNote(note)
        dao.addEvent(HubEventEntity(noteJson = note.toProtocolJson().toString()))
        dao.markChange(AppliedChangeEntity(note.changeId))
    }

    internal suspend fun place(widget: WidgetEntity): Boolean = database.withTransaction {
        if (!dao.hasPage(widget.pageId)) return@withTransaction false
        // Recheck against the live layout. A second quick edit may have changed
        // the available space since the user saw the preview.
        val current = dao.pageWidgets(widget.pageId)
        val planned = placeWidget(widget, current) ?: return@withTransaction false
        planned.filterNot { it in current }.forEach { dao.putWidget(it) }
        true
    }

    suspend fun seed() {
        val prefs = settings.data.first()
        val upgrade = prefs[SettingsKeys.homePresetUpdated] != true
        val moveTasks = prefs[SettingsKeys.tasksMoved] != true
        val migratePortal = prefs[SettingsKeys.portalLayout] != true
        val addDoorWatch = prefs[SettingsKeys.doorWatchWidget] != true
        database.withTransaction {
            if (dao.pageCount() == 0) {
                seedPages()
            } else if (migratePortal) {
                dao.renameInfrastructure()
                val old = dao.allWidgets()
                val migrated = portalWidgets(old, dao.hasPage("pc"), dao.hasPage("tools"))
                val ids = migrated.mapTo(mutableSetOf()) { it.id }
                old.filterNot { it.id in ids }.forEach { dao.removeWidget(it.id) }
                migrated.filterNot { it in old }.forEach { dao.putWidget(it) }
            }
            if (addDoorWatch && dao.hasPage("pc")) {
                doorWatchSlot(dao.pageWidgets("pc"))?.let { dao.putWidget(it) }
            }
            if (moveTasks && dao.hasPage("calendar")) {
                val oldCards = dao.pageWidgets("notes").filter { it.kind == "checklist" }
                val calendar = dao.pageWidgets("calendar")
                val moved = if (calendar.none { it.kind == "checklist" })
                    oldCards.firstOrNull()?.let { taskPlacement(it, calendar) } else null
                moved?.let { dao.putWidget(it) }
                // This replaces a view only. Existing notes, revisions and sync events survive.
                oldCards.filter { it.id != moved?.id }.forEach { dao.removeWidget(it.id) }
            }
            if (upgrade) {
                // Only extend an untouched home preset. A removed shortcut must stay removed.
                val home = dao.homeWidgets()
                val preset = defaultHome()
                if (home.size == preset.size - 1 && home.all { item ->
                        preset.any { it.kind != "apps" && it.copy(id = item.id) == item }
                    }) dao.putWidget(preset.single { it.kind == "apps" })
            }
        }
        if (upgrade || moveTasks || migratePortal || addDoorWatch) settings.edit {
            it[SettingsKeys.homePresetUpdated] = true
            it[SettingsKeys.tasksMoved] = true
            it[SettingsKeys.portalLayout] = true
            it[SettingsKeys.doorWatchWidget] = true
        }
    }

    private suspend fun seedPages() {
        val pages = listOf("notes" to "메모", "calendar" to "일정", "home" to "홈", "pc" to "인프라 제어", "tools" to "도구")
        pages.forEachIndexed { index, pair -> dao.putPage(PageEntity(pair.first, pair.second, index)) }
        listOf(
            WidgetEntity(pageId="notes",kind="pinned",col=0,row=0,width=2,height=2),
            WidgetEntity(pageId="notes",kind="recent",col=2,row=0,width=2,height=2),
            WidgetEntity(pageId="notes",kind="quick",col=0,row=2,width=2,height=1),
            WidgetEntity(pageId="calendar",kind="checklist",col=2,row=2,width=2,height=2),
            WidgetEntity(pageId="calendar",kind="month",col=0,row=0,width=2,height=2),
            WidgetEntity(pageId="calendar",kind="agenda",col=2,row=0,width=2,height=2),
            WidgetEntity(pageId="calendar",kind="calendar_status",col=0,row=2,width=2,height=1),
            WidgetEntity(pageId="tools",kind="apps",col=0,row=0,width=2,height=2),
            WidgetEntity(pageId="tools",kind="nethunter",col=2,row=0,width=2,height=1),
            WidgetEntity(pageId="tools",kind="nethunter_terminal",col=2,row=1,width=2,height=1)
        ).forEach { dao.putWidget(it) }
        defaultInfrastructure().forEach { dao.putWidget(it) }
        defaultHome().forEach { dao.putWidget(it) }
    }
}

internal fun taskPlacement(old: WidgetEntity, calendar: List<WidgetEntity>): WidgetEntity? {
    val preferred = old.copy(pageId = "calendar")
    if (fits(preferred, calendar, 4, 5)) return preferred
    for ((width, height) in listOf(2 to 2, 2 to 1, 1 to 2, 1 to 1)) {
        for (i in 0 until 20) {
            val card = preferred.copy(col = i % 4, row = i / 4, width = width, height = height)
            if (fits(card, calendar, 4, 5)) return card
        }
    }
    return null
}

internal fun defaultHome() = listOf(
    WidgetEntity(pageId="home",kind="clock",col=0,row=0,width=2,height=2),
    WidgetEntity(pageId="home",kind="next",col=2,row=0,width=2,height=1),
    WidgetEntity(pageId="home",kind="pinned",col=2,row=1,width=2,height=1),
    WidgetEntity(pageId="home",kind="character",col=0,row=2,width=2,height=2),
    WidgetEntity(pageId="home",kind="pc_status",col=2,row=2,width=2,height=1),
    WidgetEntity(pageId="home",kind="apps",col=2,row=3,width=2,height=1)
)
