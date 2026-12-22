package io.heapy.kuatu

import kotlinx.cinterop.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import platform.Foundation.*
import platform.posix.*

private fun identity(path: String, directory: Boolean): String? = memScoped {
    val info = alloc<stat>()
    if (lstat(path, info.ptr) != 0) return null
    val kind = info.st_mode.toInt() and S_IFMT
    if (kind != (if (directory) S_IFDIR else S_IFREG)) return null
    "${info.st_dev}:${info.st_ino}:${info.st_birthtimespec.tv_sec}:${info.st_birthtimespec.tv_nsec}"
}

internal fun resolved(path: String): String? = memScoped {
    realpath(path, allocArray(PATH_MAX))?.toKString()
}

// Bind the selection to the installation observed by the scanner, including its completion marker.
internal fun Installation.inspect(root: String, active: Set<String>): Installation {
    val relative = path.removePrefix("$root/")
    val base = resolved(root)
    val target = resolved(path)
    val directory = identity(path, true)
    val flag = marker?.let { identity(it, false) }
    val reason = when {
        base == null || relative == path || directory == null || target != "$base/$relative" ->
            "Linked or unavailable folder"
        marker != null && flag == null -> "Invalid completion marker"
        active.any { it == target || it.startsWith("$target/") } -> "Current SDKMAN! version"
        else -> null
    }
    return copy(identity = directory?.let { "$it/${flag.orEmpty()}" }, protection = reason)
}

@Serializable
data class ToolStats(
    val detected: Int = 0,
    val moved: Int = 0,
    val bytes: Long = 0,
    val failed: Int = 0,
    val lastCleanup: String = "",
)

@Serializable
data class Cleanup(
    val bucket: Map<String, Installation> = emptyMap(),
    val stats: Map<String, ToolStats> = emptyMap(),
    val failures: Map<String, String> = emptyMap(),
) {
    fun add(items: List<Installation>): Cleanup {
        val eligible = items.filter { it.protection == null && it.identity != null && it.path !in bucket }
        return copy(bucket = bucket + eligible.associateBy { it.path })
    }

    fun unstage(paths: Set<String>) = copy(bucket = bucket - paths, failures = failures - paths)

    fun detected(items: List<Installation>): Cleanup {
        val next = stats.toMutableMap()
        for (item in items) {
            val old = next[item.group] ?: ToolStats()
            next[item.group] = old.copy(detected = old.detected + 1)
        }
        return copy(stats = next)
    }

    fun record(item: Installation, result: TrashResult, date: String): Cleanup {
        val old = stats[item.group] ?: ToolStats()
        val updated = old.copy(
            moved = old.moved + if (result.moved) 1 else 0,
            bytes = old.bytes + result.bytes,
            failed = old.failed + if (result.error != null) 1 else 0,
            lastCleanup = if (result.moved) date else old.lastCleanup,
        )
        val next = if (result.moved) unstage(setOf(item.path)) else
            copy(failures = failures + (item.path to requireNotNull(result.error)))
        return next.copy(stats = stats + (item.group to updated))
    }
}

private const val cleanupKey = "kuatu.cleanup.v1"
private val cleanupJson = Json { ignoreUnknownKeys = true }

internal fun loadCleanup(): Cleanup {
    val defaults = NSUserDefaults.standardUserDefaults
    val saved = defaults.stringForKey(cleanupKey) ?: return Cleanup()
    return try {
        cleanupJson.decodeFromString<Cleanup>(saved)
    } catch (_: SerializationException) {
        defaults.setObject(saved, "$cleanupKey.unreadable")
        Cleanup()
    }
}

internal fun saveCleanup(value: Cleanup) {
    NSUserDefaults.standardUserDefaults.setObject(Json.encodeToString(value), cleanupKey)
}

data class TrashResult(val moved: Boolean, val bytes: Long, val error: String? = null)

internal fun moveToTrash(path: String): String? = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>()
    val url = NSURL.fileURLWithPath(path)
    if (NSFileManager.defaultManager.trashItemAtURL(url, null, error.ptr)) null
    else error.value?.localizedDescription ?: "macOS could not move this item to Trash"
}

internal fun trashInstallation(
    staged: Installation,
    locations: List<Cache>,
    trash: (String) -> String? = ::moveToTrash,
): TrashResult {
    fun failed(message: String) = TrashResult(false, 0, message)
    val fresh = inventory(locations).installations.singleOrNull { it.path == staged.path }
        ?: return failed("Installation no longer present")
    fresh.protection?.let { return failed(it) }
    if (fresh.identity == null || fresh != staged) return failed("Installation changed. Remove and add it again.")
    val bytes = allocatedBytes(fresh.path) ?: return failed("Cannot measure installation")
    val cache = locations.firstOrNull { fresh.path.startsWith("${it.path}/") }
        ?: return failed("Outside watched folders")
    if (fresh.inspect(cache.path, currentSdkTargets(locations)) != fresh) return failed("Installation changed during cleanup")
    trash(fresh.path)?.let { return failed(it) }
    // Never remove a new download's marker if a build has already recreated the installation.
    val marker = fresh.marker
    if (marker != null && !NSFileManager.defaultManager.fileExistsAtPath(fresh.path) &&
        identity(marker, false) == fresh.identity.substringAfter('/')) {
        trash(marker)?.let { return TrashResult(true, bytes, "Completion marker left behind. $it") }
    }
    return TrashResult(true, bytes)
}
