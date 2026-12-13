package app.mangahappiness.application.services

import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.models.MihonWorkIdentity

/** Groups exact upstream identities, explicit merges and evidence copied during a migration. */
internal fun groupMihonBackup(input: List<MihonWork>): List<List<MihonWork>> {
    val works = input.toMutableList()
    val identities = input.mapTo(mutableSetOf()) { MihonWorkIdentity(it.source, it.url) }
    for (work in input) {
        for (member in work.mergedWorks) {
            if (member.source != MIHON_MERGED_SOURCE && identities.add(member)) {
                works += MihonWork(member.source, member.url, work.title, favorite = false)
            }
        }
    }

    val parents = IntArray(works.size) { it }

    fun root(index: Int): Int {
        var current = index
        while (current != parents[current]) {
            parents[current] = parents[parents[current]]
            current = parents[current]
        }
        return current
    }

    fun join(
        first: Int,
        second: Int,
    ) {
        parents[root(second)] = root(first)
    }

    val byIdentity = mutableMapOf<MihonWorkIdentity, Int>()
    val byTracking = mutableMapOf<Pair<Int, Long>, MutableList<Int>>()
    works.forEachIndexed { index, work ->
        byIdentity.putIfAbsent(MihonWorkIdentity(work.source, work.url), index)?.let { join(it, index) }
        for (track in work.tracking) {
            if (track.mediaId > 0) byTracking.getOrPut(track.syncId to track.mediaId) { mutableListOf() }.add(index)
        }
    }
    for (entries in byTracking.values) {
        val identities = entries.distinctBy { works[it].let { work -> work.source to work.url } }
        // Two works from the same source can use the same tracker entry. That link is ambiguous.
        if (identities.distinctBy { works[it].source }.size != identities.size) continue
        val first = identities.first()
        identities.drop(1).forEach { join(first, it) }
    }
    works.forEachIndexed { index, work ->
        work.mergedWorks.forEach { member -> byIdentity[member]?.let { join(index, it) } }
    }

    // Replacing a work during migration keeps its library timestamp and unfavorites the old entry.
    // Require exactly one old and one new identity at that timestamp across different sources.
    val byAddedAt =
        input.indices
            .filter { input[it].dateAdded > 0 && input[it].source != MIHON_MERGED_SOURCE }
            .groupBy { input[it].dateAdded }
    for (entries in byAddedAt.values) {
        val favorites = entries.filter { input[it].favorite }.distinctBy { input[it].let { work -> work.source to work.url } }
        val retired = entries.filterNot { input[it].favorite }.distinctBy { input[it].let { work -> work.source to work.url } }
        val current = favorites.singleOrNull() ?: continue
        val old = retired.singleOrNull() ?: continue
        if (input[current].source != input[old].source) join(current, old)
    }
    return works.indices.groupBy(::root).values.map { indexes ->
        indexes
            .map(
                works::get,
            ).sortedWith(compareBy({ it.source == MIHON_MERGED_SOURCE }, { !it.favorite }, { -it.dateAdded.coerceAtLeast(0) }))
    }
}

// Komikku and TachiyomiSY's virtual source. Its work URLs name a group of real source identities.
internal const val MIHON_MERGED_SOURCE = 6969L
