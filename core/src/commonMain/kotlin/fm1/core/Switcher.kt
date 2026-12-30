package fm1.core

import kotlinx.coroutines.delay

sealed interface SwitchResult {
    /** The target firmware is running (verified when [verified]). */
    data class Done(val identity: String?, val verified: Boolean) : SwitchResult
    /** Hop 1 (stock) did not complete. [result] says why; resumable means the unit waits in update mode for stock. */
    data class StockFailed(val result: UpdateResult) : SwitchResult
    /** Stock V15 is installed and verified, but the target could not be installed (after the automatic retries). */
    data class StoppedOnStock(val result: UpdateResult, val attempts: Int) : SwitchResult
}

/**
 * Custom -> stock -> custom, for packages that need M-VAVE's updater or when staging a direct switch was refused.
 * Wait until the unit answers as stock V15 before starting the second hop.
 * [onEvent] gets the hop number (1 = stock, 2 = target) with every session event.
 */
class Switcher(
    private val transport: Transport,
    private val stock: FirmwarePackage,
    private val target: FirmwarePackage,
    private val targetChip: String = "any",
    private val timing: Timing = Timing(),
    private val targetRetries: Int = 2,
    private val expected: Identity? = null,
    private val expectedPort: Int? = null,
    private val onHop: (Int, FirmwarePackage) -> Unit = { _, _ -> },
    private val onEvent: (Int, UpdateEvent) -> Unit = { _, _ -> },
) {
    suspend fun run(): SwitchResult {
        onHop(1, stock)
        val first = UpdateSession(transport, stock, "any", timing = timing, expected = expected, expectedPort = expectedPort) { onEvent(1, it) }.run()
        if (first !is UpdateResult.Success) return SwitchResult.StockFailed(first)
        if (!first.verified) return SwitchResult.StockFailed(UpdateResult.Failed(Phase.VERIFYING,
            "The FM-1 reported ${first.identity} instead of official V15. The second write was not started. Check My FM-1.", false))
        var last: UpdateResult = first
        var tries = 0
        for (attempt in 1..(targetRetries + 1)) {
            tries = attempt
            onHop(2, target)
            val r = UpdateSession(transport, target, targetChip, timing = timing) { onEvent(2, it) }.run()
            if (r is UpdateResult.Success) return SwitchResult.Done(r.identity, r.verified)
            last = r
            // A refusal is final, unless the unit was just not there yet: it has only restarted a moment ago, and nothing was sent.
            if (r is UpdateResult.Refused && r.problems.any { it.severity == Severity.BLOCK && it.code !in setOf("no-answer", "no-device") }) break
            if (attempt <= targetRetries) delay(timing.retryDelayMs)
        }
        return SwitchResult.StoppedOnStock(last, attempts = tries)
    }
}
