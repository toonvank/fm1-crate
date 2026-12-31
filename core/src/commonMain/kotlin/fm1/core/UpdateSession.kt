package fm1.core

import kotlinx.coroutines.delay

enum class Phase { CHECKING, STAGING, WAIT_LOADER, WRITING, WAIT_RETURN, VERIFYING, DONE }

sealed interface UpdateEvent {
    data class PhaseChanged(val phase: Phase, val text: String) : UpdateEvent
    data class Progress(val phase: Phase, val done: Long, val total: Long) : UpdateEvent
    data class Log(val line: String) : UpdateEvent
}

sealed interface UpdateResult {
    /** [note]: what is still to be said about it. */
    data class Success(val identity: String?, val verified: Boolean, val note: String? = null) : UpdateResult
    /** Dry run: the unit staged nothing and still runs its old firmware. */
    data class DryRunOk(val identity: String, val bytesServed: Long) : UpdateResult
    /** Refused before any write. */
    data class Refused(val problems: List<Problem>) : UpdateResult
    /** [resumable]: the unit is (or should be) in update mode; run Resume with the same package. */
    data class Failed(val phase: Phase, val message: String, val resumable: Boolean, val stagingStalled: Boolean = false) : UpdateResult
}

data class Timing(
    val identityMs: Long = 1500,
    val afterUpgradeMs: Long = 2000,
    val receiveMs: Long = 8000,
    val keepOpenMs: Long = 3000,
    val deviceAppearMs: Long = 60_000,
    val returnMs: Long = 120_000,
    val retryDelayMs: Long = 1500,
)

class UpdateSession(
    private val transport: Transport,
    private val pkg: FirmwarePackage,
    private val chipClass: String = "any",
    private val dryRun: Boolean = false,
    private val timing: Timing = Timing(),
    private val maxRetries: Int = 3,
    /** m-bootloader's package: staging is the whole job. The staged installer writes the boot area and restarts the unit; it never acts as a step-2 loader. */
    private val installerOnly: Boolean = false,
    private val expected: Identity? = null,
    private val expectedPort: Int? = null,
    private val expectedProduct: String? = null,
    private val exact: Boolean = false,
    private val onEvent: (UpdateEvent) -> Unit = {},
) {
    private class Stalled(val phase: Phase) : Exception()
    private class Fatal(val phase: Phase, msg: String) : Exception(msg)
    private var served = 0L
    /** FM1 Open was on it: it replaced V15's sounds. */
    private var fromOpen = false
    /** Ids of other MIDI gear attached when we started: never probed. Anything else that appears is a candidate. */
    private var bystanders: Set<Int> = emptySet()
    private fun candidate(d: DeviceDesc) = looksFm1(d) || d.id !in bystanders

    private fun log(s: String) = onEvent(UpdateEvent.Log(s))
    private fun phase(p: Phase, t: String) = onEvent(UpdateEvent.PhaseChanged(p, t))

    suspend fun run(): UpdateResult {
        var current = Phase.CHECKING
        try {
            phase(Phase.CHECKING, "Checking the FM-1")
            bystanders = transport.list().filter { !looksFm1(it) }.map { it.id }.toSet()
            val link = transport.open(5000, ::looksFm1) ?: return UpdateResult.Refused(Preflight.check(null, pkg))
            var committed = false
            var handedOver = false
            try {
                if (severalFm1(transport.list()))
                    return UpdateResult.Refused(listOf(Problem(Severity.BLOCK, "multiple", MULTIPLE)))
                val found = identify(link, timing.identityMs)
                val id = found.identity
                val inLoader = id?.fm1Loader == true ||
                    (id == null && (found.pending.any(::isReadRequest) || link.desc?.isLoader == true))
                if (expectedPort != null && link.desc?.id != expectedPort ||
                    expected != null && !(if (expected.isLoader) inLoader else id == expected) ||
                    expectedProduct != null && (id == null || screenProduct(link, id) != expectedProduct))
                    return UpdateResult.Refused(listOf(Problem(Severity.BLOCK, "changed", "The FM-1 no longer reports the firmware you confirmed. Check My FM-1 and start again.")))
                if (pkg.model != "FM-1" || (id != null && !id.fm1Running && !id.fm1Loader))
                    return UpdateResult.Refused(listOf(Problem(Severity.BLOCK, "wrong-model", "Both the device and the package must be for the FM-1.")))
                if (inLoader) {
                    log("Unit is already in update mode: resuming")
                    handedOver = true
                    return finishWithLoader(link, found.pending)
                }
                if (id == null) return UpdateResult.Refused(
                    listOf(Problem(Severity.BLOCK, "no-answer", "The FM-1 did not answer the identity request.")))
                log("Identity: ${id.text}")
                val open = !installerOnly && isOpen(link, id, timing.identityMs)
                val problems = if (installerOnly) Preflight.checkBootloader(id, pkg) else Preflight.check(id, pkg, chipClass, open = open)
                if (Preflight.blocked(problems)) return UpdateResult.Refused(problems)
                if (open && !dryRun) {
                    permit(link)?.let { return UpdateResult.Refused(listOf(Problem(Severity.BLOCK, "open-refused", it))) }
                    fromOpen = true
                }

                current = Phase.STAGING
                phase(Phase.STAGING, if (dryRun) "Dry run: serving the package" else "Sending the firmware")
                link.send(Sysex.UPGRADE)
                delay(timing.afterUpgradeMs)
                val reached = serve(link, Sysex.ADDR_STAGED_OK, Phase.STAGING, commit = !dryRun)
                if (dryRun) {
                    delay(timing.keepOpenMs)
                    val after = identify(link, timing.identityMs).identity ?: return UpdateResult.Failed(Phase.VERIFYING,
                        "The unit did not answer after the dry run. Check it before doing anything else.", false)
                    return UpdateResult.DryRunOk(after.text, served)
                }
                committed = reached
            } finally { if (!handedOver) runCatching { link.close() } }
            if (!committed) return UpdateResult.Failed(Phase.STAGING, "The unit did not confirm staging.", false)
            if (installerOnly) return finishInstaller()
            return finishWithLoader(null, ArrayDeque())
        } catch (e: Stalled) {
            return failedFor(e.phase, "The FM-1 stopped asking for data before confirming. " +
                "Some firmwares refuse to install the same version again. Going back to the official V15 first usually helps.")
                .copy(stagingStalled = e.phase == Phase.STAGING)
        } catch (e: LinkLost) {
            return failedFor(current, "USB connection lost.")
        } catch (e: Fatal) {
            return failedFor(e.phase, e.message ?: "protocol error")
        }
    }

    /** Asks FM1 Open to let this package on, as M-VAVE's own page does. Null, or why it won't. */
    private suspend fun permit(link: SysexLink): String? {
        val about = link.ask(Cmd.OPEN, ByteArray(0), timing.identityMs)
        fun le(at: Int, n: Int) = (0 until n).sumOf { (about!![at + it].toInt() and 255) shl (8 * it) }
        if (about == null || about.size != 47 || about[4].toInt() != 1 || about[5] !in 0..7 || about[7].toInt() != 1 || le(8, 2) != 512 || le(10, 4) != 0x100000)
            return "This FM1 Open updates in a way that Crate does not know. Nothing was written. M-VAVE's own page can put V15 on it: open.m-vave.com/fm1-workbench"
        if (about[6].toInt() != 0) return "The FM-1 is still busy with another update. Unplug it and switch it off, then on again, and try once more. Nothing was written."
        val n = pkg.logical.size
        val answer = link.ask(Cmd.PERMIT, byteArrayOf(1, about[5]) + ByteArray(4) { (n shr (8 * it)).toByte() } + pkg.sha256.hexToByteArray(), timing.identityMs)
        log("FM1 Open, asked to make way for ${pkg.product}: ${answer?.toHexString() ?: "no answer"}")
        return if (answer != null && answer.size == 1 && answer[0].toInt() == 0) null
            else "The firmware on your FM-1 did not let V15 on. Nothing was written. M-VAVE's own page can put V15 on it: open.m-vave.com/fm1-workbench"
    }

    /**
     * The unit restarts into the staged installer, which shows its own progress and restarts again. We only wait for the unit
     * to leave and come back: the unit may still answer for a moment before it restarts, so a quiet period comes first.
     */
    private suspend fun finishInstaller(): UpdateResult {
        phase(Phase.WRITING, "The FM-1 is installing the bootloader. Do not unplug it")
        delay(timing.afterUpgradeMs * 5)
        phase(Phase.WAIT_RETURN, "Waiting for the FM-1 to restart")
        var gone = false
        var waited = 0L
        while (waited < 45_000L && !gone) { gone = transport.list().none { looksFm1(it) }; if (!gone) { delay(700); waited += 700 } }
        val back = awaitRunning(timing.returnMs)
            ?: return UpdateResult.Failed(Phase.WAIT_RETURN, "The FM-1 did not come back after the install. Wait a minute, then switch it off and on once. If it stays dark, hold OCT− while switching on.", false)
        runCatching { back.first.close() }
        phase(Phase.DONE, "Done: the FM-1 restarted and reports ${back.second.text}")
        return UpdateResult.Success(back.second.text, true)
    }

    private fun failedFor(p: Phase, msg: String): UpdateResult.Failed {
        val resumable = p == Phase.WAIT_LOADER || p == Phase.WRITING || p == Phase.WAIT_RETURN
        val tail = if (resumable) " Keep the FM-1 powered and connected while you check its status."
                   else " Nothing was written; the FM-1 keeps its current firmware."
        return UpdateResult.Failed(p, msg + tail, resumable)
    }

    /**
     * Step 2. On a stall or a dropped link the unit is still in update mode, so reconnect and serve again from the
     * start (the loader re-reads the whole package) up to [maxRetries] times before asking the user.
     */
    private suspend fun finishWithLoader(existing: SysexLink?, pending0: ArrayDeque<ByteArray>): UpdateResult {
        var link: SysexLink? = existing
        var pending = pending0
        var attempt = 0
        while (true) {
            if (link == null) {
                phase(Phase.WAIT_LOADER, if (attempt == 0) "Waiting for the FM-1 to restart into update mode"
                    else "Reconnecting to the update loader (attempt $attempt of $maxRetries)")
                val found = awaitLoader(timing.deviceAppearMs)
                if (found == null) {
                    // After a retry the unit may simply have finished and rebooted: check before reporting failure.
                    if (attempt > 0) awaitRunning(timing.identityMs * 4)?.let { return completed(it) }
                    return failedFor(Phase.WAIT_LOADER, "The FM-1 did not appear in update mode.")
                }
                link = found.first; pending = found.second
            }
            served = 0
            val l = link
            val failure: String? = try {
                phase(Phase.WRITING, "Writing the firmware. Do not unplug the FM-1")
                // The loader waits for its own upgrade message before it starts asking for data (as in step 1).
                l.send(Sysex.UPGRADE)
                delay(timing.afterUpgradeMs)
                serve(l, Sysex.ADDR_DONE_OK, Phase.WRITING, commit = true, initial = pending) // a disconnect before "success" is a failure
                null
            } catch (e: Stalled) { "The update loader stopped asking for data."
            } catch (e: LinkLost) { "USB connection lost during the write."
            } catch (e: Fatal) { return failedFor(Phase.WRITING, e.message ?: "protocol error")
            } finally { runCatching { l.close() } }
            link = null
            if (failure == null) break
            if (++attempt > maxRetries) return failedFor(Phase.WRITING, failure)
            log("$failure Retrying ($attempt of $maxRetries).")
            delay(timing.retryDelayMs)
        }

        phase(Phase.WAIT_RETURN, "Waiting for the FM-1 to restart")
        val back = awaitRunning(timing.returnMs)
        if (back == null) {
            val p = probeDevice(transport, waitMs = 2000, identityMs = timing.identityMs, tries = 3)
            return if (p is Probe.InUpdateMode)
                failedFor(Phase.WAIT_RETURN, "The FM-1 came back in update mode instead of starting the new firmware.")
            else failedFor(Phase.WAIT_RETURN, "The FM-1 did not come back after writing.")
        }
        return completed(back)
    }

    private suspend fun completed(back: Pair<SysexLink, Identity>): UpdateResult {
        val (bl, id) = back
        phase(Phase.VERIFYING, "Checking the new firmware")
        val reported = try {
            if (exact && id.text != pkg.product && Identities.matches(id.text, pkg.product)) screenProduct(bl, id) else id.text
        } catch (_: LinkLost) { null }
        val ok = if (exact) reported == pkg.product else Identities.matches(id.text, pkg.product)
        val note = try { if (ok && fromOpen && Preflight.isStockProduct(id.text)) sounds(bl) else null } finally { runCatching { bl.close() } }
        // A firmware may give the unit a name of its own. It just told us who it is, so it can be found again.
        if (ok) bl.desc?.takeIf { !looksFm1(it) }?.let { transport.learned(it) }
        phase(Phase.DONE, if (ok) "Done: the FM-1 reports ${reported}" else "Could not confirm ${pkg.product}. The FM-1 reports ${reported ?: id.text}.")
        return UpdateResult.Success(if (ok) id.text else reported ?: id.text, ok, note)
    }

    /** V15's own sounds: FM1 Open keeps other things in their place. Null, or what is wrong now. */
    private suspend fun sounds(link: SysexLink): String? {
        val bank = runCatching { factorySounds(pkg) }.getOrNull() ?: return null.also { log("no sounds in this package") }
        phase(Phase.VERIFYING, "Putting V15's sounds back")
        val right = putSounds(link, bank, timing.receiveMs)
        log(if (right) "V15's sounds are back" else "V15's sounds were not all written")
        return if (right) null else "V15 is on it, but its own sounds could not be put back. M-VAVE's own page can do that: open.m-vave.com/fm1-workbench"
    }

    /** Unknown devices that failed to identify themselves: never retried (a keyboard that appeared mid-install). */
    private val rejected = HashSet<Int>()
    private val quiet = HashMap<Int, Int>()

    /**
     * Open the next device worth asking: known FM-1 family first, then anything new that is not already rejected.
     * Never returns a bystander that was attached before the install started.
     */
    private suspend fun openNext(): SysexLink? {
        if (severalFm1(transport.list())) return null
        return transport.open(500, ::looksFm1) ?: transport.open(500) { candidate(it) && it.id !in rejected }
    }

    private fun reject(l: SysexLink) { val d = l.desc; if (d != null && !looksFm1(d)) rejected += d.id }

    /** Wait for a unit that identifies itself as an update loader (or is asking for data). */
    private suspend fun awaitLoader(timeoutMs: Long): Pair<SysexLink, ArrayDeque<ByteArray>>? {
        var waited = 0L
        while (waited <= timeoutMs) {
            val l = openNext()
            if (l != null) {
                var keep = false
                try {
                    val f = identify(l, timing.identityMs)
                    val id = f.identity
                    val loader = id?.fm1Loader == true ||
                        (id == null && (f.pending.any(::isReadRequest) || l.desc?.isLoader == true))
                    if (loader) { keep = true; return l to f.pending }
                    reject(l)
                } catch (e: LinkLost) { /* the old device is going away; keep waiting for the new one */
                } finally { if (!keep) runCatching { l.close() } }
            }
            delay(700); waited += 1700
        }
        return null
    }

    /** Wait for a unit that answers as normal running firmware (not a loader). */
    private suspend fun awaitRunning(timeoutMs: Long): Pair<SysexLink, Identity>? {
        var waited = 0L
        while (waited <= timeoutMs) {
            val l = openNext()
            if (l != null) {
                var keep = false
                try {
                    val id = identify(l, timing.identityMs).identity
                    if (id != null && id.fm1Running) { keep = true; return l to id }
                    // A firmware under a name of its own may take a while to start: only what stays quiet three times is something else.
                    val port = l.desc?.id ?: 0
                    if (id == null) quiet[port] = (quiet[port] ?: 0) + 1
                    if (id?.fm1Loader != true && (id != null || quiet.getValue(port) >= 3)) reject(l)
                } catch (e: LinkLost) { /* still rebooting */
                } finally { if (!keep) runCatching { l.close() } }
            }
            delay(700); waited += 1700
        }
        return null
    }

    /**
     * Answer the device's read requests until it asks "success?" at [doneAddr]. Returns true if answered.
     * With commit=false the "success?" request is left unanswered (the unit then aborts and erases its staging area).
     */
    private suspend fun serve(link: SysexLink, doneAddr: Long, ph: Phase, commit: Boolean, initial: ArrayDeque<ByteArray> = ArrayDeque()): Boolean {
        val img = pkg.logical
        while (true) {
            val msg = initial.removeFirstOrNull() ?: link.receive(timing.receiveMs) ?: throw Stalled(ph)
            val f = runCatching { Frame.decode(msg) }.getOrElse { log("ignored bad frame: ${it.message}"); null } ?: continue
            val req = ReadRequest.from(f) ?: run { log("ignored cmd 0x${f.cmd.toString(16)}"); null } ?: continue
            if (req.address == doneAddr) {
                if (!commit) { log("success? at 0x${doneAddr.toString(16)} left unanswered (dry run)"); return false }
                try { link.send(req.answer(Sysex.SUCCESS).encode()) }
                catch (e: LinkLost) {
                    // Step 2's loader has written everything and resets itself; it proceeds even without our answer.
                    // (In step 1 an unsent answer means nothing was committed, so that stays a failure.)
                    if (doneAddr == Sysex.ADDR_DONE_OK) return true else throw e
                }
                // The device may ask again (up to four times): keep answering for a short while.
                return answerRepeats(link, doneAddr)
            }
            val addr = req.address
            if (addr < 0 || addr >= img.size) throw Fatal(ph, "The unit asked for data outside the package (0x${addr.toString(16)}).")
            val end = minOf(img.size.toLong(), addr + req.length).toInt()
            link.send(req.answer(img.copyOfRange(addr.toInt(), end)).encode())
            served = maxOf(served, end.toLong())
            onEvent(UpdateEvent.Progress(ph, served, img.size.toLong()))
        }
    }

    private suspend fun answerRepeats(link: SysexLink, doneAddr: Long): Boolean {
        try {
            while (true) {
                val msg = link.receive(timing.keepOpenMs) ?: return true
                val f = runCatching { Frame.decode(msg) }.getOrNull() ?: continue
                val req = ReadRequest.from(f) ?: continue
                if (req.address == doneAddr) link.send(req.answer(Sysex.SUCCESS).encode())
            }
        } catch (e: LinkLost) { return true }
    }
}

/** The four banks of sounds of the official V15, 4 KB at a time, as M-VAVE's own page writes them. False: it did not take them all. */
internal suspend fun putSounds(link: SysexLink, bank: ByteArray, ms: Long): Boolean {
    require(bank.size == 16384)
    suspend fun done(cmd: Int, body: ByteArray) = link.ask(cmd, body, ms, Cmd.DONE)?.let { it.size == 1 && it[0].toInt() == 0 } == true
    fun place(at: Int) = byteArrayOf(5, at.toByte(), (at shr 8).toByte(), 0, 0)
    return try {
        (0 until bank.size step 4096).all { b ->
            done(Cmd.CLEAR, place(b)) && (b until b + 4096 step 512).all { at -> done(Cmd.STORE, place(at) + byteArrayOf(0, 2, 0) + bank.copyOfRange(at, at + 512)) }
        }
    } catch (_: LinkLost) { false }
}
