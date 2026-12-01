package suwayomi.tachidesk.global.impl.sync

internal class RunDeletions(
    private val queue: () -> Set<String>,
    private val submit: suspend (Set<String>) -> Boolean,
    private val categoryUids: () -> Set<String>,
    private val forget: (Set<String>) -> Unit,
) : PartDeletions {
    private var rejected: Set<String>? = null

    override suspend fun submitPending(): Set<String> {
        val pending = queue()
        if (pending.isNotEmpty() && pending != rejected) {
            rejected = pending.takeUnless { submit(it) }
        }
        return categoryUids()
    }

    override suspend fun confirmSent(categoryUids: Set<String>) = forget(categoryUids)
}
