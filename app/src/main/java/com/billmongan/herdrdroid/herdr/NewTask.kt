package com.billmongan.herdrdroid.herdr

/**
 * 2.3.2 New task: a goal becomes a separate working copy, an agent in it, a board card and a first message.
 * Pure text here; [Herdr] runs the two commands.
 */

/** The working copy's folder and branch name: the goal's letters and digits joined by dashes. */
internal fun taskSlug(goal: String): String =
    goal.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-').ifEmpty { "task" }

/** The agent's first message: the goal, "Done when" if given, then the request to say so. Nothing else. */
internal fun taskMessage(goal: String, doneWhen: String): String = listOfNotNull(
    goal.trim(), doneWhen.trim().takeIf { it.isNotEmpty() }?.let { "Done when: $it" }, "Say so when it is done.",
).joinToString("\n")

internal fun taskCardTitle(goal: String): String = goal.trim().lineSequence().first().trim().take(80)

/** What the folder is. [Repo.name] is free beside the repository both as a folder and as a branch. */
internal sealed interface GitFolder {
    /** [sub]: the chosen folder inside the repository, when the commit has it; empty at the top. [dirty]: uncommitted changes. */
    data class Repo(val top: String, val head: String, val name: String, val sub: String = "", val dirty: Boolean = false) : GitFolder {
        /** Where the working copy goes: beside the repository. */
        val path: String get() = top.substringBeforeLast('/') + "/" + name
        /** Where the agent starts: the same folder inside the copy. */
        val startIn: String get() = if (sub.isEmpty()) path else "$path/$sub"
    }
    data class No(val why: String) : GitFolder
}

/** A read only look at [folder] (already shell quoted). [slug] has only letters, digits and dashes. */
internal fun gitFolderCommand(folder: String, slug: String): String {
    val name = shq(slug)
    return "command -v git >/dev/null 2>&1 || { echo NOGIT; exit 0; }\n" +
        "cd -- $folder 2>/dev/null || { echo MISSING; exit 0; }\n" +
        "top=$(git rev-parse --show-toplevel 2>/dev/null) && [ -n \"\$top\" ] || { echo NOTREPO; exit 0; }\n" +
        // A copy beside a submodule would land inside the repository that holds it.
        "[ -z \"$(git rev-parse --show-superproject-working-tree 2>/dev/null)\" ] || { echo SUBMODULE; exit 0; }\n" +
        "head=$(git rev-parse --verify -q 'HEAD^{commit}') || { echo NOCOMMIT; exit 0; }\n" +
        "parent=$(dirname -- \"\$top\")\n" +
        "i=1; name=$name\n" +
        "while [ -e \"\$parent/\$name\" ] || [ -L \"\$parent/\$name\" ] || git show-ref --verify --quiet \"refs/heads/\$name\" ||\n" +
        "    git worktree list --porcelain | grep -qxF \"worktree \$parent/\$name\"; do\n" +
        "  i=$((i+1)); [ \"\$i\" -le 99 ] || { echo NONAME; exit 0; }; name=$name-\$i\n" +
        "done\n" +
        "sub=$(git rev-parse --show-prefix); sub=\${sub%/}\n" +
        "[ -z \"\$sub\" ] || [ \"$(git cat-file -t \"\$head:\$sub\" 2>/dev/null)\" = tree ] || sub=\n" +
        "dirty=; [ -z \"$(GIT_OPTIONAL_LOCKS=0 git status --porcelain 2>/dev/null | head -n 1)\" ] || dirty=dirty\n" +
        "printf 'GIT\\n%s\\n%s\\n%s\\n%s\\n%s\\n' \"\$top\" \"\$head\" \"\$sub\" \"\$dirty\" \"\$name\""
}

internal fun parseGitFolder(out: String): GitFolder {
    val lines = out.trimEnd('\n').lines()
    if (lines.size == 6 && lines[0] == "GIT") return GitFolder.Repo(lines[1], lines[2], lines[5], lines[3], lines[4] == "dirty")
    return GitFolder.No(when (lines.firstOrNull()) {
        "NOGIT" -> "Git is not installed on the server."
        "MISSING" -> "That folder is not there."
        "NOTREPO" -> "That folder is not in a git repository."
        "SUBMODULE" -> "That folder is in a submodule."
        "NOCOMMIT" -> "That repository has no commit yet."
        "NONAME" -> "Too many working copies already have this name."
        else -> "The folder could not be checked."
    })
}

private const val LEFT_FOLDER = "LEFT-FOLDER"
private const val LEFT_BRANCH = "LEFT-BRANCH"

/**
 * A new branch at [GitFolder.Repo.head] in a new working copy. `mkdir` fails on anything already there, so an existing
 * folder is never used; nothing is forced and nothing is removed.
 */
internal fun addWorkingCopyCommand(repo: GitFolder.Repo): String {
    val path = shq(repo.path)
    val ref = shq("refs/heads/" + repo.name)
    return "cd -- ${shq(repo.top)} || exit 1\n" +
        "if git show-ref --verify --quiet $ref; then echo 'A branch with that name is already there.' >&2; exit 3; fi\n" +
        "mkdir -- $path || { echo 'Something is already at that path.' >&2; exit 3; }\n" +
        "git worktree add -b ${shq(repo.name)} -- $path ${shq(repo.head)} 1>&2 || {\n" +
        "  s=$?; [ -e $path ] && echo $LEFT_FOLDER; git show-ref --verify --quiet $ref && echo $LEFT_BRANCH; exit \$s; }"
}

/** What a failed [addWorkingCopyCommand] left behind, in words; empty when nothing. */
internal fun workingCopyLeft(out: String, repo: GitFolder.Repo): String {
    val lines = out.lines().map { it.trim() }
    return listOfNotNull(
        "the folder ${repo.path}".takeIf { LEFT_FOLDER in lines },
        "the branch ${repo.name}".takeIf { LEFT_BRANCH in lines },
    ).joinToString(" and ")
}
