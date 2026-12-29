package com.billmongan.herdrdroid.tour

/**
 * How long each walk took, measured from the "passed" lines of run 52508994842 (docs/tour.md): the time of a scene's own
 * parts, without the set-up of a part. [spreadByTime] gives each part of a run about the same time, so that one long
 * scene does not make the whole tour wait for it. A walk that is not here yet counts as [DEFAULT_SECONDS] and spreads
 * evenly on its own; after a run, refresh its number from the .jsonl the part uploaded.
 */
internal object TourTimes {
    const val DEFAULT_SECONDS = 60

    /** A scene on the emulator: scene -> seconds. */
    val emulator: Map<String, Int> = mapOf(
        "advice-setting" to 246, "agent-menu" to 115, "approval" to 20, "ask-two" to 48, "cards-claude" to 59,
        "cards-others" to 53, "chat" to 46, "copy-a-code" to 58, "crash-offer" to 2, "display-formats" to 36,
        "drawer-hold" to 59, "first-start" to 55, "hard-use" to 94, "loop" to 28, "pages" to 157,
        "plugin-destinations" to 53, "plugins" to 180, "recommendations" to 69, "recommendations-while-busy" to 65,
        "release" to 10, "requests" to 52, "requests-with-a-code" to 74, "run-as-me" to 81,
        "screen-inventory" to 58, "settings" to 434, "split-job" to 85, "start-work" to 44,
        "structured-drafts" to 59, "trouble" to 50, "waiting" to 103,
    )

    /** A walk of [TourSizesTest]: "scene|size|letters" -> seconds. */
    val sizes: Map<String, Int> = mapOf(
        "agent-menu|320dp|1.0" to 167, "agent-menu|411dp|1.3" to 113, "agent-menu|411dp|2.0" to 192,
        "agent-menu|412dp|1.0" to 113, "agent-menu|wide|1.0" to 167, "approval|320dp|1.0" to 17,
        "approval|411dp|1.3" to 17, "approval|411dp|2.0" to 17, "approval|412dp|1.0" to 10,
        "approval|wide|1.0" to 17, "ask-two|320dp|1.0" to 43, "ask-two|411dp|1.3" to 25, "ask-two|411dp|2.0" to 25,
        "ask-two|412dp|1.0" to 25, "ask-two|wide|1.0" to 25, "cards-claude|320dp|1.0" to 54,
        "cards-claude|411dp|1.3" to 61, "cards-claude|411dp|2.0" to 60, "cards-claude|412dp|1.0" to 48,
        "cards-claude|wide|1.0" to 56, "cards-others|320dp|1.0" to 52, "cards-others|411dp|1.3" to 54,
        "cards-others|411dp|2.0" to 54, "cards-others|412dp|1.0" to 55, "cards-others|wide|1.0" to 61,
        "chat|320dp|1.0" to 63, "chat|411dp|1.3" to 46, "chat|411dp|2.0" to 55, "chat|412dp|1.0" to 46,
        "chat|wide|1.0" to 59, "copy-a-code|320dp|1.0" to 61, "crash-offer|320dp|1.0" to 2,
        "crash-offer|411dp|1.3" to 2, "crash-offer|411dp|2.0" to 2, "crash-offer|412dp|1.0" to 2,
        "crash-offer|wide|1.0" to 2, "display-formats|320dp|1.0" to 24, "display-formats|411dp|1.3" to 31,
        "display-formats|411dp|2.0" to 44, "display-formats|412dp|1.0" to 30, "display-formats|wide|1.0" to 31,
        "drawer-hold|320dp|1.0" to 55, "drawer-hold|411dp|1.3" to 50, "drawer-hold|411dp|2.0" to 69,
        "drawer-hold|412dp|1.0" to 51, "drawer-hold|wide|1.0" to 51, "first-start|320dp|1.0" to 59,
        "hard-use|320dp|1.0" to 75, "hard-use|411dp|1.3" to 74, "hard-use|411dp|2.0" to 76,
        "hard-use|412dp|1.0" to 76, "hard-use|wide|1.0" to 75, "loop|320dp|1.0" to 21, "loop|411dp|1.3" to 26,
        "loop|411dp|2.0" to 24, "loop|412dp|1.0" to 26, "loop|wide|1.0" to 27, "pages|320dp|1.0" to 170,
        "pages|411dp|1.3" to 145, "pages|411dp|2.0" to 177, "pages|412dp|1.0" to 147, "pages|wide|1.0" to 162,
        "plugin-destinations|320dp|1.0" to 49, "plugin-destinations|411dp|1.3" to 49,
        "plugin-destinations|411dp|2.0" to 51, "plugin-destinations|412dp|1.0" to 47,
        "plugin-destinations|wide|1.0" to 49, "plugins|320dp|1.0" to 174, "plugins|411dp|1.3" to 171,
        "plugins|411dp|2.0" to 191, "plugins|412dp|1.0" to 174, "plugins|wide|1.0" to 176,
        "recommendations|320dp|1.0" to 73, "recommendations|411dp|1.3" to 64, "recommendations|411dp|2.0" to 70,
        "recommendations|412dp|1.0" to 64, "recommendations|wide|1.0" to 65, "release|320dp|1.0" to 12,
        "release|411dp|1.3" to 10, "release|411dp|2.0" to 10, "release|412dp|1.0" to 10, "release|wide|1.0" to 10,
        "requests-with-a-code|320dp|1.0" to 86, "requests|320dp|1.0" to 45, "requests|411dp|1.3" to 61,
        "requests|411dp|2.0" to 50, "requests|412dp|1.0" to 40, "requests|wide|1.0" to 55,
        "run-as-me|320dp|1.0" to 69, "screen-inventory|320dp|1.0" to 57, "screen-inventory|411dp|1.3" to 59,
        "screen-inventory|411dp|2.0" to 58, "screen-inventory|412dp|1.0" to 59, "screen-inventory|wide|1.0" to 62,
        "settings|320dp|1.0" to 396, "settings|411dp|1.3" to 376, "settings|411dp|2.0" to 433,
        "settings|412dp|1.0" to 339, "settings|wide|1.0" to 383, "split-job|320dp|1.0" to 86,
        "split-job|wide|1.0" to 84, "start-work|320dp|1.0" to 43, "structured-drafts|320dp|1.0" to 73,
        "structured-drafts|411dp|1.3" to 57, "structured-drafts|411dp|2.0" to 67,
        "structured-drafts|412dp|1.0" to 46, "structured-drafts|wide|1.0" to 55, "waiting|320dp|1.0" to 98,
        "waiting|411dp|1.3" to 96, "waiting|411dp|2.0" to 119, "waiting|412dp|1.0" to 90, "waiting|wide|1.0" to 73,
    )
}

/**
 * Spreads [items] over [of] parts, each of about the same time, and returns those of part [at] (1-based): the heaviest
 * item goes to the least busy part, and a tie goes to the lowest part. Items that share a [scene] go to different
 * parts: two walks of one scene in one part hung the made-up computer's sshd in CI (run 51808830984, sizes part 14,
 * whose second agent-menu walk timed out on its last check). Every part computes the same answer from the same
 * list, so each item runs exactly once however many parts there are.
 */
internal fun <T> spreadByTime(items: List<T>, at: Int, of: Int, scene: (T) -> Any? = { null }, seconds: (T) -> Int): List<T> {
    val where = IntArray(items.size)
    val load = IntArray(of)
    val held = List(of) { mutableSetOf<Any>() }
    for (i in items.indices.sortedWith(compareByDescending<Int> { seconds(items[it]) }.thenBy { it })) {
        val key = scene(items[i])
        val free = if (key == null) load.indices.toList() else load.indices.filter { key !in held[it] }
        val part = free.minByOrNull { load[it] } ?: load.indices.minByOrNull { load[it] }!!
        load[part] += seconds(items[i])
        if (key != null) held[part].add(key)
        where[i] = part
    }
    return items.filterIndexed { i, _ -> where[i] == at - 1 }
}
