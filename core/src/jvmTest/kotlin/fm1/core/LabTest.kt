package fm1.core

import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.*

/**
 * Crate makes a live screen itself. FM1_SCREEN_LAB: the program of emu/examples/screen.rs, FM1_TEST_PACKAGES: where the packages are, FM1_TEST_LAB: hashes of
 * originals, and after a colon what the tested list has as their result.
 */
class LabTest {
    private class Program(val path: String) : ScreenLab {
        private fun run(vararg a: String): String {
            val p = ProcessBuilder(path, *a).redirectErrorStream(true).also { it.environment()["SENDER"] = liveSender.size.toString() }.start()
            return p.inputStream.bufferedReader().readText().trim().also { p.waitFor() }
        }
        private fun file(b: ByteArray) = File.createTempFile("fm1", ".fwsc").also { it.writeBytes(b); it.deleteOnExit() }
        override suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit): String {
            val out = run(file(pkg).path).split(' ', limit = 3)
            at(.4f)
            if (out.size < 3 || out[2].startsWith("NO ")) throw NoScreen(out.getOrElse(2) { "?" }.removePrefix("NO "))
            return out[2]
        }
        override suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit): String {
            val out = run("--check", file(original).path, file(patched).path)
            at(1f)
            return Regex("""^Ok\("([mp]*)"\)""").find(out)?.groupValues?.get(1) ?: throw NoScreen(Regex("""^Err\("(.*)"\)""").find(out)?.groupValues?.get(1) ?: out)
        }
    }

    @Test fun makesWhatWasTested() = runTest(timeout = kotlin.time.Duration.parse("20m")) {
        val lab = Program(System.getenv("FM1_SCREEN_LAB") ?: return@runTest); val dir = File(System.getenv("FM1_TEST_PACKAGES")!!)
        try {
            for (one in System.getenv("FM1_TEST_LAB")!!.split(',')) {
                val sha = one.substringBefore(':'); val pkg = FirmwarePackage.parse(File(dir, "$sha.fwsc").readBytes()); var far = 0f
                val r = runCatching { makeScreenPatch(lab, null, null, pkg, false) { assertTrue(it >= far); far = it } }
                println("${sha.take(12)} ${pkg.product}: " + (r.getOrNull()?.let { "${it.result.take(12)} ${it.cautions.size}" } ?: "no, ${r.exceptionOrNull()?.message}"))
                val want = one.substringAfter(':', "")
                if (want == "no") { assertIs<NoScreen>(r.exceptionOrNull()); continue }
                val patch = r.getOrThrow()
                if (want.isNotEmpty()) assertEquals(want, patch.result)
                assertTrue(patch.here && patch.offered && patch.cautions.any { "Nobody else" in it })
                // only the bytes that were tested, and it is known again after a restart of the app
                assertEquals(patch.result, patch.apply(pkg).sha256)
                keepScreen(patch, patch.kept!!)
                val kept = keptScreens
                useKeptScreens(null); assertNull(madeScreen(sha)); assertNull(madeRelease(patch.result))
                useKeptScreens(kept)
                assertEquals(patch.result, madeScreen(sha)!!.apply(pkg).sha256); assertEquals(sha, patchThatMade(patch.result)!!.original)
                // made with another sender: recognised, not offered
                useKeptScreens(kept.replaceBefore('\n', "0".repeat(64)))
                assertNull(madeScreen(sha)); assertEquals(sha, madeRelease(patch.result)!!.original); assertFalse(madeRelease(patch.result)!!.offered); assertEquals("", keptScreens.substringAfter('\n', ""))
            }
        } finally { useKeptScreens(null) }
    }
}
