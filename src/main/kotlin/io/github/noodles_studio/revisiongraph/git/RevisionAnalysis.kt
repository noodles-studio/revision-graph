package io.github.noodles_studio.revisiongraph.git

import java.nio.file.Path

internal data class Divergence(val mergeBases: List<String>, val baseOnly: Long, val targetOnly: Long)

internal data class PatchCommit(val hash: String, val subject: String, val base: Boolean, val patchId: String?)

internal data class PatchReport(val commits: List<PatchCommit>) {
    private fun ids(base: Boolean) = commits.mapNotNullTo(hashSetOf()) { if (it.base == base) it.patchId else null }

    val matchingIds = ids(true) intersect ids(false)
    val matched = commits.filter { it.patchId in matchingIds }.sortedBy { it.patchId }
    val baseOnly = commits.filter { it.base && it.patchId != null && it.patchId !in matchingIds }
    val targetOnly = commits.filter { !it.base && it.patchId != null && it.patchId !in matchingIds }
    val empty = commits.filter { it.patchId == null }

    // A repeated patch can have several candidates. Do not imply an arbitrary one-to-one mapping.
    val uniquePairs = matched.groupBy { it.patchId }.values.mapNotNull { group ->
        if (group.size == 2) group[0].hash to group[1].hash else null
    }
}

internal class RevisionAnalysis(private val runner: ProcessGitCommandRunner) {
    fun divergence(root: Path, base: String, target: String, cancelled: () -> Boolean): Divergence {
        require(isHash(base) && isHash(target))
        val ancestors = try {
            runner.run(root, listOf("merge-base", "--all", base, target), cancelled) {
                it.readLimitedText(64 * 1024)
            }.trim().lines().also { hashes -> require(hashes.all(::isHash)) }
        } catch (e: GitCommandException) {
            // An unrelated pair returns status 1. Other failures must not be presented as unrelated histories.
            if (e.exitCode != 1) throw e
            emptyList()
        }
        val counts = runner.run(root, listOf("rev-list", "--left-right", "--count", "$base...$target", "--"), cancelled) {
            it.readLimitedText(128)
        }.trim().split('\t').map(String::toLong)
        require(counts.size == 2 && counts.all { it >= 0 })
        return Divergence(ancestors, counts[0], counts[1])
    }

    fun patches(root: Path, base: String, target: String, cancelled: () -> Boolean): PatchReport {
        require(isHash(base) && isHash(target))
        val log = listOf("log", "--no-merges", "--no-notes", "--no-show-signature", "--no-color")
        val range = listOf("$base...$target", "--")
        val metadata = log + listOf("--left-right", "--format=%m%H%x00%s", "-z") + range
        val commits = runner.run(root, metadata, cancelled) { input ->
            buildList {
                NulRecordParser(2).parse(input, cancelled) { (marked, subject) ->
                    require(marked.first() in "<>" && isHash(marked.drop(1)))
                    add(PatchCommit(marked.drop(1), subject, marked.first() == '<', null))
                }
            }
        }
        if (commits.isEmpty()) return PatchReport(emptyList())

        // patch-id needs gitlink changes as ordinary diff hunks, regardless of the user's display settings.
        val diff = log + listOf(
            "--format=commit %H", "-p", "--full-index", "--no-ext-diff", "--no-textconv", "--no-renames", "--no-relative",
            "--submodule=short", "--ignore-submodules=none", "--root",
        ) + range
        val commands = listOf(diff, listOf("patch-id", "--stable"))
        val ids = runner.runPipeline(root, commands, cancelled) { input ->
            buildMap {
                input.bufferedReader().forEachLine { line ->
                    if (cancelled()) throw InterruptedException()
                    val (patch, hash) = line.split(' ')
                    require(isHash(patch) && isHash(hash) && size < commits.size)
                    require(put(hash, patch) == null)
                }
            }
        }
        val result = commits.map { it.copy(patchId = ids[it.hash]) }
        require(result.count { it.patchId != null } == ids.size)
        return PatchReport(result)
    }

    private fun isHash(value: String) = (value.length == 40 || value.length == 64) && value.all { it in '0'..'9' || it in 'a'..'f' }
}
