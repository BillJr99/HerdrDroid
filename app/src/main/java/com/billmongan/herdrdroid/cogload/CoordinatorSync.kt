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
import com.billmongan.herdrdroid.BoundSend

internal class CoordinatorSync(private val vm: AppViewModel) {
    private val context get() = vm.getApplication<Application>()
    private val prefs get() = context.getSharedPreferences("cogload", Context.MODE_PRIVATE)
    val files = mutableStateMapOf<String, CoordinatorFile>()
    val notes = mutableStateMapOf<String, String>()
    val queue = mutableStateMapOf<String, String>()
    private val busy = mutableSetOf<String>()

    /** The drawer never sends a message or applies edits when checking another server. */
    suspend fun readPeer(id: String, client: Herdr, panes: List<Pane>) {
        val connection = client.connectionIdentity ?: return
        fun live() = vm.current?.id != id && !vm.locked && client.connectionIdentity === connection
        if (!live()) return
        val file = try {
            client.coordinatorFile(connection, request(id, panes, JSONObject()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (!live()) return
        if (file == null) files.remove(id) else files[id] = file
        vm.crashDelivery.checked(id, panes, file, connection)
    }

    private fun savedPane(panes: List<Pane>, name: String): Pane? {
        val labels = coordinatorCandidates(panes).filter { it.coordinatorTab.equals(name, ignoreCase = true) }
        return if (labels.isEmpty()) coordinatorTarget(panes, name) else labels.singleOrNull()
    }

    fun markedPane(id: String, panes: List<Pane>): String? {
        val file = files[id]
        if (file != null) return file.target(panes)?.id
        val name = prefs.getString("coordinator_server_$id", null) ?: return null
        return savedPane(panes, name)?.id
    }

    // Only a saved choice may seed a missing file. Never assign the app's default by guesswork.
    private fun request(id: String, panes: List<Pane>, patch: JSONObject): JSONObject {
        CogloadPrefs.migratePerServer(context, vm.servers.map { it.id })
        if (patch.has("selected")) return patch
        val name = prefs.getString("coordinator_server_$id", null) ?: return patch
        val pane = savedPane(panes, name) ?: return patch
        if (!coordinatorLabel.matches(pane.coordinatorTab)) return patch
        val initial = JSONObject().put("selected", pane.coordinatorTab).put("pane_id", pane.id)
        return JSONObject(patch.toString()).put("initial", initial)
    }

    fun edit(id: String, key: String, value: Any?) {
        val patch = pending(id).put(key, value ?: JSONObject.NULL)
        if (key == "selected") patch.put("pane_id", vm.panes.singleOrNull { it.coordinatorTab == value }?.id)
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
                var file = client.coordinatorFile(connection, request(id, vm.panes, patch))
                if (!live()) return@launch
                if (file != null && !prefs.getBoolean(migration, false)) {
                    val old = prefs.getString("coordinator_server_$id", null)
                    if (file.selected == null && !patch.has("selected") && old != null) {
                        val pane = savedPane(vm.panes, old)
                        val label = pane?.coordinatorTab ?: old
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
                    vm.crashDelivery.checked(id, vm.panes, null, connection)
                    return@launch
                }
                val before = files.put(id, file)
                vm.crashDelivery.checked(id, vm.panes, file, connection)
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
                val bound = BoundSend(target, text, connection = connection,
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
