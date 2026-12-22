package io.heapy.kuatu

import io.heapy.kinetica.store
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import platform.CoreFoundation.CFRelease
import platform.CoreServices.*
import platform.Foundation.*
import platform.darwin.dispatch_get_main_queue

data class History(val known: Set<String>, val unread: Set<String>)
data class Update(val history: History, val additions: List<Installation>)

fun reconcile(previous: History?, items: List<Installation>): Update {
    val versions = items.associateBy { it.id }
    if (previous == null) return Update(History(versions.keys.toSet(), emptySet()), emptyList())
    val added = versions.keys - previous.known
    return Update(
        History(previous.known + added, (previous.unread intersect versions.keys) + added),
        added.map(versions::getValue),
    )
}

private const val historyKey = "kuatu.history.v1"

private fun loadHistory(): History? {
    val saved = NSUserDefaults.standardUserDefaults.dictionaryForKey(historyKey) ?: return null
    fun ids(key: String) = (saved[key] as? List<*>)?.filterIsInstance<String>()?.toSet()
    return History(ids("known") ?: return null, ids("unread").orEmpty())
}

private fun saveHistory(history: History) {
    NSUserDefaults.standardUserDefaults.setObject(
        mapOf("known" to history.known.toList(), "unread" to history.unread.toList()), historyKey,
    )
}

// FSEvents can coalesce or drop events. Treat every batch as a hint to reconcile the whole inventory.
internal fun watch(paths: List<String>, changed: () -> Unit): AutoCloseable? {
    val context = StableRef.create(changed)
    val roots = CFBridgingRetain(paths)
    val stream = try {
        FSEventStreamCreate(
            null,
            staticCFunction { _, info, _, _, _, _ -> info!!.asStableRef<() -> Unit>().get().invoke() },
            cValue<FSEventStreamContext> {
                version = 0
                info = context.asCPointer()
                retain = null
                release = null
                copyDescription = null
            },
            roots?.reinterpret(), kFSEventStreamEventIdSinceNow, 1.0, kFSEventStreamCreateFlagWatchRoot,
        )
    } finally {
        CFRelease(roots)
    }
    if (stream == null) {
        context.dispose()
        return null
    }
    FSEventStreamSetDispatchQueue(stream, dispatch_get_main_queue())
    val started = FSEventStreamStart(stream)
    val handle = AutoCloseable {
        if (started) FSEventStreamStop(stream)
        FSEventStreamInvalidate(stream)
        FSEventStreamRelease(stream)
        context.dispose()
    }
    if (started) return handle
    handle.close()
    return null
}

data class Snapshot(
    val inventory: Inventory? = null,
    val unread: Set<String> = emptySet(),
    val checked: String = "",
    val sizes: Map<String, Long?> = emptyMap(),
) {
    internal fun retainedSizes(next: Inventory): Map<String, Long?> {
        val previous = inventory?.installations?.associateBy { it.path } ?: return emptyMap()
        return buildMap {
            for (item in next.installations) {
                val bytes = sizes[item.path] ?: continue
                if (item.identity != null && item == previous[item.path]) put(item.path, bytes)
            }
        }
    }
}

class Watcher(
    val locations: List<Cache>,
    private val notify: (List<Installation>) -> Unit,
    private val setUnread: (Int) -> Unit,
) : AutoCloseable {
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var history = loadHistory()
    private val stream = watch(locations.map { it.path }.distinct()) { signals.trySend(Unit) }
    private var recalculate = false
    private val measurements = Channel<Inventory>(Channel.CONFLATED)
    val live = stream != null
    val snapshot = store(Snapshot())
    val cleanup = store(loadCleanup())
    val busy = store(false)
    val message = store("")
    private val clock = NSDateFormatter().apply { timeStyle = NSDateFormatterMediumStyle }
    private val scope = MainScope()

    init {
        scope.launch { measureSizes() }
        scope.launch { monitor() }
    }

    private suspend fun measureSizes() {
        for (scan in measurements) {
            val pending = mutableMapOf<String, Long?>()
            var last = kotlin.time.TimeSource.Monotonic.markNow()
            for (item in scan.installations) {
                val path = item.path
                if (path in snapshot.value.sizes) continue
                pending[path] = withContext(Dispatchers.Default) { allocatedBytes(path) }
                // A new scan may have replaced a directory while the worker was measuring it.
                if (snapshot.value.inventory !== scan) break
                if (last.elapsedNow().inWholeMilliseconds >= 350) {
                    publishSizes(pending)
                    pending.clear()
                    last = kotlin.time.TimeSource.Monotonic.markNow()
                }
            }
            if (pending.isNotEmpty() && snapshot.value.inventory === scan) publishSizes(pending)
        }
    }

    private fun publishSizes(batch: Map<String, Long?>) {
        val current = snapshot.value
        snapshot.value = current.copy(sizes = current.sizes + batch)
    }

    private suspend fun monitor() {
        refresh()
        while (scope.isActive) {
            // Periodic reconciliation also covers roots created after startup and remounted volumes.
            withTimeoutOrNull(if (live) 300_000L else 15_000L) { signals.receive() }
            val scan = withContext(Dispatchers.Default) { autoreleasepool { inventory(locations) } }
            val update = reconcile(history, scan.installations)
            if (update.history != history) saveHistory(update.history)
            history = update.history
            val sizes = if (recalculate) emptyMap() else snapshot.value.retainedSizes(scan)
            recalculate = false
            snapshot.value = Snapshot(scan, update.history.unread, clock.stringFromDate(NSDate()), sizes)
            if (sizes.size != scan.installations.size) measurements.trySend(scan)
            setUnread(update.history.unread.size)
            if (update.additions.isNotEmpty()) {
                commit(cleanup.value.detected(update.additions))
                notify(update.additions)
            }
        }
    }

    private fun commit(next: Cleanup) {
        saveCleanup(next)
        cleanup.value = next
    }

    fun add(items: List<Installation>) {
        if (busy.value) return
        val before = cleanup.value
        val next = before.add(items)
        commit(next)
        val count = next.bucket.size - before.bucket.size
        val protected = items.count { it.protection != null }
        message.value = when {
            protected > 0 -> "Added $count to the bucket. Skipped $protected protected installations."
            else -> "Added $count to the bucket."
        }
    }

    fun unstage(paths: Set<String>) {
        if (busy.value) return
        commit(cleanup.value.unstage(paths))
        message.value = ""
    }

    fun emptyBucket(confirm: (List<Installation>) -> Boolean) {
        val batch = cleanup.value.bucket.values.toList()
        if (batch.isEmpty() || busy.value || !confirm(batch)) return
        busy.value = true
        scope.launch {
            val date = NSDateFormatter().apply { dateFormat = "yyyy-MM-dd" }
            var moved = 0
            var bytes = 0L
            var errors = 0
            var warning: String? = null
            try {
                for ((index, item) in batch.withIndex()) {
                    message.value = "Moving ${index + 1} of ${batch.size} to Trash…"
                    val result = withContext(Dispatchers.Default) {
                        autoreleasepool { trashInstallation(item, locations) }
                    }
                    if (result.moved) moved++
                    if (result.error != null) {
                        errors++
                        if (result.moved) warning = result.error
                    }
                    bytes += result.bytes
                    commit(cleanup.value.record(item, result, date.stringFromDate(NSDate())))
                }
                message.value = "Moved $moved to Trash · ${formatSize(bytes)}" +
                    (if (errors > 0) " · $errors issues" else "") +
                    (warning?.let { " · $it" } ?: "")
            } finally {
                busy.value = false
                signals.trySend(Unit)
            }
        }
    }

    fun refresh() {
        recalculate = true
        signals.trySend(Unit)
    }

    fun markRead() {
        val next = history?.copy(unread = emptySet()) ?: return
        history = next
        saveHistory(next)
        snapshot.value = snapshot.value.copy(unread = emptySet())
        setUnread(0)
    }

    override fun close() {
        stream?.close()
        scope.cancel()
        measurements.close()
        signals.close()
    }
}
