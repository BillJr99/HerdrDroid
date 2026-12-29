package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.board.*
import org.json.JSONArray
import org.json.JSONObject

internal const val APP_REPO = "BillJr99/HerdrDroid"
private val slug = Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")
private val github = Regex("""(?i)https://github[.]com/([a-z0-9-]+/[a-z0-9_.-]+)(?:[/?#].*)?""")
private val appCard = Regex("""hd[0-9]+-.+""")

private fun validRepo(name: String) = slug.matches(name) && name.substringAfter('/') !in setOf(".", "..")

internal data class DashboardCard(val server: String, val card: BoardCard)

private val projectWord = Regex("[A-Za-z0-9_.-]+")
private val projectPrefixes = mapOf("lode" to "lodestone", "bwu" to "betterwebui")

internal fun dashboardCards(
    boards: Map<String, BoardServer>,
    catalog: List<String> = emptyList(),
): Map<String, List<DashboardCard>> {
    val projects = (catalog + APP_REPO).distinctBy { it.lowercase() }
        .groupBy { it.substringAfter('/').lowercase() }.mapValues { it.value.singleOrNull() }
    val result = sortedMapOf<String, MutableList<DashboardCard>>(String.CASE_INSENSITIVE_ORDER)
    for ((server, board) in boards) {
        if (!board.loaded || !board.available || board.replaced) continue
        for (card in board.cards.values) {
            val extra = card.data.optJSONObject("extra")
            val fields = listOfNotNull(card.data.string("repo"), card.data.string("repository"),
                extra?.string("repo"), extra?.string("repository"))
            val links = card.data.strings("links").mapNotNull { github.matchEntire(it)?.groupValues?.get(1) }
            val names = fields + links
            val repos = names.mapNotNull { name ->
                (github.matchEntire(name)?.groupValues?.get(1) ?: name).removeSuffix(".git").takeIf(::validRepo)
            }.distinctBy { it.lowercase() }
            val matches = when {
                repos.size == 1 -> repos
                // Explicit project links can share a card. Mixed issue or PR references remain ambiguous.
                repos.size > 1 && fields.isEmpty() && card.data.strings("links").all { link ->
                    repos.any { link.trimEnd('/').equals("https://github.com/$it", true) }
                } -> repos
                names.isNotEmpty() || card.data.strings("links").isNotEmpty() -> continue
                appCard.matches(card.id) -> listOf(APP_REPO)
                else -> {
                    val prefix = card.id.substringBefore('-').lowercase()
                    val byId = projects[projectPrefixes[prefix] ?: prefix]
                    if (byId != null) listOf(byId)
                    else projectWord.findAll(card.title).mapNotNull {
                        projects[it.value.trimEnd('.').lowercase()]
                    }.distinct().toList()
                }
            }
            for (repo in matches) result.getOrPut(repo) { mutableListOf() }.add(DashboardCard(server, card))
        }
    }
    return result
}

internal data class DashboardEvidence(val release: String? = null, val ci: String? = null)

/** Only an explicit tap requests public metadata. Board text never supplies a host or query. */
internal fun readDashboard(repo: String, get: (String) -> String): DashboardEvidence {
    require(validRepo(repo))
    fun read(path: String) = runCatching { JSONObject(get("https://api.github.com/repos/$repo/$path")) }.getOrNull()
    val release = read("releases/latest")?.string("tag_name")?.takeIf { it.isNotBlank() }
    val run = read("actions/runs?per_page=1")?.optJSONArray("workflow_runs")?.optJSONObject(0)
    val status = run?.string("conclusion") ?: run?.string("status")
    val ci = status?.takeIf { it.isNotBlank() }?.let {
        listOfNotNull(run?.string("name"), run?.string("head_branch"), run?.string("head_sha")?.take(8), it).joinToString(" · ")
    }
    return DashboardEvidence(release, ci)
}

internal fun activePublicRepos(json: String): List<String> {
    val repos = JSONArray(json)
    return (0 until repos.length()).mapNotNull { repos.optJSONObject(it) }
        .sortedByDescending { it.string("pushed_at") }.mapNotNull { item ->
        if (item.optBoolean("private") || item.optBoolean("archived") || item.optBoolean("disabled")) null
        else item.string("full_name")?.takeIf(::validRepo)
    }.distinctBy { it.lowercase() }
}

internal fun recentRepositories(owner: String, get: (String) -> String): List<String> {
    require(Regex("[a-zA-Z0-9-]{1,39}").matches(owner))
    return activePublicRepos(get("https://api.github.com/users/$owner/repos?sort=pushed&direction=desc&per_page=100"))
}
