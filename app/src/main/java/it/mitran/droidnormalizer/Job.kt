package it.mitran.droidnormalizer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class Status { WAITING, WORKING, DONE, SKIPPED, FAILED, CANCELLED }

data class Item(
    val file: Mp3,
    val status: Status = Status.WAITING,
    val progress: Float = 0f,
    val detail: String = "",
)

data class JobState(val items: List<Item> = emptyList(), val running: Boolean = false, val notice: String? = null) {
    fun count(vararg s: Status) = items.count { it.status in s }
    val finished get() = items.count { it.status != Status.WAITING && it.status != Status.WORKING }
    val progress: Float
        get() {
            val total = items.sumOf { it.file.size.coerceAtLeast(1) }
            if (total == 0L) return 0f
            return (items.sumOf {
                val p = when (it.status) { Status.WAITING -> 0f; Status.WORKING -> it.progress; else -> 1f }
                p.toDouble() * it.file.size.coerceAtLeast(1)
            } / total).toFloat()
        }
}

/** Shared between the service (writes) and the screen (reads). */
object Job {
    val state = MutableStateFlow(JobState())
    @Volatile var cancel = false

    fun set(index: Int, change: (Item) -> Item) = state.update { s ->
        s.copy(items = s.items.toMutableList().also { it[index] = change(it[index]) })
    }
}
