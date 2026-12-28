package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.shq
import kotlinx.coroutines.CancellationException

/*
 * 2.3.4: installs what a plugin needs from the server's own package manager, after a question that shows the command.
 * Every word of a command comes from the tables here. What a server says only chooses between them.
 */

/** A package manager the app knows. [install] is followed by package names; [update] fetches the package list. */
internal enum class PackageManager(
    val program: String, val python: String, val ps: String,
    val install: String, val byHand: String,
    /** Prints the version of Python that it would install, as "3 12". */
    val version: String,
    val update: String? = null,
) {
    /** Removes nothing and restarts no service, and waits two minutes for another install to end. */
    APT("apt-get", "python3", "procps",
        "env DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l apt-get -y -o DPkg::Lock::Timeout=120 --no-remove --no-upgrade --no-install-recommends install", "apt-get install",
        "apt-cache policy python3 | sed -n 's/^ *Candidate: *\\([0-9]*:\\)\\{0,1\\}\\([0-9][0-9]*\\)\\.\\([0-9][0-9]*\\).*/\\2 \\3/p'",
        update = "apt-get -o DPkg::Lock::Timeout=120 update"),
    DNF("dnf", "python3", "procps-ng", "dnf -y install", "dnf install", "dnf -q info python3 | $VERSION_LINE"),
    YUM("yum", "python3", "procps-ng", "yum -y install", "yum install", "yum -q info python3 | $VERSION_LINE"),
    PACMAN("pacman", "python", "procps-ng", "pacman -S --noconfirm --needed", "pacman -S", "pacman -Si python | $VERSION_LINE"),
    ZYPPER("zypper", "python3", "procps", "zypper --non-interactive install --no-recommends", "zypper install", "zypper --non-interactive info python3 | $VERSION_LINE"),
    /** With --no-cache it reads the current package list and keeps none. */
    APK("apk", "python3", "procps", "apk --no-cache add", "apk add", "apk --no-cache search -x python3 | sed -n 's/^python3-\\([0-9]*\\)\\.\\([0-9]*\\).*/\\1 \\2/p'");

    /** The package for [need]. Anything without one is refused. */
    fun packageFor(need: PluginNeed): String = when (need) {
        PluginNeed.PYTHON, PluginNeed.PYTHON_312, PluginNeed.PYTHON_USR -> python
        PluginNeed.PS -> ps
        PluginNeed.GIT -> "git"
        PluginNeed.HERMES, PluginNeed.QUEUE -> throw IllegalArgumentException("no package for ${need.key}")
    }
}

private const val VERSION_LINE = "sed -n 's/^Version *: *\\([0-9]*\\)\\.\\([0-9]*\\).*/\\1 \\2/p' | tail -n 1"

/** Whether a package can bring it. */
internal val PluginNeed.packaged: Boolean get() = this != PluginNeed.HERMES && this != PluginNeed.QUEUE

/** What an install of system software would run on one server. */
internal data class NeedsPlan(val manager: PackageManager, val needs: List<PluginNeed>, val sudo: Boolean) {
    val packages: List<String> = needs.map(manager::packageFor).distinct()
    private val asRoot = if (sudo) "sudo -n " else ""
    /** The command, word for word as it runs. */
    val command: String get() = "$asRoot${manager.install} ${packages.joinToString(" ")}"
    /** Runs first, and only when the server's package list is missing or out of date. */
    val update: String? get() = manager.update?.let { asRoot + it }
}

/** Where the install of what a plugin needs stands, for the dialog on the Plugins screen. */
internal sealed interface NeedsStep {
    /** [board]: what the Board's own setup offered then. A yes counts only for that. */
    data class Ask(val plan: NeedsPlan, val board: BoardSetupKind? = null) : NeedsStep
    /** The app can't do it. [command]: what you can run yourself. */
    data class ByHand(val why: String, val command: String? = null) : NeedsStep
    /** It is all there now: the plugin's own question comes next. */
    data object Ready : NeedsStep
}

private const val PASSWORD_NEEDED = 77
private const val PYTHON_TOO_OLD = 78
private const val LOOK_SECONDS = 60L
/** A slow server needs minutes for this. After it the app says that it does not know. */
private const val INSTALL_SECONDS = 900L
/** A login over SSH often lacks the folders where the package managers are. */
private const val SETUP_SH = "PATH=\"\$PATH:/usr/local/sbin:/usr/sbin:/sbin:/usr/bin:/bin\"; export PATH; LC_ALL=C; export LC_ALL; "

/** Says which package manager and which rights there are. It only looks. [python]: also which Python it would install. */
internal fun needsLookCommand(python: Boolean): String = "sh -c " + shq(SETUP_SH +
    "[ \"\$(uname -s)\" = Darwin ] && echo mac; [ \"\$(id -u)\" = 0 ] && echo root; " +
    "command -v sudo >/dev/null 2>&1 && { echo has-sudo; sudo -n true </dev/null >/dev/null 2>&1 && echo sudo; }; " +
    PackageManager.entries.joinToString("el") { m ->
        "if command -v ${m.program} >/dev/null 2>&1; then echo manager-${m.program}; " + if (python) "echo python \$({ ${m.version}; } </dev/null 2>/dev/null); " else ""
    } + "fi; echo look-end") + " # needs-look"

/**
 * Runs [plan]: checks the right to do it once more, and at the end prints only the last lines and where python3 is. The
 * output is held back on the server, so a lost connection or the end of the wait does not stop the package manager halfway.
 */
internal fun needsInstallCommand(plan: NeedsPlan): String {
    val m = plan.manager
    val update = plan.update
    return "sh -c " + shq(SETUP_SH + "trap '' HUP; " +
        (if (plan.sudo) "sudo -n true </dev/null >/dev/null 2>&1 || exit $PASSWORD_NEEDED; " else "") +
        "i() { ${plan.command} </dev/null 2>&1; }; n=; " +
        (if (update == null) "" else "for p in ${plan.packages.joinToString(" ")}; do case \"\$(apt-cache policy \"\$p\" 2>/dev/null)\" in *'Candidate: '[0-9]*) ;; *) n=1;; esac; done; " +
            "[ -z \"\$n\" ] || o=\$($update </dev/null 2>&1); ") +
        // The list may be new now, so the version is read here again.
        (if (PluginNeed.PYTHON_312 in plan.needs) "set -- \$({ ${m.version}; } </dev/null 2>/dev/null); [ \"\${1:-0}\" -gt 3 ] || { [ \"\${1:-0}\" -eq 3 ] && [ \"\${2:-0}\" -ge 12 ]; } || exit $PYTHON_TOO_OLD; " else "") +
        "o=\$(i); r=\$?; " +
        (if (update == null) "" else "if [ \$r -ne 0 ] && [ -z \"\$n\" ]; then case \"\$o\" in *'Unable to fetch'*|*'Failed to fetch'*) o=\$($update </dev/null 2>&1); o=\$(i); r=\$?;; esac; fi; ") +
        "printf '%s\\n' \"\$o\" | tail -n 4; echo \"python-at \$(command -v python3)\"; exit \$r") + " # needs-install"
}

private val PYTHON_VERSION = Regex("""^python (\d{1,3}) (\d{1,3})$""")
private val PYTHON_AT = Regex("""^python-at (/[A-Za-z0-9_./+-]{1,200})$""")

/** What a look ([out]) allows for [needs] on [server], or null when it is not whole. [oldPython]: python3 is there, and is older than 3.12. */
internal fun needsStep(out: String, needs: List<PluginNeed>, server: String, oldPython: Boolean): NeedsStep? {
    val said = out.lines().map { it.trim() }
    if ("look-end" !in said) return null
    if ("mac" in said) return NeedsStep.ByHand("The app installs no system software on macOS. Run this on $server yourself, then tap Check again.", listOfNotNull(
        "xcode-select --install".takeIf { PluginNeed.PYTHON_USR in needs || PluginNeed.GIT in needs },
        "brew install python".takeIf { PluginNeed.PYTHON_312 in needs || PluginNeed.PYTHON in needs && PluginNeed.PYTHON_USR !in needs }).joinToString("\n"))
    if (oldPython) return NeedsStep.ByHand("The python3 on $server is older than 3.12, which this plugin needs. The app never replaces a server's own Python.")
    val m = PackageManager.entries.firstOrNull { "manager-${it.program}" in said }
        ?: return NeedsStep.ByHand("The app doesn't know the package manager of $server. Install ${needs.map(PackageManager.APT::packageFor).distinct().joinToString(" and ")} there yourself, then tap Check again.")
    val version = said.firstNotNullOfOrNull { PYTHON_VERSION.find(it) }?.destructured?.let { (a, b) -> a.toInt() to b.toInt() }
    if (PluginNeed.PYTHON_312 in needs && version != null && (version.first < 3 || version.first == 3 && version.second < 12))
        return NeedsStep.ByHand(tooOld(server, "${version.first}.${version.second}"))
    val plan = NeedsPlan(m, needs, sudo = "root" !in said)
    return if (plan.sudo && "sudo" !in said) byHand(plan, server, "has-sudo" in said) else NeedsStep.Ask(plan)
}

private fun tooOld(server: String, version: String?) =
    "The package manager of $server has ${version?.let { "Python $it" } ?: "no Python 3.12 or newer"}. This plugin needs Python 3.12 or newer, so the app installs nothing."

private fun byHand(plan: NeedsPlan, server: String, sudo: Boolean) = NeedsStep.ByHand(
    (if (sudo) "sudo on $server asks for a password, which the app never asks for or keeps. Run this in a terminal there" else "$server has no sudo for this login. Run this there as root") + ", then tap Check again.",
    (if (sudo) "sudo " else "") + "${plan.manager.byHand} ${plan.packages.joinToString(" ")}")

/** Looks at how [needs] could get on the server. Null: it did not answer. */
internal suspend fun Herdr.lookForNeeds(needs: List<PluginNeed>, server: String, connection: Any): NeedsStep? {
    // Without PYTHON beside it, a python3 is there and only its version is wrong.
    val oldPython = PluginNeed.PYTHON_312 in needs && PluginNeed.PYTHON !in needs
    return needsStep(now(needsLookCommand(PluginNeed.PYTHON_312 in needs), connection, LOOK_SECONDS).out, needs, server, oldPython)
}

/** How an install of system software ended. The look at the server after it says whether the plugin has what it needs. */
internal sealed interface NeedsResult {
    /** [error]: what the package manager said when it failed. [python]: where python3 is now. */
    data class Ended(val error: String?, val python: String?) : NeedsResult
    data class Refused(val step: NeedsStep.ByHand) : NeedsResult
    /** The connection broke or the time was up: it may be done, may still run, or may never have started. */
    data object Unknown : NeedsResult
}

/** Runs [plan] once. */
internal suspend fun Herdr.installNeeds(plan: NeedsPlan, server: String, connection: Any, seconds: Long = INSTALL_SECONDS): NeedsResult {
    val command = needsInstallCommand(plan)
    // A signal at the end of the wait could stop the package manager halfway.
    val r = try { commands?.immediate(command, seconds, connection) ?: transport.execNow(command, seconds, connection, null, leaveRunning = true) } catch (e: CancellationException) { throw e } catch (_: Exception) { return NeedsResult.Unknown }
    return when {
        r.exit == NO_CHANNEL -> NeedsResult.Ended("The server had no free channel, so nothing ran. Try again.", null)
        r.exit < 0 -> NeedsResult.Unknown
        plan.sudo && r.exit == PASSWORD_NEEDED -> NeedsResult.Refused(byHand(plan, server, true))
        r.exit == PYTHON_TOO_OLD -> NeedsResult.Refused(NeedsStep.ByHand(tooOld(server, null)))
        else -> {
            val lines = r.out.lines()
            NeedsResult.Ended(if (r.exit == 0) null else r.copy(out = lines.filterNot { it.startsWith("python-at") }.joinToString("\n")).said("The package manager failed"),
                lines.firstNotNullOfOrNull { PYTHON_AT.find(it.trim()) }?.groupValues?.get(1))
        }
    }
}

/** The one question before an install of system software; [plugin] is the text about the plugin itself. */
internal fun needsConfirmation(label: String, plan: NeedsPlan, server: String, plugin: String): String = listOfNotNull(
    "The $label plugin needs software that is not on $server: ${plan.packages.joinToString(" and ")}. After Install the app runs this there, ${if (plan.sudo) "with sudo" else "as root"}:",
    plan.command,
    plan.update?.let { "Only if the server's package list is missing or out of date, it also runs:\n\n$it" },
    "This changes the whole server and not only your account. It can take some minutes. The app checks the result, and then installs the plugin by itself:",
    plugin,
).joinToString("\n\n")
