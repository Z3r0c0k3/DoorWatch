package dev.frontconsole.launcher

import android.app.Application
import android.widget.Toast
import androidx.room.withTransaction
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

class ConsoleViewModel(application: Application) : AndroidViewModel(application) {
    internal val repo = ConsoleRepository(application)
    internal val hub = HubServer(repo, application)
    internal val updates = AppUpdates(application, viewModelScope)
    internal val appearance = repo.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val keepScreenOn = repo.keepScreenOn.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    internal fun setKeepScreenOn(enabled: Boolean) = viewModelScope.launch { repo.setKeepScreenOn(enabled) }
    internal val figure = repo.figure.stateIn(viewModelScope, SharingStarted.Eagerly, FigureModel())
    internal val figureVoice = repo.figureVoice.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    internal val devices = repo.dao.devices().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    internal fun setAppearance(value: Appearance) = viewModelScope.launch { repo.setAppearance(value) }
    override fun onCleared() { hub.stop() }
    val pages = repo.dao.pages().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val widgets = repo.dao.widgets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val notes = repo.dao.notes().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val homePage = repo.homePage.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "home")
    val resumeLast = repo.resumeLast.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val lastPage = repo.lastPage.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "home")
    val homeRequest = MutableStateFlow(0)

    init { viewModelScope.launch { repo.seed() } }

    fun saveNote(old: NoteEntity?, body: String, pinned: Boolean, checklist: Boolean) {
        if (body.isBlank()) return
        viewModelScope.launch {
            repo.saveLocal(if (old == null) NoteEntity(body = body.trim(), pinned = pinned, checklist = checklist)
                else old.copy(body = body.trim(), pinned = pinned, checklist = checklist,
                    updatedAt = System.currentTimeMillis(), revision = old.revision + 1,
                    changeId = UUID.randomUUID().toString()))
        }
    }
    fun deleteNote(note: NoteEntity) = viewModelScope.launch {
        repo.saveLocal(note.copy(deleted = true, revision = note.revision + 1,
            changeId = UUID.randomUUID().toString(), updatedAt = System.currentTimeMillis()))
    }
    fun putWidget(widget: WidgetEntity) = viewModelScope.launch {
        if (!repo.place(widget)) {
            Toast.makeText(getApplication<Application>(), "위젯을 놓을 공간이 부족해요", Toast.LENGTH_SHORT).show()
        }
    }
    fun removeWidget(id: String) = viewModelScope.launch { repo.dao.removeWidget(id) }
    fun addPage(title: String) = viewModelScope.launch {
        if (title.isNotBlank()) repo.dao.putPage(PageEntity(UUID.randomUUID().toString(), title.trim(), pages.value.size))
    }
    fun removePage(page: PageEntity) = viewModelScope.launch {
        if (pages.value.size <= 1) return@launch
        repo.database.withTransaction {
            repo.dao.removePageWidgets(page.id)
            repo.dao.removePage(page.id)
            pages.value.filter { it.id != page.id }.forEachIndexed { index, item -> repo.dao.putPage(item.copy(position = index)) }
        }
        if (homePage.value == page.id) repo.setHomePage("home")
    }
    fun movePage(page: PageEntity, delta: Int) = viewModelScope.launch {
        val ordered = pages.value.toMutableList()
        val from = ordered.indexOfFirst { it.id == page.id }
        val to = from + delta
        if (from < 0 || to !in ordered.indices) return@launch
        val other = ordered[to]
        repo.dao.putPage(page.copy(position = to))
        repo.dao.putPage(other.copy(position = from))
    }
    fun setHomePage(id: String) = viewModelScope.launch { repo.setHomePage(id) }
    fun setResumeLast(value: Boolean) = viewModelScope.launch { repo.setResumeLast(value) }
    fun setLastPage(id: String) = viewModelScope.launch { repo.setLastPage(id) }
    suspend fun startingPage(): String = repo.startingPage()
    fun requestHome() { homeRequest.value++ }
}
