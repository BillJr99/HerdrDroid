package com.billmongan.herdrdroid.tour

/**
 * How long each walk took, measured from the "passed" lines of run 51766783158 (docs/tour.md): the time of a scene's own
 * parts, without the set-up of a part. [spreadByTime] gives each part of a run about the same time, so that one long
 * scene does not make the whole tour wait for it. A walk that is not here yet counts as [DEFAULT_SECONDS] and spreads
 * evenly on its own; after a run, refresh its number from the .jsonl the part uploaded.
 */
internal object TourTimes {
    const val DEFAULT_SECONDS = 60

    /** A scene on the emulator: scene -> seconds. */
    val emulator: Map<String, Int> = mapOf(
        "advice-setting" to 224, "agent-menu" to 124, "approval" to 20, "ask-two" to 49, "cards-claude" to 43,
        "cards-others" to 51, "chat" to 52, "copy-a-code" to 65, "drawer-hold" to 56, "first-start" to 63,
        "hard-use" to 94, "pages" to 152, "plugins" to 175, "recommendations" to 87, "recommendations-while-busy" to 85,
        "requests" to 42, "requests-with-a-code" to 64, "run-as-me" to 68, "settings" to 427, "start-work" to 43,
        "structured-drafts" to 90,
        "trouble" to 46, "waiting" to 72,
    )

    /** A walk of [TourSizesTest]: "scene|size|letters" -> seconds. */
    val sizes: Map<String, Int> = mapOf(
        "agent-menu|320dp|1.0" to 167, "agent-menu|411dp|1.3" to 112, "agent-menu|411dp|2.0" to 190,
        "agent-menu|412dp|1.0" to 113, "agent-menu|wide|1.0" to 165,
        "approval|320dp|1.0" to 17, "approval|411dp|1.3" to 17, "approval|411dp|2.0" to 18, "approval|412dp|1.0" to 10,
        "approval|wide|1.0" to 18,
        "ask-two|320dp|1.0" to 43, "ask-two|411dp|1.3" to 26, "ask-two|411dp|2.0" to 26, "ask-two|412dp|1.0" to 26,
        "ask-two|wide|1.0" to 26,
        "cards-claude|320dp|1.0" to 40, "cards-claude|411dp|1.3" to 41, "cards-claude|411dp|2.0" to 42,
        "cards-claude|412dp|1.0" to 33, "cards-claude|wide|1.0" to 42,
        "cards-others|320dp|1.0" to 53, "cards-others|411dp|1.3" to 51, "cards-others|411dp|2.0" to 55,
        "cards-others|412dp|1.0" to 49, "cards-others|wide|1.0" to 56,
        "chat|320dp|1.0" to 63, "chat|411dp|1.3" to 47, "chat|411dp|2.0" to 56, "chat|412dp|1.0" to 46,
        "chat|wide|1.0" to 70,
        "copy-a-code|320dp|1.0" to 59,
        "drawer-hold|320dp|1.0" to 59, "drawer-hold|411dp|1.3" to 52, "drawer-hold|411dp|2.0" to 55,
        "drawer-hold|412dp|1.0" to 52, "drawer-hold|wide|1.0" to 52,
        "first-start|320dp|1.0" to 56,
        "hard-use|320dp|1.0" to 75, "hard-use|411dp|1.3" to 92, "hard-use|411dp|2.0" to 77, "hard-use|412dp|1.0" to 77,
        "hard-use|wide|1.0" to 77,
        "pages|320dp|1.0" to 162, "pages|411dp|1.3" to 141, "pages|411dp|2.0" to 171, "pages|412dp|1.0" to 142,
        "pages|wide|1.0" to 159,
        "plugins|320dp|1.0" to 170, "plugins|411dp|1.3" to 166, "plugins|411dp|2.0" to 174, "plugins|412dp|1.0" to 185,
        "plugins|wide|1.0" to 182,
        "recommendations|320dp|1.0" to 65, "recommendations|411dp|1.3" to 91, "recommendations|411dp|2.0" to 66,
        "recommendations|412dp|1.0" to 73, "recommendations|wide|1.0" to 65,
        "requests|320dp|1.0" to 70, "requests|411dp|1.3" to 56, "requests|411dp|2.0" to 52, "requests|412dp|1.0" to 44,
        "requests|wide|1.0" to 57,
        "requests-with-a-code|320dp|1.0" to 86,
        "run-as-me|320dp|1.0" to 77,
        "settings|320dp|1.0" to 378, "settings|411dp|1.3" to 375, "settings|411dp|2.0" to 421, "settings|412dp|1.0" to 355,
        "settings|wide|1.0" to 357,
        "start-work|320dp|1.0" to 42,
        "waiting|320dp|1.0" to 68, "waiting|411dp|1.3" to 63, "waiting|411dp|2.0" to 72, "waiting|412dp|1.0" to 88,
        "waiting|wide|1.0" to 64,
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
