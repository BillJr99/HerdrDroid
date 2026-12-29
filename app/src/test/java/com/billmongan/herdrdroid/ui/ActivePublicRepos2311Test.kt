package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivePublicRepos2311Test {
    @Test fun requestsRecentPushesOnlyFromGitHub() {
        recentRepositories("demo") {
            assertEquals("https://api.github.com/users/demo/repos?sort=pushed&direction=desc&per_page=100", it)
            "[]"
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            recentRepositories("../other") { error("Invalid account reached the network") }
        }
    }

    private fun entry(
        fullName: String?,
        pushedAt: String,
        privateRepo: Boolean = false,
        archived: Boolean = false,
        disabled: Boolean = false,
        fork: Boolean = false,
    ): String {
        val fields = mutableListOf(
            """"pushed_at":"$pushedAt"""",
            """"private":$privateRepo""",
            """"fork":$fork""",
            """"archived":$archived""",
            """"disabled":$disabled""",
        )
        if (fullName != null) fields += """"full_name":"$fullName""""
        return "{${fields.joinToString(",")}}"
    }

    private fun array(vararg entries: String) = "[${entries.joinToString(",")}]"

    @Test fun keepsPublicReposSortedByPushedDesc() {
        val json = array(
            entry("owner/middle", "2026-12-29T09:00:00Z"),
            entry("owner/oldest", "2026-12-29T08:00:00Z"),
            entry("owner/newest", "2026-12-29T10:00:00Z"),
        )
        assertEquals(
            listOf("owner/newest", "owner/middle", "owner/oldest"),
            activePublicRepos(json),
        )
    }

    @Test fun ignoresPrivateArchivedAndDisabled() {
        val json = array(
            entry("owner/kept", "2026-12-29T08:00:00Z"),
            entry("owner/secret", "2026-12-29T11:00:00Z", privateRepo = true),
            entry("owner/retired", "2026-12-29T11:00:00Z", archived = true),
            entry("owner/broken", "2026-12-29T11:00:00Z", disabled = true),
        )
        assertEquals(listOf("owner/kept"), activePublicRepos(json))
    }

    @Test fun ignoresInvalidSlugs() {
        val json = array(
            entry("owner/kept", "2026-12-29T08:00:00Z"),
            entry(null, "2026-12-29T11:00:00Z"),
            entry("", "2026-12-29T11:00:00Z"),
            entry("noslash", "2026-12-29T11:00:00Z"),
            entry("/repo", "2026-12-29T11:00:00Z"),
            entry("owner/", "2026-12-29T11:00:00Z"),
            entry("a/b/c", "2026-12-29T11:00:00Z"),
        )
        assertEquals(listOf("owner/kept"), activePublicRepos(json))
    }

    @Test fun dedupsCaseInsensitively() {
        val json = array(
            entry("Owner/Repo", "2026-12-29T08:00:00Z"),
            entry("owner/repo", "2026-12-29T10:00:00Z"),
        )
        val result = activePublicRepos(json)
        assertEquals(1, result.size)
        assertEquals(setOf("owner/repo"), result.map { it.lowercase() }.toSet())
    }

    @Test fun allowsForks() {
        val json = array(
            entry("owner/upstream", "2026-12-29T08:00:00Z"),
            entry("owner/picked", "2026-12-29T10:00:00Z", fork = true),
        )
        assertEquals(listOf("owner/picked", "owner/upstream"), activePublicRepos(json))
    }
}
