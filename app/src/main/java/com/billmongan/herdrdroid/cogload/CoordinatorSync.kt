package com.billmongan.herdrdroid.cogload

import android.app.Application
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class CoordinatorSync(private val vm: AppViewModel) {
    private val context get() = vm.getApplication<Application>()
    private val prefs get() = context.getSharedPreferences("cogload", Context.MODE_PRIVATE)
    val files = mutableStateMapOf<String, CoordinatorFile>()
    val notes = mutableStateMapOf<String, String>()
    val queue = mutableStateMapOf<String, String>()
    private val busy = mutableSetOf<String>()

    /** The drawer never sends a message or applies edits when checking another server. */
    suspend fun readPeer(id: String, client: Herdr) {
        val connection = client.connectionIdentity ?: return
        fun live() = vm.current?.id != id && !vm.locked && client.connectionIdentity === connection
        if (!live()) return
        val file = try {
            client.coordinatorFile(connection, JSONObject())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (!live()) return
        if (file == null) files.remove(id) else files[id] = file
    }

    fun markedPane(id: String, panes: List<Pane>): String? {
        val tabs = panes.map { p -> p.serverTabLabel?.let { p.copy(tabLabel = it) } ?: p }
        val file = files[id]
        if (file != null) return file.target(tabs)?.id
        val name = CogloadPrefs.coordinator(context, id)
        val labels = coordinatorCandidates(tabs).filter { it.tabLabel.equals(name, ignoreCase = true) }
        return if (labels.isEmpty()) coordinatorTarget(panes, name)?.id else labels.singleOrNull()?.id
    }

    fun edit(id: String, key: String, value: Any?) {
        val patch = pending(id).put(key, value ?: JSONObject.NULL)
        if (key == "selected") patch.put("pane_id", vm.panes.singleOrNull { it.tabLabel == value }?.id)
        prefs.edit().putString("pending_$id", patch.toString()).apply()
        notes[id] = "Waiting to save coordinator settings."
        refresh(id)
    }

    private fun pending(id: String) = JSONObject(prefs.getString("pending_$id", "{}") ?: "{}")

    fun enqueue(id: String, draft: String) {
        val text = draft.trim()
        if (text.isEmpty() || id in queue) return
        queue[id] = text
        notes[id] = "Message queued."
        refresh(id)
    }

    fun refresh(id: String) {
        val client = vm.herdr ?: return
        val connection = client.connectionIdentity ?: return
        fun live() = vm.current?.id == id && vm.herdr === client && client.connectionIdentity === connection && !vm.locked
        if (!live() || vm.linkDown || !busy.add(id)) return
        vm.viewModelScope.launch {
            val patch = pending(id)
            val original = patch.toString()
            val migration = "file_migrated_$id"
            try {
                var file = client.coordinatorFile(connection, patch)
                if (!live()) return@launch
                if (file != null && !prefs.getBoolean(migration, false)) {
                    CogloadPrefs.migratePerServer(context, vm.servers.map { it.id })
                    val old = prefs.getString("coordinator_server_$id", null) ?: prefs.getString("coordinator", null)
                    if (!patch.has("selected") && old != null) {
                        val pane = coordinatorTarget(vm.panes, old)
                        val label = pane?.tabLabel ?: old
                        if (coordinatorLabel.matches(label)) {
                            file = client.coordinatorFile(connection, JSONObject().put("selected", label).put("migrate", true))
                            if (!live()) return@launch
                        }
                    }
                    if (file != null) prefs.edit().putBoolean(migration, true).apply()
                }
                if (patch.length() > 0 && pending(id).toString() == original) {
                    prefs.edit().remove("pending_$id").apply()
                    notes[id] = if (file == null) "Couldn’t save coordinator settings." else "Coordinator settings saved."
                }
                if (file == null) {
                    if (patch.length() == 0) files.remove(id)
                    return@launch
                }
                val before = files.put(id, file)
                if (before != null && (before.name != file.name || before.paused != file.paused))
                    vm.flashNote(if (file.paused || file.name == null) "No coordinator right now" else "${file.name} coordinates now")
                val text = queue[id] ?: return@launch
                if (!vm.foreground || file.paused || file.name == null || pending(id).length() > 0) return@launch
                val target = file.target(client.panesOn(connection))
                if (!live()) return@launch
                if (target == null) {
                    notes[id] = "Waiting for the coordinator pane to open."
                    return@launch
                }
                // Keep the single queue slot occupied until the checked send settles.
                // A confirmed pre-write refusal may retry. An uncertain write must never retry.
                var retry = false
                notes[id] = "Sending to ${file.name}."
                val bound = AppViewModel.BoundSend(target, text, connection = connection,
                    admitted = { live() && pending(id).length() == 0 && file.target(vm.panes)?.id == target.id },
                    onDropped = { why ->
                        retry = true
                        notes[id] = why ?: "Waiting for the coordinator pane."
                    },
                    onUncertain = { notes[id] = "Check the pane before sending again. Delivery is uncertain." })
                try {
                    vm.sendBoundOnce(target, text, bound) { notes[id] = "Message sent." }
                } finally {
                    if (!retry) queue.remove(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (live() && patch.length() > 0) notes[id] = "Couldn’t save coordinator settings. Waiting to retry."
            } finally {
                busy.remove(id)
                if (live() && pending(id).length() > 0 && pending(id).toString() != original) refresh(id)
            }
        }
    }
}
