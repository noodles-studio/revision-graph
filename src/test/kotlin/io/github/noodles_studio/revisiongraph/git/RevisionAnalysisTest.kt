package io.github.noodles_studio.revisiongraph.git

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RevisionAnalysisTest {
    private val analysis = RevisionAnalysis(ProcessGitCommandRunner { "git" })

    @Test fun `stable ids match across commits without treating empty changes or similar titles as matches`() = repository {
        val ancestor = commit("shared", "initial")
        val a = commit("fix", "fix in development")
        val left = commit("left", "same subject")
        git("checkout", "-q", "-b", "other", ancestor)
        val b = commit("fix", "移植到发布分支")
        val extra = commit("right", "same subject")
        git("commit", "-q", "--allow-empty", "-m", "empty")
        val right = git("rev-parse", "HEAD")

        assertEquals(Divergence(listOf(ancestor), 2, 3), analysis.divergence(root, left, right) { false })
        val report = analysis.patches(root, left, right) { false }
        assertEquals(setOf(a, b), report.matched.map { it.hash }.toSet())
        assertEquals(1, report.uniquePairs.size)
        assertEquals(1, report.matchingIds.size)
        assertEquals(listOf(left), report.baseOnly.map { it.hash })
        assertEquals(listOf(extra), report.targetOnly.map { it.hash })
        assertEquals(listOf(right), report.empty.map { it.hash })
        assertEquals("移植到发布分支", report.matched.single { !it.base }.subject)
        assertEquals(listOf(left), analysis.patches(root, right, left) { false }.targetOnly.map { it.hash })
        assertEquals(right, git("rev-parse", "HEAD"))
        assertEquals("", git("status", "--porcelain"))
    }

    @Test fun `submodule pointers distinguish otherwise identical patches regardless of display settings`() = repository {
        val ancestor = commit("base", "initial")
        val pointer = commit("another", "another")
        fun branch(name: String, sha: String): String {
            git("checkout", "-qb", name, ancestor)
            root.resolve("config").writeText("same\n")
            git("add", "config")
            git("update-index", "--add", "--cacheinfo", "160000", sha, "sub")
            git("commit", "-qm", name)
            return git("rev-parse", "HEAD")
        }
        val a = branch("sideA", ancestor)
        val b = branch("sideB", pointer)
        for ((submodule, ignore) in listOf("log" to "none", "short" to "all")) {
            git("config", "diff.submodule", submodule)
            git("config", "diff.ignoreSubmodules", ignore)
            val report = analysis.patches(root, a, b) { false }
            assertTrue(report.matched.isEmpty())
            assertEquals(a, report.baseOnly.single().hash)
            assertEquals(b, report.targetOnly.single().hash)
        }
    }

    @Test fun `root patches remain comparable when Git hides root diffs`() = repository {
        val a = commit("a", "one")
        val b = git("commit-tree", "HEAD^{tree}", "-m", "another root")
        git("config", "log.showRoot", "false")
        val pair = analysis.patches(root, a, b) { false }.uniquePairs.single()
        assertEquals(setOf(a, b), setOf(pair.first, pair.second))
    }

    @Test fun `multiple best bases are preserved and merges do not become patch candidates`() = repository {
        val initial = commit("initial", "start")
        val a = commit("a", "one")
        git("checkout", "-q", "-b", "other", initial)
        val b = commit("b", "two")
        val tree = git("rev-parse", "HEAD^{tree}")
        val first = git("commit-tree", tree, "-p", a, "-p", b, "-m", "merge one")
        val second = git("commit-tree", tree, "-p", b, "-p", a, "-m", "merge two")
        val divergence = analysis.divergence(root, first, second) { false }
        assertEquals(setOf(a, b), divergence.mergeBases.toSet())
        assertEquals(1L, divergence.baseOnly)
        assertEquals(1L, divergence.targetOnly)
        assertTrue(analysis.patches(root, first, second) { false }.commits.isEmpty())
    }

    @Test fun `unrelated and identical histories differ from invalid revisions or cancellation`() = repository {
        val a = commit("a", "one")
        val b = git("commit-tree", "HEAD^{tree}", "-m", "another root")
        assertEquals(Divergence(emptyList(), 1, 1), analysis.divergence(root, a, b) { false })
        assertEquals(Divergence(listOf(a), 0, 0), analysis.divergence(root, a, a) { false })
        assertFailsWith<GitCommandException> { analysis.divergence(root, a, "0".repeat(40)) { false } }
        assertFailsWith<IllegalArgumentException> { analysis.patches(root, a, "--all") { false } }
        assertFailsWith<InterruptedException> { analysis.patches(root, a, b) { true } }
        assertFailsWith<InterruptedException> {
            ProcessGitCommandRunner { "git" }.runPipeline(root, listOf(listOf("hash-object", "--stdin"), listOf("patch-id", "--stable")),
                cancelled = { ++polls > 1 }, readOutput = { it.readBytes() })
        }
    }

    @Test fun `ambiguous equivalent patches stay grouped without speculative links`() {
        val report = PatchReport(listOf(
            PatchCommit("a", "", true, "id"),
            PatchCommit("b", "", true, "id"),
            PatchCommit("c", "", false, "id"),
        ))
        assertEquals(3, report.matched.size)
        assertTrue(report.uniquePairs.isEmpty())
    }

    private fun repository(test: Fixture.() -> Unit) {
        val root = Files.createTempDirectory("revision-graph-test")
        try {
            Fixture(root).apply {
                git("init", "-q")
                test()
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private class Fixture(val root: Path) {
        var polls = 0

        fun commit(file: String, title: String): String {
            root.resolve(file).writeText("line\n")
            git("add", file)
            git("commit", "-q", "-m", title)
            return git("rev-parse", "HEAD")
        }

        fun git(vararg args: String): String {
            val process = ProcessBuilder("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                "-c", "commit.gpgSign=false", *args).directory(root.toFile()).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            check(process.waitFor() == 0) { output }
            return output
        }
    }
}
