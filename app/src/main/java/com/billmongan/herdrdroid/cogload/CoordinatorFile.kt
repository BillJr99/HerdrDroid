package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.shq
import org.json.JSONObject

internal val Pane.coordinatorTab get() = serverTabLabel ?: tabLabel

internal val coordinatorLabel = Regex("[A-Za-z0-9._-]{1,40}")

internal data class CoordinatorFile(
    val name: String? = null,
    val paneId: String? = null,
    val paused: Boolean = false,
    val selected: String? = null,
    val order: List<String> = emptyList(),
    val percent: Int = 95,
    /** 2.3.5: agents of the order that are never asked about the coordinator's own questions. */
    val publicOnly: List<String> = emptyList(),
    val previous: String? = null,
    val sinceMs: Long? = null,
) {
    fun authorAt(writtenMs: Long): String? =
        if (sinceMs != null && writtenMs > 0 && writtenMs < sinceMs) previous?.takeUnless { it in publicOnly } else name

    fun target(panes: List<Pane>): Pane? {
        if (paused || name == null) return null
        val matches = panes.filter { !it.isProbe && !it.agent.isNullOrBlank() && it.coordinatorTab == name }
        return matches.singleOrNull { it.id == paneId } ?: matches.singleOrNull()
    }
}

internal fun readCoordinator(raw: String): CoordinatorFile? = runCatching {
    val root = JSONObject(raw)
    require(root.opt("version") == 1)
    fun JSONObject.label(key: String) = if (isNull(key)) null else
        (get(key) as String).also { require(coordinatorLabel.matches(it)) }
    val settings = if (root.has("settings")) root.getJSONObject("settings") else JSONObject()
    fun labels(key: String) = if (!settings.has(key)) emptyList() else settings.getJSONArray(key).let { a ->
        List(a.length()) { (a.get(it) as String).also { require(coordinatorLabel.matches(it)) } }
    }.also { require(it.distinct() == it) }
    val order = labels("order")
    CoordinatorFile(root.label("coordinator"), if (root.isNull("pane_id")) null else root.get("pane_id") as String,
        (root.opt("paused") ?: false) as Boolean, settings.label("selected"), order,
        ((settings.opt("handoff_percent") ?: 95) as Int).also { require(it in 50..99) }, labels("public_only"),
        runCatching { root.label("previous") }.getOrNull(),
        runCatching { java.time.Instant.parse(root.getString("since")).toEpochMilli() }.getOrNull())
}.getOrNull()

// The command is constant. The settings travel on stdin only.
internal val coordinatorScript = """
import datetime, fcntl, json, os, pathlib, sys, tempfile
path = pathlib.Path.home() / '.herdrdroid/coordinator.json'
def valid(settings):
    import re
    def label(s):
        return isinstance(s,str) and re.fullmatch('[A-Za-z0-9._-]{1,40}',s)
    lists = [settings.get(k,[]) for k in ('order','public_only')]
    pct = settings.get('handoff_percent',95)
    return (all(isinstance(a,list) and all(map(label,a)) and len(set(a)) == len(a) for a in lists)
            and type(pct) is int and 50 <= pct <= 99
            and (settings.get('selected') is None or label(settings['selected'])))
def update(patch):
    initial = patch.pop('initial', {})
    if not patch and path.exists():
        return json.loads(path.read_text())
    path.parent.mkdir(mode=0o700,exist_ok=True)
    with path.with_suffix('.json.lock').open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX)
        if os.path.lexists(path):
            doc = json.loads(path.read_text())
            if not patch:
                return doc
        else:
            doc = {'version':1}
            patch = {**initial, **patch}
        if type(doc.get('version')) is not int or doc['version'] != 1:
            return None
        settings = doc.setdefault('settings',{})
        if not valid(settings) or not valid(patch) or patch.get('order') == []:
            return None
        if not valid({'selected':doc.get('coordinator')}) or type(doc.get('paused',False)) is not bool:
            return None
        if doc.get('pane_id') is not None and not isinstance(doc['pane_id'],str):
            return None
        for key in ('order','handoff_percent','selected','public_only'):
            if key in patch:
                settings[key] = patch[key]
        if patch.get('selected') and not patch.get('migrate'):
            doc.update(previous=doc.get('coordinator'), coordinator=patch['selected'],
                       pane_id=patch.get('pane_id'), paused=False,
                       since=datetime.datetime.now(datetime.timezone.utc).isoformat())
        with tempfile.NamedTemporaryFile(dir=path.parent,mode='w',delete=False) as tmp:
            json.dump(doc,tmp)
        os.replace(tmp.name,path)
        return json.loads(path.read_text())
try:
    print(json.dumps(update(json.load(sys.stdin))))
except (OSError, ValueError, TypeError, AttributeError):
    print('null')
"""

internal suspend fun Herdr.coordinatorFile(connection: Any, patch: JSONObject): CoordinatorFile? {
    val shell = "$PY -I -B -c ${shq(coordinatorScript)}"
    val bytes = patch.toString().toByteArray()
    val reply = commands?.input(shell, bytes, connection) ?: transport.execInputNow(shell, bytes, 10, connection)
    check(reply.exit == 0)
    return readCoordinator(reply.out)
}
