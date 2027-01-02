package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.questions.CODE_TOOL
import com.billmongan.herdrdroid.questions.QUEUE_TOOL
import org.json.JSONObject

/**
 * 2.3.24: single-call, journaled server-side plugin switcher.
 *
 * After the app uploads new files to a private staging folder, one Python 3 stdlib invocation
 * handles pre-flight continuity checks, exclusive locking, unique private backup creation with an
 * fsynced journal.json, moving old copies without following symlinks, placing new files, linking
 * commands, registering in herdr/Hermes, and post-move continuity verification. On any failure
 * (or on recovery of an unfinished journal after a disconnect/kill), rollback restores in exact
 * reverse order (folders back BEFORE re-registering), verifies every restored item, and reports
 * "restored" only when every item is verified.
 *
 * All shell arguments are fixed app constants; no server text ever enters a shell command.
 */
internal object PluginSwitch {
    private val STAGE_RE = Regex("""[a-f0-9-]{8,40}""")
    private val SHA_RE = Regex("""[0-9a-f]{64}""")

    private fun catalog() = JSONObject().apply {
        for (p in AppPlugin.entries) put(p.key, JSONObject()
            .put("id", p.id).put("home", p.home)
            .put("files", org.json.JSONArray(p.files))
            .put("links", org.json.JSONArray(p.links.map { "${it.name}:${it.file}" })))
    }.toString()

    /** Private staging folder for one upload attempt. */
    fun stageDir(plugin: AppPlugin, stageId: String): String {
        require(STAGE_RE.matches(stageId))
        return "\"\$HOME/.local/share/herdrdroid/replaced/.stage-${plugin.key}-$stageId\""
    }

    /** Creates the private staging folder (refusing any symlink parent under $HOME). */
    fun prepareStageCommand(plugin: AppPlugin, stageId: String): String {
        require(STAGE_RE.matches(stageId))
        val py = """import os, sys
home = os.environ.get("HOME", "")
key, sid = sys.argv[1:3]
if not home or os.path.islink(home):
    sys.stderr.write("HOME is missing or a symlink.\n")
    sys.exit(1)
cur = home
for part in (".local", "share", "herdrdroid", "replaced"):
    cur = os.path.join(cur, part)
    if os.path.islink(cur):
        sys.stderr.write(f"Refusing symlink parent: {cur}\n")
        sys.exit(1)
    os.makedirs(cur, mode=0o700, exist_ok=True)
stage = os.path.join(cur, f".stage-{key}-{sid}")
if os.path.lexists(stage):
    sys.stderr.write("Staging folder already exists.\n")
    sys.exit(1)
os.mkdir(stage, 0o700)
"""
        return "python3 -I -c ${shq(py)} ${shq(plugin.key)} ${shq(stageId)} # switch-stage"
    }

    /** Removes a staging folder if upload failed before switch ran. */
    fun cleanStageCommand(plugin: AppPlugin, stageId: String): String {
        require(STAGE_RE.matches(stageId))
        val py = """import os, shutil, sys
home = os.environ.get("HOME", "")
key, sid = sys.argv[1:3]
rel = os.path.join(".local/share/herdrdroid/replaced", f".stage-{key}-{sid}")
stage = os.path.join(home, rel)
if home and not os.path.islink(home) and os.path.realpath(stage) == os.path.join(os.path.realpath(home), rel) and os.path.isdir(stage):
    shutil.rmtree(stage, ignore_errors=True)
"""
        return "python3 -I -c ${shq(py)} ${shq(plugin.key)} ${shq(stageId)} # switch-stage-clean"
    }

    /**
     * Runs recovery for any unfinished journal(s) under ~/.local/share/herdrdroid/replaced/.
     * Called at the start of Install, Update, and refresh. When [plugin] is non-null, recovers
     * only that plugin's unfinished journals; when null, recovers all plugins.
     */
    fun recoverCommand(herdr: Herdr, plugin: AppPlugin? = null, token: String? = null): String {
        require(token == null || (plugin != null && SHA_RE.matches(token)))
        val targetKey = plugin?.key.orEmpty() + (token?.let { ":$it" } ?: "")
        return "python3 -I -c ${shq(PYTHON_PROGRAM)} recover ${herdr.herdr} ${shq(catalog())} ${shq(targetKey)} # switch-recover"
    }

    /**
     * Runs the entire switch for [plugin] in ONE remote call after staging [expectedHashes].
     * Ignores SIGHUP, holds an exclusive per-plugin lock, journals before mutating, and rolls back
     * completely on any failure.
     */
    fun switchCommand(
        herdr: Herdr,
        plugin: AppPlugin,
        stageId: String,
        expectedHashes: Map<String, String>,
        update: Boolean,
        keepReadme: Boolean,
        bundledVersion: String?,
        initialize: Boolean,
        observed: Map<String, String> = emptyMap(),
        previous: PluginInfo? = null,
    ): String {
        require(STAGE_RE.matches(stageId))
        val fileSpecs = expectedHashes.entries.map { (name, sha) ->
            require(name in plugin.files && SHA_RE.matches(sha))
            "$name=$sha"
        }
        val linkSpecs = plugin.links.map { "${it.name}:${it.file}" }
        val cfg = JSONObject()
            .put("key", plugin.key)
            .put("id", plugin.id)
            .put("host", if (plugin.host == PluginHost.HERMES) "hermes" else "herdr")
            .put("home", plugin.home)
            .put("stage_id", stageId)
            .put("observed", JSONObject(observed))
            .put("previous", previous?.let { JSONObject().put("installed", it.installed).put("root", it.root.orEmpty()).put("enabled", it.enabled) })
            .put("update", update)
            .put("keep_readme", keepReadme)
            .put("version", bundledVersion.orEmpty())
            .put("answers_info", plugin.answersInfo.orEmpty())
            .put("initialize", initialize)
            .put("all_files", org.json.JSONArray(plugin.files))
            .put("files", org.json.JSONArray(fileSpecs))
            .put("links", org.json.JSONArray(linkSpecs))
            .put("known_commands", JSONObject().apply {
                for (link in plugin.links) {
                    val known = ShippedPlugins.of(link.file).filter { ShippedPlugins.has(plugin, link.file, it) }
                    put(link.file, org.json.JSONArray(known))
                }
            })
            .put("known_queue", org.json.JSONArray(ShippedPlugins.of(QUEUE_TOOL)))
            .put("known_code", org.json.JSONArray(ShippedPlugins.of(CODE_TOOL)))
            .put("boards", org.json.JSONArray(ShippedPlugins.of("board.py")))
            .put("queue_tool", QUEUE_TOOL)
            .put("code_tool", CODE_TOOL)
            .put("queue_id", AppPlugin.APPROVAL_QUEUE.id)
            .put("queue_home", AppPlugin.APPROVAL_QUEUE.home)
            .put("code_id", AppPlugin.APPROVAL_CODE.id)
            .put("code_home", AppPlugin.APPROVAL_CODE.home)
            .toString()
        return "python3 -I -c ${shq(PYTHON_PROGRAM)} switch ${herdr.herdr} ${shq(catalog())} ${shq(cfg)} # plugin-switch ${plugin.key}"
    }

    /** Parses the last JSON line emitted by [switchCommand] or [recoverCommand]. */
    fun parseResult(out: String): JSONObject? =
        out.lines().asReversed().firstNotNullOfOrNull { line ->
            val t = line.trim()
            if (t.startsWith("{") && t.endsWith("}")) runCatching { JSONObject(t) }.getOrNull() else null
        }

    /**
     * Fixed Python 3 stdlib program for both `recover` and `switch`.
     * Never interpolates server text into any shell command (uses subprocess with argv lists only).
     */
    internal const val PYTHON_PROGRAM: String = """import ctypes, errno, fcntl, glob, hashlib, json, os, shutil, signal, stat, subprocess, sys, tempfile, time

signal.signal(signal.SIGHUP, signal.SIG_IGN)

HERDR = sys.argv[2]
CATALOG = json.loads(sys.argv[3])
HOME = os.environ.get("HOME", "")
REPLACED_BASE = os.path.join(HOME, ".local", "share", "herdrdroid", "replaced")
ALLOWED_EXTRA = {"__pycache__", ".DS_Store", "README.md", "plugin.toml", "plugin.json"}

def emit(obj, code=0):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()
    sys.exit(code)

# A check followed by rename can overwrite a file created between the two.
renameat2 = getattr(ctypes.CDLL(None, use_errno=True), "renameat2", None)

def open_parent(path):
    if not path.startswith(HOME + "/") or os.path.normpath(path) != path or os.path.islink(HOME):
        raise OSError("The path must be inside the home folder.")
    fd = os.open(os.path.realpath(HOME), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in os.path.relpath(os.path.dirname(path), HOME).split("/"):
            if part != ".":
                child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
                os.close(fd)
                fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise

def move_exclusive(src, dst):
    if not renameat2:
        raise OSError("This server cannot move files without risking an overwrite.")
    a = open_parent(src)
    try:
        b = open_parent(dst)
        try:
            # Linux RENAME_NOREPLACE applies to directories and symlinks too.
            if renameat2(a, os.fsencode(os.path.basename(src)), b, os.fsencode(os.path.basename(dst)), 1):
                err = ctypes.get_errno()
                raise OSError(err, os.strerror(err))
            sync_directory_fd(a)
            sync_directory_fd(b)
        finally:
            os.close(b)
    finally:
        os.close(a)

def sync_directory_fd(fd):
    try:
        os.fsync(fd)
    except OSError as e:
        if e.errno not in (errno.EINVAL, errno.ENOTSUP):
            raise

def fsync_dir(path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        sync_directory_fd(fd)
    finally:
        os.close(fd)

def write_json_atomic(path, obj):
    parent = os.path.dirname(path)
    tmp = path + "." + os.urandom(12).hex()
    data = (json.dumps(obj, indent=2, sort_keys=True) + "\n").encode("utf-8")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW | os.O_EXCL, 0o600)
    try:
        while data:
            data = data[os.write(fd, data):]
        os.fsync(fd)
    finally:
        os.close(fd)
    os.replace(tmp, path)
    fsync_dir(parent)

def check_no_symlink_parents(path, check_self=False):
    if not HOME or os.path.islink(HOME):
        return "HOME is missing or a symlink."
    norm_home = os.path.normpath(HOME)
    norm = os.path.normpath(path)
    if norm == norm_home or norm.startswith(norm_home + os.sep):
        rel = os.path.relpath(norm, norm_home)
        parts = [] if rel == "." else rel.split(os.sep)
        limit = len(parts) if check_self else max(0, len(parts) - 1)
        cur = norm_home
        for p in parts[:limit]:
            cur = os.path.join(cur, p)
            if os.path.islink(cur):
                return f"Parent path is a symlink: {cur}"
    else:
        parent = os.path.dirname(norm)
        while parent and parent != os.path.dirname(parent):
            if os.path.islink(parent):
                return f"Parent path is a symlink: {parent}"
            parent = os.path.dirname(parent)
    return None

def is_git(path):
    for base in (os.path.abspath(path), os.path.realpath(path)):
        cur = base
        while True:
            if os.path.exists(os.path.join(cur, ".git")):
                return True
            parent = os.path.dirname(cur)
            if parent == cur:
                break
            cur = parent
    return False

def item_identity(path):
    st = os.lstat(path)
    kind = "link" if stat.S_ISLNK(st.st_mode) else ("dir" if stat.S_ISDIR(st.st_mode) else "file")
    return {
        "type": kind,
        "ino": st.st_ino,
        "dev": st.st_dev,
        "link_target": os.readlink(path) if kind == "link" else "",
    }

def file_token(path):
    if os.path.islink(path):
        return "link"
    if not os.path.lexists(path):
        return "-"
    if not os.path.isfile(path):
        return "other"
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()

def same_identity(path, ident):
    if not os.path.lexists(path):
        return False
    now = item_identity(path)
    return now["type"] == ident["type"] and now["ino"] == ident["ino"] and now["dev"] == ident["dev"] and now["link_target"] == ident["link_target"]

def run_argv(argv, timeout=30, env=None):
    return subprocess.run(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout, env=env)

def hermes_bin():
    for p in (shutil.which("hermes"), os.path.join(HOME, ".local", "bin", "hermes")):
        if p and os.path.isfile(p) and os.access(p, os.X_OK):
            return p
    return os.path.join(HOME, ".local", "bin", "hermes")

def herdr_list(herdr_path):
    r = run_argv([herdr_path, "plugin", "list", "--json"])
    if r.returncode != 0:
        return None, (r.stderr.decode("utf-8", "replace").strip() or "Could not read herdr plugin list.")
    try:
        data = json.loads(r.stdout.decode("utf-8", "replace"))
        plugins = data["result"]["plugins"]
        if not isinstance(plugins, list):
            raise ValueError()
        return plugins, None
    except Exception:
        return None, "Could not parse herdr plugin list."

def herdr_reg(herdr_path, pid):
    plugins, err = herdr_list(herdr_path)
    if err:
        return None, err
    matches = [p for p in plugins if p.get("plugin_id") == pid]
    if len(matches) > 1:
        return None, f"Multiple registrations found for {pid}."
    if not matches:
        return {"installed": False, "root": "", "enabled": False, "version": ""}, None
    m = matches[0]
    root = m.get("plugin_root") or ""
    if not os.path.isabs(root) or os.path.normpath(root) != root or root == "/" or root != root.strip() or any(ord(c) < 32 for c in root):
        return None, f"Registration for {pid} has no folder path."
    # Version 1.0.0 predates the enabled flag. A newer incomplete reply cannot establish the user's choice.
    enabled = m.get("enabled", True if m.get("version") == "1.0.0" else None)
    if not isinstance(enabled, bool):
        return None, "Cannot tell whether the plugin is enabled."
    return {
        "installed": True,
        "root": root,
        "initialize": any(a.get("id") == "initialize" for a in m.get("actions", [])),
        "enabled": enabled,
        "version": str(m.get("version") or ""),
    }, None

def hermes_reg(pid):
    r = run_argv([hermes_bin(), "plugins", "list", "--json", "--user"])
    if r.returncode != 0:
        return None, "Could not read Hermes plugin list."
    try:
        arr = json.loads(r.stdout.decode("utf-8", "replace"))
        matches = [p for p in arr if isinstance(p, dict) and p.get("name") == pid]
    except Exception:
        return None, "Could not parse Hermes plugin list."
    if len(matches) > 1:
        return None, f"Multiple Hermes registrations found for {pid}."
    if not matches:
        return {"installed": False, "enabled": False, "version": ""}, None
    m = matches[0]
    return {
        "installed": True,
        "enabled": m.get("status") == "enabled",
        "version": str(m.get("version") or ""),
    }, None

def find_tool(default):
    short = default[5:] if default.startswith("user-") else default
    dirs = [os.path.join(HOME, ".local", "bin"), os.path.join(HOME, "bin"), "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin"]
    cands = [os.path.join(d, default) for d in dirs] + [os.path.join(d, short) for d in dirs]
    for rel in (".local/bin", "bin"):
        cands.extend(sorted(glob.glob(os.path.join(HOME, rel, f"*-{short}"))))
    for p in cands:
        if os.path.isfile(p) and os.access(p, os.X_OK):
            return p
    return None

def tool_info(path):
    if not (path and os.path.isfile(path) and os.access(path, os.X_OK)):
        return None
    try:
        r = run_argv([path, "info"], timeout=10)
        if r.returncode != 0:
            return None
        d = json.loads(r.stdout.decode("utf-8", "replace"))
        return d if isinstance(d, dict) else None
    except Exception:
        return None

def code_status(path):
    if not (path and os.path.isfile(path) and os.access(path, os.X_OK)):
        return None
    try:
        r = run_argv([path, "status", "--json"], timeout=10)
        if r.returncode != 0:
            r = run_argv([path, "status"], timeout=10)
        if r.returncode != 0:
            return None
        out = r.stdout.decode("utf-8", "replace").strip()
        try:
            d = json.loads(out)
            if isinstance(d, dict):
                return {"code": str(d.get("code") or ""), "id": str(d.get("id") or "")}
        except Exception:
            pass
        return {"raw": out}
    except Exception:
        return None

def script_info(root, script, herdr_path):
    env = dict(os.environ)
    env["HERDR_BIN_PATH"] = herdr_path
    r = run_argv(["python3", "-I", "-B", os.path.join(root, script), "info"], timeout=20, env=env)
    if r.returncode != 0:
        return None, (r.stderr.decode("utf-8", "replace").strip() or "Plugin info failed.")
    try:
        d = json.loads(r.stdout.decode("utf-8", "replace"))
        if isinstance(d, dict) and d.get("ok") is True:
            return d, None
        msg = (d.get("error") or {}).get("message") if isinstance(d, dict) else ""
        return None, (msg or "Plugin info returned not ok.")
    except Exception:
        return None, "Plugin info did not return valid JSON."

def valid_journal(jp, j):
    key = j["plugin_key"]
    spec = CATALOG[key]
    base = os.path.dirname(jp)
    ours = os.path.join(HOME, spec["home"])
    stage = j["stage_dir"]
    names = set(spec["files"])
    links = {(os.path.join(HOME, ".local/bin", n), os.path.join(ours, f))
             for n, f in (x.split(":", 1) for x in spec["links"])}
    if (j["host"] not in ("herdr", "hermes") or j["backup_dir"] != base
            or j["phase"] not in ("planned", "moving_old", "placing_new", "linking_commands", "registering", "verifying", "rollback_incomplete")
            or j["v"] != 2 or j["plugin_id"] != spec["id"] or j["ours_dir"] != ours
            or (j["host"] == "hermes") != (key == "herdr-bridge")
            or not os.path.basename(base).startswith(key + "-")
            or os.path.dirname(stage) != REPLACED_BASE or not os.path.basename(stage).startswith(".stage-" + key + "-")
            or not set(j["planned_files"]) <= names or check_no_symlink_parents(ours)):
        return False
    if any((lk["path"], lk["target"]) not in links for lk in j["planned_links"]):
        return False
    root = j["old_root"]
    if j["host"] == "herdr" and bool(root) != j["old_registered"]:
        return False
    if root and (not root.startswith(HOME + "/") or root != os.path.normpath(root) or check_no_symlink_parents(root)):
        return False
    for item in j["items"]:
        src, dst = item["src"], item["dst"]
        name = os.path.basename(src)
        if item["kind"] == "file":
            if name not in names or src != os.path.join(ours, name) or dst != os.path.join(base, "ours-prev", name):
                return False
        elif item["kind"] in ("folder", "bridge_link"):
            if src != (ours if item["kind"] == "bridge_link" else root) or dst != os.path.join(base, "original"):
                return False
        elif item["kind"] == "command":
            if (src not in [os.path.join(HOME, d, x.split(":")[0]) for d in ("bin", ".local/bin") for x in spec["links"]]
                    or dst not in [os.path.join(base, tag + name) for tag in ("bin-", "local-bin-")]):
                return False
        else:
            return False
        if check_no_symlink_parents(src) or check_no_symlink_parents(dst):
            return False
    return True

def preflight(j, confirmed):
    ours = j["ours_dir"]
    originals = {it["src"]: it for it in j["items"]}
    planned = {os.path.join(ours, n): ident for n, ident in j["planned_files"].items()}
    planned.update({lk["path"]: lk["identity"] for lk in j["planned_links"]})
    problems, conflicts = [], {}
    # A bridge link already restored must never be followed into its target.
    if os.path.islink(ours):
        if ours not in originals or not same_identity(ours, originals[ours]["identity"]):
            return [ours + ": folder is a link"]
        planned = {path: ident for path, ident in planned.items() if os.path.dirname(path) != ours}
    for src, it in originals.items():
        if same_identity(src, it["identity"]):
            continue
        if not same_identity(it["dst"], it["identity"]):
            problems.append(it["dst"] + ": original missing or changed")
    for path in sorted(set(originals) | set(planned)):
        if check_no_symlink_parents(path):
            problems.append(path + ": parent is a link")
            continue
        if not os.path.lexists(path):
            continue
        if path in originals and same_identity(path, originals[path]["identity"]):
            continue
        ident = planned.get(path)
        if ident and same_identity(path, ident) and ("sha" not in ident or file_token(path) == ident["sha"]):
            continue
        if path == ours and j["created_ours_dir"] and os.path.isdir(path) and not os.path.islink(path):
            continue
        conflicts[path] = item_identity(path)
    if j["created_ours_dir"] and os.path.isdir(ours) and not os.path.islink(ours):
        for name in os.listdir(ours):
            path = os.path.join(ours, name)
            if path not in planned:
                conflicts[path] = item_identity(path)
    j.pop("token", None)
    if conflicts:
        # Only a digest goes back into a command. Recheck each identity under the lock.
        token = hashlib.sha256(json.dumps([j["backup_dir"], conflicts], sort_keys=True).encode()).hexdigest()
        if not problems and j["plugin_key"] not in ("approval-code", "approval-queue"):
            j["token"] = token
        if not confirmed or confirmed != j.get("token"):
            return problems + [p + ": destination occupied" for p in conflicts]
        for path, ident in conflicts.items():
            if check_no_symlink_parents(path) or not same_identity(path, ident):
                return [path + ": changed during recovery"]
            dest = "conflict-" + os.urandom(8).hex() + "-" + os.path.basename(path)
            move_exclusive(path, os.path.join(j["backup_dir"], dest))
    return problems

def rollback(journal_path, j, reason, confirmed=""):
    if not valid_journal(journal_path, j):
        return False, ["The recovery record or its paths could not be verified: " + journal_path]
    unrestored = preflight(j, confirmed)
    if unrestored:
        j.update(phase="rollback_incomplete", left=unrestored)
        write_json_atomic(journal_path, j)
        return False, unrestored
    # Unlink before removing the manifest, including a return to an external folder.
    if j["host"] == "herdr" and j["old_root"] != j["ours_dir"]:
        pid = j["plugin_id"]
        cur, err = herdr_reg(HERDR, pid)
        if err:
            return False, [err]
        if cur["installed"] and cur["root"] != j["old_root"]:
            if cur["root"] != j["ours_dir"]:
                return False, ["The plugin registration changed during recovery."]
            run_argv([HERDR, "plugin", "unlink", pid])
            cur, err = herdr_reg(HERDR, pid)
            if err or cur["installed"]:
                return False, ["Could not unregister the new plugin."]
    if j["host"] == "hermes" and not j["old_enabled"]:
        cur, err = hermes_reg(j["plugin_id"])
        if err:
            return False, [err]
        if cur["enabled"]:
            r = run_argv([hermes_bin(), "plugins", "disable", j["plugin_id"]])
            if r.returncode:
                return False, ["Could not disable the new plugin."]
    # Remove only links created by this transaction.
    for lk in j["planned_links"]:
        p, tgt = lk["path"], lk["target"]
        if check_no_symlink_parents(p):
            unrestored.append(p)
        elif os.path.islink(p) and os.readlink(p) == tgt:
            if same_identity(p, lk["identity"]):
                os.unlink(p)
            else:
                unrestored.append(p)

    # Only remove files that still have the staged inode and contents.
    ours_dir = j["ours_dir"]
    if not os.path.islink(ours_dir):
        for name, ident in j["planned_files"].items():
            p = os.path.join(ours_dir, name)
            if same_identity(p, ident):
                if file_token(p) == ident["sha"]:
                    os.unlink(p)
                else:
                    unrestored.append(p)
            elif os.path.lexists(p) and not any(it["src"] == p and same_identity(p, it["identity"]) for it in j["items"]):
                unrestored.append(p)
    if j["created_ours_dir"] and os.path.isdir(ours_dir) and not os.path.islink(ours_dir):
        try:
            os.rmdir(ours_dir)
        except OSError:
            unrestored.append(ours_dir)

    # 3. Restore moved items in reverse order (folder and commands back BEFORE re-registering!).
    for item in reversed(j.get("items") or []):
        src, dst, ident = item["src"], item["dst"], item["identity"]
        sym_err = check_no_symlink_parents(src)
        if sym_err:
            unrestored.append(f"{src}: {sym_err}")
            continue
        if os.path.lexists(src):
            if same_identity(src, ident):
                item["moved"] = False
                continue
            unrestored.append(f"{src}: destination occupied")
            continue
        if not same_identity(dst, ident):
            unrestored.append(f"{src}: backup missing at {dst}")
            continue
        try:
            parent = os.path.dirname(src)
            if parent:
                os.makedirs(parent, exist_ok=True)
            move_exclusive(dst, src)
            if not same_identity(src, ident):
                unrestored.append(f"{src}: restored identity mismatch")
            else:
                item["moved"] = False
        except OSError as e:
            unrestored.append(f"{src}: {e}")

    # 4. Restore registration AFTER folders are back on disk, and verify.
    host = j.get("host", "herdr")
    pid = j.get("plugin_id", "")
    herdr_path = HERDR
    old_reg = bool(j.get("old_registered"))
    old_root = j.get("old_root", "")
    old_en = bool(j.get("old_enabled"))
    if host == "herdr":
        if old_reg:
            cur, err = herdr_reg(herdr_path, pid)
            if old_root and not unrestored and (err or not cur or cur["root"] != old_root or (old_root == ours_dir and j.get("phase") in ("registering", "verifying", "rollback_incomplete"))):
                r = run_argv([herdr_path, "plugin", "link", old_root])
                if r.returncode != 0:
                    unrestored.append(f"register {old_root}: link failed")
            if not unrestored:
                run_argv([herdr_path, "plugin", "enable" if old_en else "disable", pid])
            cur, err = herdr_reg(herdr_path, pid)
            if err or not cur or not cur["installed"] or os.path.normpath(cur["root"]) != os.path.normpath(old_root) or cur["enabled"] != old_en:
                unrestored.append(f"registration verify failed for {pid}")
    else:
        if old_reg and old_en:
            run_argv([hermes_bin(), "plugins", "enable", "--no-allow-tool-override", pid])
        cur, err = hermes_reg(pid)
        if err or not cur or cur["installed"] != old_reg or cur["enabled"] != old_en:
            unrestored.append("Hermes registration could not be verified")

    # Clean stage_dir if present.
    stage_dir = j.get("stage_dir", "")
    if stage_dir and os.path.isdir(stage_dir) and not os.path.islink(stage_dir):
        shutil.rmtree(stage_dir, ignore_errors=True)

    if not unrestored:
        j["phase"] = "restored"
        j["error"] = reason
        write_json_atomic(journal_path, j)
        return True, []
    j["phase"] = "rollback_incomplete"
    j["error"] = reason
    j["unrestored"] = unrestored
    write_json_atomic(journal_path, j)
    return False, unrestored

def acquire_lock():
    err = check_no_symlink_parents(REPLACED_BASE, check_self=True)
    if err:
        return None, err
    os.makedirs(REPLACED_BASE, mode=0o700, exist_ok=True)
    lock_path = os.path.join(REPLACED_BASE, ".switch-lock")
    if os.path.islink(lock_path):
        return None, f"Lock path is a symlink: {lock_path}"
    fd = os.open(lock_path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return fd, None
    except OSError as e:
        os.close(fd)
        if e.errno in (errno.EAGAIN, errno.EACCES):
            return None, "Another install is already running on this server."
        return None, f"Could not lock plugin: {e}"

def recover_pending(herdr_path, target_key):
    target_key, _, confirmed = target_key.partition(":")
    if not os.path.isdir(REPLACED_BASE) or os.path.islink(REPLACED_BASE):
        return True, [], []
    recovered = []
    failed = []
    for entry in sorted(os.listdir(REPLACED_BASE)):
        d = os.path.join(REPLACED_BASE, entry)
        if not os.path.isdir(d) or os.path.islink(d):
            continue
        jp = os.path.join(d, "journal.json")
        key = next((k for k in sorted(CATALOG, key=len, reverse=True) if entry.startswith(k + "-")), "")
        if not key or (target_key and key != target_key):
            continue
        record = {"key": key, "journal": jp}
        if os.path.islink(jp):
            failed.append(dict(record, left=[jp + ": recovery record is a link"]))
            continue
        if not os.path.isfile(jp):
            continue
        try:
            with open(jp, "r", encoding="utf-8") as f:
                j = json.load(f)
            if not isinstance(j, dict) or j.get("plugin_key") != key:
                raise ValueError()
        except Exception:
            failed.append(dict(record, left=[jp + ": unreadable recovery record"]))
            continue
        if j.get("phase") in ("done", "restored"):
            continue
        try:
            ok, left = rollback(jp, j, "Recovered interrupted install.", confirmed)
            if not ok and j.get("token"):
                record["token"] = j["token"]
        except Exception:
            ok, left = False, ["Could not verify recovery for " + jp]
        if ok:
            recovered.append(jp)
        else:
            failed.append(dict(record, left=left))
    return len(failed) == 0, recovered, failed

def do_recover(herdr_path, target_key):
    if check_no_symlink_parents(REPLACED_BASE, check_self=True):
        emit({"ok": False, "message": "The backup location is a link."}, 1)
    if not os.path.lexists(REPLACED_BASE):
        emit({"ok": True, "recovered": []})
    fd, lerr = acquire_lock()
    if lerr:
        emit({"ok": False, "code": "locked", "message": lerr}, 1)
    try:
        ok, rec, fail = recover_pending(herdr_path, target_key)
        if not ok:
            emit({"ok": False, "code": "incomplete_recovery", "recovered": rec, "failed": fail,
                  "message": "An interrupted install could not be fully restored: " + "; ".join(", ".join(x["left"]) for x in fail)}, 1)
        emit({"ok": True, "recovered": rec}, 0)
    finally:
        if fd is not None:
            os.close(fd)

def do_switch(cfg):
    key = cfg["key"]
    pid = cfg["id"]
    host = cfg["host"]
    phome = cfg["home"]
    stage_id = cfg["stage_id"]
    herdr_path = HERDR
    update = bool(cfg["update"])
    want_ver = cfg.get("version") or ""
    answers_info = cfg.get("answers_info") or ""
    want_init = bool(cfg.get("initialize"))
    all_files = list(cfg.get("all_files") or [])
    file_specs = [x.split("=", 1) for x in (cfg.get("files") or [])]
    link_specs = [x.split(":", 1) for x in (cfg.get("links") or [])]
    q_tool = cfg["queue_tool"]
    c_tool = cfg["code_tool"]
    q_id = cfg["queue_id"]
    q_home = cfg["queue_home"]
    c_id = cfg["code_id"]

    def queue_store(info):
        reported = info.get("store_dir") or info.get("store")
        if reported:
            return str(reported)
        # The shipped 1.0 and 1.1 tools use a fixed store but omit it from info.
        canonical = os.path.join(HOME, q_home, q_tool)
        if file_token(canonical) in cfg["known_queue"]:
            return os.path.join(HOME, ".local", "state", q_tool)
        return ""


    fd, lerr = acquire_lock()
    if lerr:
        emit({"ok": False, "code": "locked", "message": lerr}, 1)

    try:
        # Step 0: Recover any unfinished journal for this plugin first.
        ok_rec, _, fail_rec = recover_pending(herdr_path, key)
        if not ok_rec:
            emit({"ok": False, "code": "incomplete_recovery", "failed": fail_rec,
                  "message": "An interrupted install could not be fully restored: " + "; ".join(", ".join(x["left"]) for x in fail_rec)}, 1)

        ours_dir = os.path.normpath(os.path.join(HOME, phome))
        stage_dir = os.path.join(REPLACED_BASE, f".stage-{key}-{stage_id}")

        # Validate parent directories have no symlinks.
        for target_check in (REPLACED_BASE, ours_dir):
            sym_err = check_no_symlink_parents(target_check)
            if sym_err:
                emit({"ok": False, "code": "symlink_parent", "message": sym_err}, 1)

        # Verify staging files and sha256s.
        if not os.path.isdir(stage_dir) or os.path.islink(stage_dir):
            emit({"ok": False, "code": "stage_missing", "message": "Staged plugin files are missing."}, 1)
        for fname, expected_sha in file_specs:
            sp = os.path.join(stage_dir, fname)
            if not os.path.isfile(sp) or os.path.islink(sp):
                emit({"ok": False, "code": "stage_missing", "message": f"Staged file {fname} is missing."}, 1)
            with os.fdopen(os.open(sp, os.O_RDONLY | os.O_NOFOLLOW), "rb") as f:
                got = hashlib.sha256(f.read()).hexdigest()
                os.fsync(f.fileno())
            if got != expected_sha:
                emit({"ok": False, "code": "stage_corrupt", "message": f"Staged file {fname} checksum mismatch."}, 1)

        # Read current registration.
        if host == "herdr":
            reg, rerr = herdr_reg(herdr_path, pid)
            if rerr:
                emit({"ok": False, "code": "bad_registration", "message": rerr}, 1)
            old_reg = reg["installed"]
            old_root = reg["root"]
            old_en = reg["enabled"]
            bridge_link = False
        else:
            reg, rerr = hermes_reg(pid)
            if rerr:
                emit({"ok": False, "code": "bad_registration", "message": rerr}, 1)
            old_reg = reg["installed"]
            old_root = ""
            old_en = reg["enabled"]
            bridge_link = os.path.islink(ours_dir)

        previous = cfg.get("previous")
        if previous and any(previous[k] != reg[k] for k in ("root", "enabled", "installed")):
            emit({"ok": False, "message": "The registration changed during installation. Refresh and try again."}, 1)
        if not bridge_link and os.path.lexists(ours_dir) and (os.path.islink(ours_dir) or not os.path.isdir(ours_dir)):
            emit({"ok": False, "code": "bad_target", "message": f"{ours_dir} is a symlink or not a folder. Left alone."}, 1)

        outside = (host == "herdr" and old_reg and os.path.normpath(old_root) != ours_dir)
        keep_off = update and not outside and not bridge_link and old_reg and not old_en

        observed = cfg.get("observed", {})
        for fname, token in observed.items():
            path = os.path.join(ours_dir, fname)
            actual = "-" if bridge_link else file_token(path)
            if actual != token or actual in ("unread", "other"):
                emit({"ok": False, "message": "A file changed on the server during the install. Nothing was replaced."}, 1)
        if not bridge_link:
            file_specs = [(fn, sha) for fn, sha in file_specs if file_token(os.path.join(ours_dir, fn)) != sha]

        # Continuity pre-checks BEFORE any mutation!
        old_board_store = ""
        if key == "board" and old_reg:
            if check_no_symlink_parents(old_root, True) or file_token(os.path.join(old_root, "board.py")) not in cfg["boards"]:
                emit({"ok": False, "message": "The original Board program could not be verified, so it was left alone."}, 1)
            binfo, berr = script_info(old_root, "board.py", herdr_path)
            if berr or not (binfo and binfo.get("store_id")):
                emit({"ok": False, "code": "board_store", "message": "Could not identify the original board. Its folder is still in use."}, 1)
            old_board_store = str(binfo["store_id"])

        old_queue_present = False
        old_queue_store = ""
        old_code_present = False
        old_code_status = None

        if pid in (q_id, c_id):
            # Never run, move or shadow an independent approval command.
            for tool, folder, known in ((q_tool, q_home, cfg["known_queue"]), (c_tool, cfg["code_home"], cfg["known_code"])):
                canonical = os.path.join(HOME, folder, tool)
                active = find_tool(tool)
                slots = [os.path.join(HOME, rel, tool) for rel in (".local/bin", "bin")]
                for path in set(slots + ([active] if active else [])):
                    if not os.path.lexists(path):
                        continue
                    if (path != slots[0] or check_no_symlink_parents(path) or not os.path.islink(path)
                            or os.readlink(path) != canonical or check_no_symlink_parents(canonical)
                            or file_token(canonical) not in known):
                        emit({"ok": False, "code": "server_own", "message": "This server uses its own approval tool, so both commands were left alone."}, 4)
            if outside:
                emit({"ok": False, "code": "server_own", "message": "This server uses its own approval plugin, so it was left alone."}, 4)
            qp = find_tool(q_tool)
            if qp:
                q_info = tool_info(qp)
                if not (isinstance(q_info, dict) and q_info.get("plugin_id") == q_id):
                    msg = "Used by this server's own approval tool. The app leaves it as it is." if pid == c_id else "This server uses its own approval tool. The app leaves it as it is."
                    emit({"ok": False, "code": "server_own", "message": msg}, 4)
                old_queue_present = True
                old_queue_store = queue_store(q_info)
                if not old_queue_store and pid == q_id and any(fn == q_tool for fn, _ in file_specs):
                    emit({"ok": False, "message": "The original request store could not be verified, so the queue was left alone."}, 1)
            cp = find_tool(c_tool)
            if cp:
                c_info = tool_info(cp)
                if pid == c_id and not (isinstance(c_info, dict) and c_info.get("plugin_id") == c_id):
                    emit({"ok": False, "code": "foreign", "message": f"Something else has the name {c_tool}. The app leaves it as it is."}, 3)
                cs = code_status(cp)
                if not cs or cs.get("code") not in ("set", "none") or (cs["code"] == "set" and not cs.get("id")):
                    emit({"ok": False, "code": "continuity", "message": "Could not verify current approval code status. Nothing was changed."}, 1)
                old_code_present = True
                old_code_status = cs

        # Check all link slots in ~/.local/bin and ~/bin.
        cmd_moves = []
        for lname, lfile in link_specs:
            ours_file = os.path.join(ours_dir, lfile)
            for tag, rel in (("local-bin", ".local/bin"), ("bin", "bin")):
                dir_p = os.path.join(HOME, rel)
                sym_err = check_no_symlink_parents(os.path.join(dir_p, lname))
                if sym_err:
                    emit({"ok": False, "code": "symlink_parent", "message": sym_err}, 1)
                src = os.path.join(dir_p, lname)
                if not os.path.lexists(src):
                    continue
                if os.path.islink(src) and os.readlink(src) == ours_file:
                    continue
                if os.path.isdir(src) and not os.path.islink(src):
                    emit({"ok": False, "code": "foreign", "message": f"Something else has the name {lname} in ~/{rel}. The app leaves it as it is."}, 3)
                # Only replace a known release. Never probe a foreign executable.
                identity = item_identity(src)
                candidate = src
                if (pid not in (q_id, c_id) and identity["type"] == "link" and outside
                        and old_root.startswith(HOME + "/") and not check_no_symlink_parents(old_root, True)):
                    old_file = os.path.join(old_root, lfile)
                    if identity["link_target"] in (old_file, os.path.relpath(old_file, dir_p)):
                        candidate = old_file
                if pid in (q_id, c_id) or file_token(candidate) not in cfg["known_commands"][lfile]:
                    emit({"ok": False, "code": "foreign", "message": f"The server already has its own {lname} command."}, 3)
                cmd_moves.append((src, f"{tag}-{lname}", identity))

        # Decide whether old_root is moved or kept (git / shared).
        kept_reason = ""
        move_old_root = False
        if outside:
            if not old_root.startswith(HOME + "/") or not os.path.isfile(os.path.join(old_root, "herdr-plugin.toml")):
                emit({"ok": False, "message": "The old plugin folder cannot be verified, so it was left alone."}, 1)
            sym_err = check_no_symlink_parents(old_root)
            if sym_err:
                emit({"ok": False, "code": "symlink_parent", "message": sym_err}, 1)
            if os.path.lexists(old_root) and os.path.normpath(old_root) != os.path.normpath(HOME):
                if os.path.islink(old_root):
                    if is_git(old_root):
                        kept_reason = "git"
                    else:
                        move_old_root = True
                elif os.path.isdir(old_root):
                    if is_git(old_root):
                        kept_reason = "git"
                    else:
                        allowed = set(all_files) | ALLOWED_EXTRA
                        if any(e not in allowed and not e.startswith("backup-") for e in os.listdir(old_root)):
                            kept_reason = "shared"
                        else:
                            move_old_root = True

        # Reserve unique private backup directory (0700) BEFORE any mutation!
        stamp = time.strftime("%Y%m%d-%H%M%S")
        backup_dir = tempfile.mkdtemp(prefix=f"{key}-{stamp}-", dir=REPLACED_BASE)
        os.chmod(backup_dir, 0o700)
        fsync_dir(REPLACED_BASE)
        journal_path = os.path.join(backup_dir, "journal.json")

        items = []
        where_lines = []
        for src, bname, identity in cmd_moves:
            dst = os.path.join(backup_dir, bname)
            items.append({"kind": "command", "src": src, "dst": dst, "identity": identity, "moved": False})
            where_lines.append(f"Moved from {src}")
        if bridge_link:
            dst = os.path.join(backup_dir, "original")
            items.append({"kind": "bridge_link", "src": ours_dir, "dst": dst, "identity": item_identity(ours_dir), "moved": False})
            where_lines.append(f"Moved from {ours_dir}")
        if move_old_root:
            dst = os.path.join(backup_dir, "original")
            items.append({"kind": "folder", "src": old_root, "dst": dst, "identity": item_identity(old_root), "moved": False})
            where_lines.append(f"Moved from {old_root}")
        # Also record any existing files in ours_dir that we will replace so rollback restores them identically!
        if not bridge_link and os.path.isdir(ours_dir):
            prev_dir = os.path.join(backup_dir, "ours-prev")
            for fname, _ in file_specs:
                src = os.path.join(ours_dir, fname)
                if os.path.lexists(src):
                    items.append({"kind": "file", "src": src, "dst": os.path.join(prev_dir, fname), "identity": item_identity(src), "moved": False})

        if items and not renameat2:
            emit({"ok": False, "message": "This server cannot safely back up the old plugin."}, 1)
        # Write where.txt and journal.json BEFORE first mutation!
        if where_lines:
            wpath = os.path.join(backup_dir, "where.txt")
            fdw = os.open(wpath, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            try:
                os.write(fdw, ("\n".join(where_lines) + "\n").encode("utf-8"))
                os.fsync(fdw)
            finally:
                os.close(fdw)

        planned_links = []
        for lname, lfile in link_specs:
            lp = os.path.join(HOME, ".local", "bin", lname)
            tgt = os.path.join(ours_dir, lfile)
            if not (os.path.islink(lp) and os.readlink(lp) == tgt):
                temp_link = os.path.join(stage_dir, ".link-" + lname)
                os.symlink(tgt, temp_link)
                planned_links.append({"path": lp, "target": tgt, "identity": item_identity(temp_link)})

        journal = {
            "v": 2,
            "plugin_key": key,
            "plugin_id": pid,
            "host": host,
            "phase": "planned",
            "backup_dir": backup_dir,
            "ours_dir": ours_dir,
            "stage_dir": stage_dir,
            "old_registered": old_reg,
            "old_root": old_root,
            "old_enabled": old_en,
            "created_ours_dir": not os.path.lexists(ours_dir) or bridge_link,
            "items": items,
            "planned_files": {fn: dict(item_identity(os.path.join(stage_dir, fn)), sha=sh) for fn, sh in file_specs},
            "planned_links": planned_links,
        }
        if not valid_journal(journal_path, journal):
            emit({"ok": False, "message": "The plugin paths could not be verified."}, 1)
        fsync_dir(stage_dir)
        write_json_atomic(journal_path, journal)

        def fail(step, msg):
            ok_rb, left = rollback(journal_path, journal, f"{step}: {msg}")
            if ok_rb:
                emit({"ok": False, "step": step, "restored": True, "message": f"{msg} Everything is again as it was."}, 1)
            emit({"ok": False, "step": step, "restored": False, "left": left, "journal": journal_path,
                  "message": f"{msg} Not all of it could be taken back: {'; '.join(left)}"}, 1)

        if key == "loop" and old_en:
            r = run_argv([herdr_path, "plugin", "disable", pid])
            if r.returncode != 0:
                fail("Stopping Loop", "Could not turn off Loop.")

        # ---- Phase 1: Move old copies (rechecking identity, refusing occupied destination) ----
        journal["phase"] = "moving_old"
        write_json_atomic(journal_path, journal)
        moved_external = False
        for item in journal["items"]:
            src, dst, ident = item["src"], item["dst"], item["identity"]
            if item["kind"] == "file" and os.path.basename(src) in observed and file_token(src) != observed[os.path.basename(src)]:
                fail("Moving old copy", "A file changed during the install.")
            if check_no_symlink_parents(src) or not same_identity(src, ident):
                fail("Moving old copy", f"{src} changed during the install.")
            if os.path.lexists(dst):
                fail("Moving old copy", f"Backup destination already exists: {dst}")
            os.makedirs(os.path.dirname(dst), mode=0o700, exist_ok=True)
            try:
                move_exclusive(src, dst)
            except OSError as e:
                fail("Moving old copy", f"Could not move {src}: {e}")
            item["moved"] = True
            if item["kind"] in ("command", "folder", "bridge_link"):
                moved_external = True
            write_json_atomic(journal_path, journal)

        fsync_dir(backup_dir)
        # ---- Phase 2: Place new files ----
        journal["phase"] = "placing_new"
        write_json_atomic(journal_path, journal)
        if os.path.islink(ours_dir):
            fail("Creating plugin folder", f"{ours_dir} is a symlink.")
        os.makedirs(ours_dir, exist_ok=True)
        for fname, _ in file_specs:
            src = os.path.join(stage_dir, fname)
            dst = os.path.join(ours_dir, fname)
            try:
                if file_token(src) != journal["planned_files"][fname]["sha"] or check_no_symlink_parents(dst):
                    fail("Replacing files", "A staged file or folder changed during the install.")
                os.link(src, dst, follow_symlinks=False)
                os.unlink(src)
            except OSError as e:
                fail("Replacing files", f"Could not place {fname}: {e}")
            if fname == answers_info or any(lf == fname for _, lf in link_specs):
                os.chmod(dst, 0o755)
            write_json_atomic(journal_path, journal)

        fsync_dir(ours_dir)
        fsync_dir(os.path.dirname(ours_dir))
        fsync_dir(stage_dir)
        # ---- Phase 3: Link commands in ~/.local/bin ----
        if link_specs:
            journal["phase"] = "linking_commands"
            write_json_atomic(journal_path, journal)
            lbin = os.path.join(HOME, ".local", "bin")
            os.makedirs(lbin, exist_ok=True)
            for lname, lfile in link_specs:
                lp = os.path.join(lbin, lname)
                tgt = os.path.join(ours_dir, lfile)
                if os.path.lexists(lp):
                    if os.path.islink(lp) and os.readlink(lp) == tgt:
                        continue
                    fail("Adding command", f"{lp} is occupied.")
                try:
                    os.link(os.path.join(stage_dir, ".link-" + lname), lp, follow_symlinks=False)
                except OSError as e:
                    fail("Adding command", f"Could not link {lp}: {e}")
                write_json_atomic(journal_path, journal)

            fsync_dir(lbin)
            fsync_dir(os.path.dirname(lbin))
        # ---- Phase 4: Register & restore enabled flag ----
        journal["phase"] = "registering"
        write_json_atomic(journal_path, journal)
        if host == "herdr":
            if check_no_symlink_parents(ours_dir, True):
                fail("Verifying files", "The plugin folder changed during installation.")
            for name, ident in journal["planned_files"].items():
                path = os.path.join(ours_dir, name)
                if not same_identity(path, ident) or file_token(path) != ident["sha"]:
                    fail("Verifying files", "A plugin file changed during installation.")
            r = run_argv([herdr_path, "plugin", "link", ours_dir])
            if r.returncode != 0:
                fail("Linking plugin", r.stderr.decode("utf-8", "replace").strip() or f"Could not link {pid}.")
            if keep_off:
                r = run_argv([herdr_path, "plugin", "disable", pid])
                if r.returncode != 0:
                    fail("Restoring plugin setting", r.stderr.decode("utf-8", "replace").strip() or "Could not keep plugin off.")
            else:
                r = run_argv([herdr_path, "plugin", "enable", pid])
                if r.returncode != 0:
                    fail("Enabling plugin", r.stderr.decode("utf-8", "replace").strip() or f"Could not enable {pid}.")
            cur, err = herdr_reg(herdr_path, pid)
            if err or not cur or not cur["installed"] or os.path.normpath(cur["root"]) != ours_dir or cur["enabled"] == keep_off:
                fail("Verifying registration", err or f"{pid} did not reach expected state.")
            if want_ver and cur["version"] and cur["version"] != want_ver:
                fail("Verifying registration", f"Installed version {cur['version']}, expected {want_ver}.")
        else:
            r = run_argv([hermes_bin(), "plugins", "validate", ours_dir], timeout=40)
            if r.returncode != 0:
                fail("Checking plugin", r.stderr.decode("utf-8", "replace").strip() or "Hermes rejected plugin files.")
            if not keep_off:
                r = run_argv([hermes_bin(), "plugins", "enable", "--no-allow-tool-override", pid], timeout=40)
                if r.returncode != 0:
                    fail("Enabling plugin", r.stderr.decode("utf-8", "replace").strip() or f"Could not enable {pid}.")
            cur, err = hermes_reg(pid)
            if err or not cur or not cur["installed"] or cur["enabled"] == keep_off:
                fail("Verifying registration", err or f"Hermes does not list {pid} in expected state.")

        # ---- Phase 5: Post-move verification on final paths ----
        journal["phase"] = "verifying"
        write_json_atomic(journal_path, journal)
        if host == "hermes" and want_ver and cur["version"] != want_ver:
            fail("Verifying registration", "Hermes reported a different plugin version.")
        if host == "herdr" and answers_info:
            info_root = cur["root"]
            sinfo, serr = script_info(info_root, answers_info, herdr_path)
            if serr:
                fail("Verifying plugin", serr)
            if key == "board" and old_board_store:
                if str((sinfo or {}).get("store_id") or "") != old_board_store:
                    fail("Checking the board", "The new copy does not open the same board.")

        if pid in (q_id, c_id):
            new_qp = find_tool(q_tool)
            if old_queue_present or pid == q_id:
                if not new_qp:
                    fail("Checking approval tools", "Approval queue command is missing after switch.")
                nq_info = tool_info(new_qp)
                if not (isinstance(nq_info, dict) and nq_info.get("plugin_id") == q_id):
                    fail("Checking approval tools", "Approval queue did not answer info with expected plugin_id.")
                new_q_store = queue_store(nq_info)
                if old_queue_store and new_q_store != old_queue_store:
                    fail("Checking approval tools", "Approval queue store changed after switch.")
            new_cp = find_tool(c_tool)
            if old_code_present or pid == c_id:
                if not new_cp:
                    fail("Checking approval tools", "Approval code command is missing after switch.")
                if pid == c_id:
                    nc_info = tool_info(new_cp)
                    if not (isinstance(nc_info, dict) and nc_info.get("plugin_id") == c_id):
                        fail("Checking approval tools", "Approval code tool did not answer info with expected plugin_id.")
                new_cs = code_status(new_cp)
                if new_cs is None:
                    fail("Checking approval tools", "Approval code tool did not answer status after switch.")
                if old_code_status and old_code_status.get("code") == "set":
                    if new_cs.get("code") != "set" or (old_code_status.get("id") and new_cs.get("id") != old_code_status.get("id")):
                        fail("Checking approval tools", "Approval code key readiness changed after switch.")

        # ---- Phase 6: Done ----
        if os.path.isdir(stage_dir) and not os.path.islink(stage_dir):
            shutil.rmtree(stage_dir, ignore_errors=True)
        journal["phase"] = "done"
        write_json_atomic(journal_path, journal)
        if host == "herdr" and want_init and cur.get("initialize"):
            try:
                r = run_argv([herdr_path, "plugin", "action", "invoke", "initialize", "--plugin", pid])
                ready = r.returncode == 0
            except Exception:
                ready = False
            if not ready:
                emit({"ok": False, "step": "Initializing plugin", "message": "Installed, first setup did not finish. Tap Install again."}, 1)
        kept_dir = backup_dir if moved_external else os.path.join(backup_dir, "ours-prev")
        rel_backup = "~/" + os.path.relpath(kept_dir, HOME) if items else ""
        emit({
            "ok": True,
            "version": cur.get("version") or want_ver,
            "enabled": cur.get("enabled", not keep_off),
            "root": cur.get("root", ours_dir),
            "kept": rel_backup,
            "initialized": bool(host == "herdr" and want_init and cur.get("initialize")),
            "kept_reason": kept_reason,
            "moved_any": moved_external,
        }, 0)
    except Exception:
        if "journal" in locals() and journal["phase"] not in ("done", "restored", "rollback_incomplete"):
            fail("Installing plugin", "The server could not finish the switch.")
        emit({"ok": False, "message": "The installation could not be verified. Refresh before retrying."}, 1)
    finally:
        os.close(fd)

mode = sys.argv[1]
if mode == "recover":
    do_recover(HERDR, sys.argv[4])
elif mode == "switch":
    cfg = json.loads(sys.argv[4])
    stage = os.path.join(REPLACED_BASE, ".stage-" + cfg["key"] + "-" + cfg["stage_id"])
    try:
        do_switch(cfg)
    finally:
        if os.path.isdir(stage) and not check_no_symlink_parents(stage, True):
            shutil.rmtree(stage, ignore_errors=True)
else:
    emit({"ok": False, "message": f"Unknown mode: {mode}"}, 1)
"""
}
