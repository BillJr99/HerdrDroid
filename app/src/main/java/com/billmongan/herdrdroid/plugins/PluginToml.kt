package com.billmongan.herdrdroid.plugins

/** One row of `[[files]]`: a plain file name and its sha256, as pinned in the manifest. */
internal data class PluginFile(val path: String, val sha256: String)

/** One row of `[[settings]]`: an app switch the manifest declares. */
internal data class PluginSettingSpec(val key: String, val label: String, val text: String, val scope: String)

/** One row of `[[links]]`: a command [name] in ~/.local/bin that is a link to [file], one of the plugin's own. */
internal data class PluginLink(val name: String, val file: String)

/** One plugins/&lt;key&gt;/plugin.toml, exactly as the repo checker demands. */
internal data class PluginSpec(
    val id: String,
    val name: String,
    val version: String,
    val runs: PluginHost,
    val description: String,
    val minHerdrVersion: String?,
    val needs: List<PluginNeed>,
    val better: PluginNeed?,
    val shows: String,
    val answers: String?,
    val home: String,
    val files: List<PluginFile>,
    val settings: List<PluginSettingSpec>,
    val links: List<PluginLink>,
    val leaves: List<String>,
    val install: String,
    val update: String,
    val remove: String,
    val check: String,
)

/** A manifest the app cannot use. The message names the file and the reason. */
internal class PluginTomlException(file: String, why: String) : IllegalArgumentException("$file: $why")

private val ID_RE = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)*$")

/**
 * What makes [other] a second copy of [spec]: the same id or the same title. The id wins the
 * report, since it is the name the server files are stored under. `null` when there is no
 * clash, which includes [other] being [spec] itself (the loader reads each manifest once).
 */
internal fun duplicatePlugin(spec: PluginSpec, other: PluginSpec): String? = when {
    other === spec -> null
    other.id == spec.id -> "the id ${spec.id} is already taken"
    other.name == spec.name -> "the title ${spec.name} is already taken"
    else -> null
}

private val KEY_RE = Regex("^[a-z0-9-]+$")
private val VERSION_RE = Regex("^\\d+\\.\\d+\\.\\d+$")
private val SHA_RE = Regex("^[0-9a-f]{64}$")
private val FILE_RE = Regex("^[A-Za-z0-9._-]+$")
/** Always with this prefix, so that a plugin's command can never stand in for another program. */
private val LINK_RE = Regex("^user(-[a-z0-9]+)+$")
internal val LEAF_RE = Regex("^[A-Za-z0-9._/-]+$")
private val NEEDS_RE = Regex("^\"[^\"]*\"(\\s*,\\s*\"[^\"]*\")*\\s*$")
private val SECTION_RE = Regex("^\\[([A-Za-z]+)\\]$")
private val ROW_RE = Regex("^\\[\\[([A-Za-z]+)\\]\\]$")
private val SCALAR_RE = Regex("^([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\"(.*)\"$")
private val LIST_RE = Regex("^([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\[(.*)\\]$")
private val KNOWN_TOP = setOf("id", "name", "version", "runs", "description", "min_herdr_version", "needs", "better", "shows", "answers", "home")
private val KNOWN_SETTINGS = setOf("approval-notice", "coordinator-advice", "message-pause", "auto-answer-questions", "auto-answer-approvals")
private val KNOWN_SECTIONS = setOf("lifecycle", "files", "settings", "links", "leaves")
private val FIXED_LIFECYCLE = mapOf(
    PluginHost.HERDR to mapOf("install" to "link", "update" to "relink", "remove" to "unlink", "check" to "info"),
    PluginHost.HERMES to mapOf("install" to "validate-enable", "update" to "revalidate-enable", "remove" to "disable", "check" to "list"),
)

/**
 * The fixed plugin.toml subset, parsed strictly: unknown keys or sections, unknown
 * needs or scopes, a bad version or checksum, a path that is not a plain file name,
 * and any lifecycle step outside the fixed forms the app runs today all throw.
 * Anything unexpected is refused, never ignored.
 */
internal fun parsePluginToml(file: String, text: String): PluginSpec {
    fun fail(why: String): Nothing = throw PluginTomlException(file, why)
    val top = mutableMapOf<String, String>()
    val needs = mutableListOf<String>()
    val life = mutableMapOf<String, String>()
    val fileRows = mutableListOf<MutableMap<String, String>>()
    val settingRows = mutableListOf<MutableMap<String, String>>()
    val linkRows = mutableListOf<MutableMap<String, String>>()
    val leaveRows = mutableListOf<MutableMap<String, String>>()
    var section = ""
    fun rowTarget(): MutableMap<String, String>? = when (section) {
        "files" -> fileRows.lastOrNull()
        "settings" -> settingRows.lastOrNull()
        "links" -> linkRows.lastOrNull()
        "leaves" -> leaveRows.lastOrNull()
        else -> null
    }
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val row = ROW_RE.matchEntire(line)
        val sec = if (row == null) SECTION_RE.matchEntire(line) else null
        val scalar = if (row == null && sec == null) SCALAR_RE.matchEntire(line) else null
        val list = if (row == null && sec == null && scalar == null) LIST_RE.matchEntire(line) else null
        when {
            row != null -> {
                section = row.groupValues[1]
                if (section !in KNOWN_SECTIONS || section == "lifecycle") fail("unknown section $section")
                when (section) {
                    "files" -> fileRows.add(mutableMapOf())
                    "settings" -> settingRows.add(mutableMapOf())
                    "links" -> linkRows.add(mutableMapOf())
                    "leaves" -> leaveRows.add(mutableMapOf())
                }
            }
            sec != null -> {
                section = sec.groupValues[1]
                if (section != "lifecycle") fail("unknown section $section")
            }
            scalar != null -> {
                val (k, v) = scalar.groupValues[1] to scalar.groupValues[2]
                when (section) {
                    "" -> {
                        if (k == "needs") fail("needs must be a list")
                        if (k in top) fail("duplicate key $k")
                        top[k] = v
                    }
                    "lifecycle" -> {
                        if (k in life) fail("duplicate key $k")
                        life[k] = v
                    }
                    "files", "settings", "links", "leaves" -> {
                        val t = rowTarget() ?: fail("key outside a row")
                        if (k in t) fail("duplicate key $k")
                        t[k] = v
                    }
                    else -> fail("key outside a section")
                }
            }
            list != null -> {
                if (section != "" || list.groupValues[1] != "needs") fail("bad list ${list.groupValues[1]}")
                val inner = list.groupValues[2].trim()
                if (inner.isNotEmpty() && !NEEDS_RE.matches(inner)) fail("bad needs list")
                needs += Regex("\"([^\"]*)\"").findAll(inner).map { it.groupValues[1] }
            }
            else -> fail("bad line ${raw.trim().take(60)}")
        }
    }
    for (k in listOf("id", "name", "version", "runs", "description", "shows", "home")) {
        if (k !in top) fail("missing key $k")
    }
    if ("needs" !in top && needs.isEmpty()) fail("missing key needs")
    for (k in top.keys) if (k !in KNOWN_TOP) fail("unknown key $k")
    val runs = when (top["runs"]) {
        "herdr" -> PluginHost.HERDR
        "hermes" -> PluginHost.HERMES
        else -> fail("bad runs ${top["runs"]}")
    }
    if (!VERSION_RE.matches(top.getValue("version"))) fail("bad version ${top["version"]}")
    if (!ID_RE.matches(top.getValue("id"))) fail("bad id ${top["id"]}")
    // The folder name is the key: home and leaves are pinned to it, so a manifest can
    // never point the app's shell lines or its deletes at another folder.
    val key = file.split('/').dropLast(1).lastOrNull() ?: ""
    if (!KEY_RE.matches(key)) fail("bad key $key")
    val wantHome = (if (runs == PluginHost.HERMES) ".hermes/plugins/" else ".local/share/herdrdroid/plugins/") + key
    if (top["home"] != wantHome) fail("bad home ${top["home"]}")
    top["min_herdr_version"]?.let { if (!VERSION_RE.matches(it)) fail("bad min_herdr_version $it") }
    val needEnums = needs.map { n ->
        PluginNeed.entries.firstOrNull { it.key == n } ?: fail("unknown need $n")
    }
    val betterNeed = top["better"]?.let { b ->
        PluginNeed.entries.firstOrNull { it.key == b } ?: fail("unknown need $b")
    }
    if (fileRows.isEmpty()) fail("no files")
    val files = fileRows.map { e ->
        for (k in e.keys) if (k != "path" && k != "sha256") fail("unknown key files.$k")
        val p = e["path"] ?: fail("files entry without a path")
        val s = e["sha256"] ?: fail("files entry without a checksum")
        if (p.isEmpty() || p == "." || !FILE_RE.matches(p) || ".." in p.split("/")) fail("bad path $p")
        if (!SHA_RE.matches(s)) fail("bad checksum for $p")
        PluginFile(p, s)
    }
    if (files.map { it.path }.toSet().size != files.size) fail("duplicate path")
    val settings = settingRows.map { e ->
        for (k in e.keys) if (k != "key" && k != "label" && k != "text" && k != "scope") fail("unknown key settings.$k")
        val k = e["key"] ?: fail("settings entry without a key")
        val label = e["label"] ?: fail("settings entry without a label")
        if (k !in KNOWN_SETTINGS) fail("unknown setting $k")
        val scope = e.getOrDefault("scope", "per-server")
        if (scope != "per-server" && scope != "all") fail("bad scope $scope")
        PluginSettingSpec(k, label, e.getOrDefault("text", ""), scope)
    }
    val links = linkRows.map { e ->
        for (k in e.keys) if (k != "name" && k != "file") fail("unknown key links.$k")
        val name = e["name"] ?: fail("links entry without a name")
        if (runs != PluginHost.HERDR || !LINK_RE.matches(name)) fail("bad link $name")
        PluginLink(name, e["file"]?.takeIf { f -> files.any { it.path == f } } ?: fail("link $name has no file of the plugin"))
    }
    if (links.distinctBy { it.name }.size != links.size) fail("duplicate link")
    val leaves = leaveRows.map { e ->
        for (k in e.keys) if (k != "path") fail("unknown key leaves.$k")
        val p = e["path"] ?: fail("leaves entry without a path")
        val stateBelow = ".local/state/herdr/plugins/${top.getValue("id")}/"
        val stateSingle = ".local/state/herdr-$key"
        if (p.isEmpty() || p == "." || !LEAF_RE.matches(p) || ".." in p.split("/") ||
            !(p == wantHome || p == stateSingle || p.startsWith(stateBelow))
        ) fail("bad leaves $p")
        p
    }
    val fixed = FIXED_LIFECYCLE.getValue(runs)
    for ((k, want) in fixed) {
        val got = life[k] ?: fail("missing lifecycle $k")
        if (got != want) fail("lifecycle $k must be $want")
    }
    for (k in life.keys) if (k !in fixed) fail("unknown lifecycle $k")
    top["answers"]?.let { a ->
        if (files.none { it.path == a }) fail("answers $a is not an installed file")
    }
    return PluginSpec(
        id = top.getValue("id"), name = top.getValue("name"), version = top.getValue("version"),
        runs = runs, description = top.getValue("description"),
        minHerdrVersion = top["min_herdr_version"], needs = needEnums,
        better = betterNeed,
        shows = top.getValue("shows"), answers = top["answers"],
        home = top.getValue("home"),
        files = files, settings = settings, links = links, leaves = leaves,
        install = life.getValue("install"), update = life.getValue("update"),
        remove = life.getValue("remove"), check = life.getValue("check"),
    )
}
