package fm1.core

import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Crate's installer and viewer against an emulated FM-1: the firmware's own update code, the real update loader and a start from the flash it wrote.
 * Optional. FM1_EMULATOR: the program (scripts/live-screen/cable.rs), FM1_TEST_PACKAGES: SHA256.fwsc files, FM1_TEST_CATALOG: the hub's catalogue,
 * FM1_TEST_IDS: which firmwares (default KMEN), FM1_TEST_PATCHES: another list than the app's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EmulatorTest {
    /** [now]: the time the emulated FM-1 keeps up with. */
    private class Cable(program: String, base: File, var now: () -> Long) : Transport, AutoCloseable {
        private val p = ProcessBuilder(program, base.path).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        private val out = p.outputStream.bufferedWriter(); private val answers = p.inputStream.bufferedReader()
        val inbox = ArrayDeque<ByteArray>()
        private var desc: DeviceDesc? = null
        private var at = 0L
        val names = ArrayList<String>()

        fun tell(line: String) {
            out.write(line + "\n"); out.flush()
            while (true) {
                val a = answers.readLine() ?: error("The emulator ended")
                when (a[0]) {
                    'm' -> inbox.addLast(a.drop(2).hexToByteArray())
                    'u' -> { val (_, id, name) = a.split(' ', limit = 3); desc = DeviceDesc(name, id = id.toInt()); names += name }
                    'x' -> { desc = null; inbox.clear() }
                    '!' -> error(a)
                    else -> return
                }
            }
        }
        /** Somebody turns a knob now and then. */
        var busyHands = false; private var turned = 0L; private var knob = 0
        fun catchUp() {
            val d = now() - at; if (d <= 0) return
            if (busyHands && at - turned >= 150) { turned = at; tell("e ${knob++ % 7} 1") }
            tell("r $d"); at += d
        }
        fun restartClock(clock: () -> Long) { now = clock; at = clock(); turned = at }

        override suspend fun list(): List<DeviceDesc> { catchUp(); return listOfNotNull(desc) }
        override suspend fun present(match: (DeviceDesc) -> Boolean) = list().firstOrNull(match)
        override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
            val end = now() + timeoutMs
            while (true) { present(match)?.let { inbox.clear(); return Link(it) }; if (now() >= end) return null; delay(50) }
        }
        private inner class Link(override val desc: DeviceDesc) : SysexLink {
            private fun check() { catchUp(); if (this@Cable.desc?.id != desc.id) throw LinkLost() }
            override suspend fun send(message: ByteArray) { check(); tell("s " + message.toHexString()) }
            override suspend fun receive(timeoutMs: Long): ByteArray? {
                val end = now() + timeoutMs
                while (true) { check(); inbox.removeFirstOrNull()?.let { return it }; if (now() >= end) return null; delay(5) }
            }
            override fun close() {}
        }
        override fun close() { out.close(); p.waitFor() }
    }

    @Test fun patchesInstallsAndShowsTheScreen() {
        val program = System.getenv("FM1_EMULATOR") ?: return
        val dir = File(System.getenv("FM1_TEST_PACKAGES")!!)
        val catalog = CatalogParser.parse(File(System.getenv("FM1_TEST_CATALOG")!!).readText())
        System.getenv("FM1_TEST_PATCHES")?.let { useScreenPatches(File(it).readText()) }
        fun original(id: String) = catalog.fm1.single { it.id == id }.let { it to File(dir, "${it.sha256}.fwsc") }
        val wrong = ArrayList<String>(); val ids = (System.getenv("FM1_TEST_IDS") ?: "kmen").split(',')
        for (id in ids) try { println("$id: " + through(program, original(id), original(if (id == "nachtfahrt") "kmen" else "nachtfahrt").second)) } catch (e: Throwable) { println("$id: FAILED $e"); wrong += id }
        useScreenPatches(null)
        assertEquals(emptyList(), wrong)
    }

    private fun through(program: String, target: Pair<CatalogEntry, File>, base: File): String {
        val (e, file) = target; val patch = assertNotNull(e.screenPatch, "no patch for ${e.id}")
        val pkg = FirmwarePackage.parse(file.readBytes()); var told = ""
        Cable(program, base) { 0 }.use { unit ->
            val history = ArrayList<InstallRecord>()
            fun install(live: Boolean) = runTest(timeout = kotlin.time.Duration.parse("5m")) {
                unit.restartClock { testScheduler.currentTime }
                delay(2500)
                var saved: String? = null
                val host = object : InstallHost {
                    override fun show(flow: Flow?) {}
                    override suspend fun kept(sha256: String): ByteArray? = null
                    override suspend fun keep(pkg: FirmwarePackage) {}
                    override suspend fun stock(): ByteArray = error("One write is enough")
                    override fun installed(r: InstallRecord) { history += r }
                }
                val installer = Installer(backgroundScope, unit, InstallJournal({ 1L }, { saved }) { saved = it }, host, { Catalog("", "", listOf(e), null) }, { null }, { 2L })
                installer.prepare(Target(e.name, e.id, e.version, e.chip, true)) { pkg.raw }
                while (installer.busy) delay(50)
                val ask = assertIs<Flow.Confirm>(installer.flow)
                assertFalse(Preflight.blocked(ask.problems), ask.problems.joinToString { it.message })
                if (live) { assertTrue(ask.options.single().free); installer.toggle(PatchKind.LIVE_SCREEN) }
                installer.confirm()
                while (installer.busy) delay(100)
                val end = assertIs<Flow.Finished>(installer.flow)
                assertIs<UpdateResult.Success>(end.result, end.result.toString())
            }
            install(live = true)
            assertEquals(patch.result, history.single().sha256)
            var frames = 0; var last = IntArray(0); var name = ""
            runTest(timeout = kotlin.time.Duration.parse("5m")) {
                unit.restartClock { testScheduler.currentTime }
                // FM1_TEST_LATE: the person looks first, and turns a knob only then.
                val late = System.getenv("FM1_TEST_LATE")?.toLong() ?: 0
                delay(300); launch { delay(late); unit.busyHands = true }
                val id = assertIs<Probe.Running>(probePort(unit).probe).identity; name = id.text
                val viewer = launch { mirrorScreen(unit, id, patched = true, clock = testScheduler.timeSource) { frames++; last = it.copyOf() } }
                delay(6000 + late)
                viewer.cancelAndJoin(); unit.busyHands = false
            }
            assertTrue(frames > 0, "no picture")
            // Closed: the firmware must stop sending at once.
            unit.tell("r 400"); unit.inbox.clear(); unit.tell("r 2000")
            val still = unit.inbox.count { it.size > 4 && it[1] == 0x7D.toByte() && it[2] == 'L'.code.toByte() }
            assertEquals(0, still, "still sending after the viewer is closed")
            // And its own original goes back on, the ordinary way: a patched firmware must stay replaceable.
            install(live = false)
            assertEquals(patch.original, history.last().sha256)
            told = "${name}, ${frames} pictures, ${last.count { it != 0xff000000.toInt() } * 100 / 57600}% lit; restarts: ${unit.names.joinToString(" → ")}"
        }
        return told
    }
}
