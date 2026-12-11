package com.aslan.mersal.platform

import com.aslan.mersal.ui.theme.TextStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where received files go, as Settings shows it: [customName] of the chosen folder, or null for the default. */
data class SaveFolderState(val customName: String?) {
    val isDefault: Boolean get() = customName == null
}

/** The received-files folder setting of one platform. */
interface SaveFolder {
    val state: StateFlow<SaveFolderState>

    /** Localized label of the default folder, e.g. "Downloads › Mersal". */
    val defaultLabel: String

    /** Opens the platform's folder picker; [state] changes when the user picks one. */
    fun choose()

    /** Goes back to the default folder. */
    fun reset()
}

/** For previews and tests: always the default, and nothing to change. */
object NoSaveFolder : SaveFolder {
    override val state: StateFlow<SaveFolderState> = MutableStateFlow(SaveFolderState(null))
    override val defaultLabel: String = ""
    override fun choose() = Unit
    override fun reset() = Unit
}

/**
 * The stored choice behind a [SaveFolder]: [store] holds the platform's reference to the chosen
 * folder (a path, a URI, a bookmark), empty for the default. [open] turns it into a usable folder,
 * or null when it no longer is (deleted, access revoked); such a choice is dropped, so files go to
 * the default. Dropped while receiving, [onDropped] tells the user; at startup it is dropped silently.
 * Thread-safe: receive sessions call [current] off the main thread.
 */
class SaveFolderCore<F : Any>(
    private val store: TextStore,
    private val open: (stored: String) -> F?,
    private val name: (F) -> String,
) {
    private val chosen: MutableStateFlow<String?>
    private val _state: MutableStateFlow<SaveFolderState>
    val state: StateFlow<SaveFolderState>

    /** Called once each time a chosen folder is found unusable while receiving. */
    var onDropped: () -> Unit = {}

    init {
        val stored = store.load()?.takeIf { it.isNotBlank() }
        val folder = stored?.let(open)
        if (stored != null && folder == null) store.save("")
        chosen = MutableStateFlow(if (folder != null) stored else null)
        _state = MutableStateFlow(SaveFolderState(folder?.let(name)))
        state = _state.asStateFlow()
    }

    /** The usable chosen folder, or null for the default. */
    fun current(): F? {
        val stored = chosen.value ?: return null
        open(stored)?.let { return it }
        if (chosen.compareAndSet(stored, null)) {
            store.save("")
            _state.value = SaveFolderState(null)
            onDropped()
        }
        return null
    }

    /** Saves the folder the user picked; [stored] is what [open] will be given later. */
    fun set(stored: String, folder: F) {
        chosen.value = stored
        store.save(stored)
        _state.value = SaveFolderState(name(folder))
    }

    fun reset() {
        chosen.value = null
        store.save("")
        _state.value = SaveFolderState(null)
    }
}
