package kumahub.srs

class SyncGate {
    private enum class S { IDLE, ARMED, RUNNING, RUNNING_AGAIN }
    private var s = S.IDLE

    @Synchronized fun request(): Boolean = when (s) {
        S.IDLE -> { s = S.ARMED; true }
        S.ARMED, S.RUNNING_AGAIN -> false
        S.RUNNING -> { s = S.RUNNING_AGAIN; false }
    }

    @Synchronized fun start(): Boolean = if (s == S.ARMED) { s = S.RUNNING; true } else false

    @Synchronized fun done(): Boolean = when (s) {
        S.RUNNING_AGAIN -> { s = S.ARMED; true }
        else -> { s = S.IDLE; false }
    }

    companion object {
        const val COALESCE_MS = 5_000L
        const val INTERVAL_MS = 15 * 60_000L

        fun dueOnStart(lastMs: Long, nowMs: Long): Boolean = lastMs == 0L || nowMs - lastMs > INTERVAL_MS
    }
}
