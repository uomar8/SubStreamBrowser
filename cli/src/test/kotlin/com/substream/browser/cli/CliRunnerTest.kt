package com.substream.browser.cli

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CliRunnerTest {

    @Test fun selfTest_passesAllCoreModules() {
        val lines = mutableListOf<String>()
        val code = CliRunner.run(arrayOf("self-test")) { lines += it }
        assertEquals("self-test output:\n${lines.joinToString("\n")}", 0, code)
        assertTrue(lines.any { it.contains("failed=0") })
    }

    @Test fun sim_runsAllModes() {
        val lines = mutableListOf<String>()
        val code = CliRunner.run(arrayOf("sim", "all")) { lines += it }
        assertEquals(0, code)
        assertTrue(lines.any { it.startsWith("SIM buffer") })
        assertTrue(lines.any { it.startsWith("SIM pipeline") })
        assertTrue(lines.any { it.startsWith("SIM vad") })
    }

    @Test fun inspect_readsSampleSubtitleFile() {
        val tmp = Files.createTempFile("sub-inspect-", ".srt").toFile()
        try {
            tmp.writeText("1\n00:00:01,000 --> 00:00:03,000\nHello https://example.com/?token=secret\n")
            val lines = mutableListOf<String>()
            val code = CliRunner.run(arrayOf("inspect", tmp.absolutePath)) { lines += it }
            assertEquals(0, code)
            assertTrue(lines.any { it.contains("containsSensitiveOrUrl=true") })
            assertTrue(lines.none { it.contains("token=secret") })
        } finally {
            tmp.delete()
        }
    }

    @Test fun validate_detectsCleanDirectory() {
        val dir = Files.createTempDirectory("cli-val-").toFile()
        try {
            dir.resolve("Sample.kt").writeText("fun ok(x: String?): Int = x?.length ?: 0\n")
            val lines = mutableListOf<String>()
            val code = CliRunner.run(arrayOf("validate", dir.absolutePath)) { lines += it }
            assertEquals(0, code)
            assertTrue(lines.any { it.contains("forceUnwraps=0") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun fuzz_passesWithFixedSeed() {
        val lines = mutableListOf<String>()
        val code = CliRunner.run(arrayOf("fuzz", "--seed=42")) { lines += it }
        assertEquals("fuzz output:\n${lines.joinToString("\n")}", 0, code)
        assertTrue(lines.any { it.contains("failed=0") })
    }

    @Test fun diffReport_comparesTwoDebugReports() {
        val oldF = Files.createTempFile("dbg-old-", ".txt").toFile()
        val newF = Files.createTempFile("dbg-new-", ".txt").toFile()
        try {
            oldF.writeText("Device: X · FDs=300 · Threads=50\nPerf: AppRAM=100MB\nRecent Errors (1):\n  TORRENT_HTTP_ERR: missing=true\nLogs:\n")
            newF.writeText("Device: X · FDs=330 · Threads=50\nPerf: AppRAM=105MB\nRecent Errors (0):\nLogs:\n")
            val lines = mutableListOf<String>()
            val code = CliRunner.run(arrayOf("diff-report", oldF.absolutePath, newF.absolutePath)) { lines += it }
            assertEquals(1, code)
            assertTrue(lines.any { it.contains("FDs: 300 -> 330 (+30) [REGRESSION]") })
            assertTrue(lines.any { it.contains("ERR TORRENT_HTTP_ERR: 1 -> 0 (-1) [DOWN]") })
        } finally {
            oldF.delete()
            newF.delete()
        }
    }

    @Test fun unknownCommand_returnsNonZero() {
        assertEquals(2, CliRunner.run(arrayOf("nope")) {})
    }
}
