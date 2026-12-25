package com.kodrix.zohaib.git

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class GitClientTest {
    private val root = Files.createTempDirectory("kodrix-git").toFile()
    @AfterTest fun cleanUp() { root.deleteRecursively() }

    private val identity = mapOf(
        "GIT_AUTHOR_NAME" to "T", "GIT_AUTHOR_EMAIL" to "t@example.com", "GIT_COMMITTER_NAME" to "T", "GIT_COMMITTER_EMAIL" to "t@example.com",
        "GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null"
    )
    private fun git(folder: File = root) = GitClient("git", folder, identity)
    private fun GitResult.must() = also { assertTrue(it.ok, it.error) }

    @Test fun readsARealRepository() {
        val git = git()
        git.run("init", "-b", "main").must()
        File(root, "a b.txt").writeText("1")
        File(root, "caf\u00e9.txt").writeText("1")
        fun status() = GitOutput.status(git.run("status", "--porcelain", "-z", "-uall").must().output)
        assertEquals(setOf("a b.txt", "caf\u00e9.txt"), status().map { it.path }.toSet())

        git.run("add", "-A", "--", "a b.txt").must()
        File(root, "a b.txt").writeText("2")
        assertEquals(listOf("A" to true, "M" to false), status().filter { it.path == "a b.txt" }.map { it.status to it.staged })

        git.run("commit", "-m", "First | one").must()
        assertEquals("First | one", GitOutput.log(git.run("log", GitOutput.LOG_FORMAT).must().output).single().message)

        git.run("add", "-A").must()
        git.run("commit", "-m", "Second").must()
        git.run("mv", "a b.txt", "c.txt").must()
        assertEquals(listOf(ChangedFile("c.txt", "R", true)), status())

        git.run("branch", "topic").must()
        assertEquals(listOf("main", "topic"), GitOutput.branches(git.run("branch", "-a", "--format=%(refname)").must().output))
    }

    @Test fun pushesToAndClonesFromARemote() {
        val remote = File(root, "remote.git").apply { mkdirs() }
        git(remote).run("init", "--bare", "-b", "main").must()
        val work = File(root, "work").apply { mkdirs() }
        val git = git(work)
        git.run("init", "-b", "main").must()
        File(work, "a.txt").writeText("1")
        git.run("add", "-A").must()
        git.run("commit", "-m", "one").must()
        git.run("remote", "add", "origin", remote.path).must()
        git.run("push", "-u", "origin", "main").must()
        git().run("clone", "--progress", remote.path, "copy").must()
        assertEquals("1", File(root, "copy/a.txt").readText())
    }

    @Test fun saysWhatWentWrong() {
        val result = git().run("status")
        assertFalse(result.ok)
        assertTrue(result.summary.startsWith("not a git repository"), result.summary)
        assertFalse(GitClient("/no/such/git", root, emptyMap()).run("status").ok)
    }

    @Test fun sendsTheLoginToItsOwnServerOnly() {
        val sent = GitClient.loginEnvironment(GitLogin("https://github.com", "u", "secret"))
        assertEquals("http.https://github.com/.extraHeader", sent["GIT_CONFIG_KEY_0"])
        assertFalse(sent.values.any { "secret" in it })
        assertEquals("https://github.com", GitClient.serverOf("https://github.com/a/b.git"))
        assertNull(GitClient.serverOf("http://github.com/a/b.git"))
        assertNull(GitClient.serverOf("git@github.com:a/b.git"))
    }

    @Test fun namesAndProgress() {
        for (url in listOf("https://x.com/a/repo.git", "https://x.com/a/repo/", "git@x.com:a/repo.git")) assertEquals("repo", GitClient.nameOf(url))
        assertEquals(40, GitOutput.clonePercent("Receiving objects:  50% (5/10)"))
        assertEquals(95, GitOutput.clonePercent("Resolving deltas: 100% (5/5), done."))
        assertNull(GitOutput.clonePercent("Cloning into 'x'..."))
    }
}
