package io.heapy.kuatu

import io.heapy.kinetica.appkit.*
import platform.Foundation.*

internal fun String.abbreviated(): String {
    val home = NSHomeDirectory()
    return if (startsWith("$home/")) "~" + removePrefix(home) else this
}

internal fun String.compact(length: Int) =
    if (this.length > length) take(18) + "…" + takeLast(length - 19) else this

private val toolColumns = listOf(
    OutlineColumn("tool", "Tool / Version", 237.0),
    OutlineColumn("source", "Installed by", 235.0),
    OutlineColumn("path", "Installations / Location", 373.0, truncateMiddle = true, flexible = true),
    OutlineColumn("size", "Size", 105.0, numeric = true),
)
private val folderColumns = listOf(
    OutlineColumn("source", "Cache", 161.0),
    OutlineColumn("status", "Status", 105.0),
    OutlineColumn("path", "Watched folder", 699.0, truncateMiddle = true, flexible = true),
)

private fun List<OutlineColumn>.valid(sort: OutlineSort?) = sort?.takeIf { s -> any { it.id == s.column } }
private fun <T> Comparator<T>.direction(ascending: Boolean) = if (ascending) this else reversed()

internal fun foldersTable(caches: List<Cache>, scan: Inventory?, filter: String, order: OutlineSort?): OutlineTableModel {
    val sort = folderColumns.valid(order)
    val rows = caches.groupBy { it.path }.map { (path, sources) ->
        val status = when {
            scan == null -> "Checking…"
            path in scan.missing -> "Waiting"
            path in scan.unreadable -> "No access"
            else -> "Available"
        }
        val labels = sources.joinToString { it.label }
        OutlineRow(path, mapOf(
            "source" to OutlineCell(labels, labels),
            "status" to OutlineCell(status, secondary = status == "Waiting"),
            "path" to OutlineCell(path.abbreviated(), path),
        ))
    }.filter { row -> row.key.contains(filter, true) || row.cells.values.any { it.text.contains(filter, true) } }
    val comparator = compareBy<OutlineRow> { it.cells[sort?.column ?: "source"]?.text }
    return OutlineTableModel(folderColumns, rows.sortedWith(comparator.direction(sort?.ascending != false)), sort = sort)
}

internal fun Snapshot.sizeLabel(items: List<Installation>): String {
    if (items.any { it.path !in sizes }) return "Measuring…"
    if (items.any { sizes[it.path] == null }) return "Unavailable"
    return formatSize(items.sumOf { sizes.getValue(it.path)!! })
}

private fun String.naturalCompare(other: String) =
    NSString.create(string = this).localizedStandardCompare(other).toInt()

private val Installation.provider get() = source + tool.substringAfter(" · ", "").let { if (it.isEmpty()) "" else " · $it" }

internal fun toolsTable(
    snapshot: Snapshot, onlyNew: Boolean, filter: String, order: OutlineSort?, expanded: Set<String>?,
    staged: Set<String> = emptySet(),
): OutlineTableModel {
    val sort = toolColumns.valid(order)
    val sizes = snapshot.sizes
    val exactTool = if (filter.startsWith("tool:")) filter.removePrefix("tool:").trim() else null
    val items = snapshot.inventory?.installations.orEmpty().filter {
        if (onlyNew && it.id !in snapshot.unread) return@filter false
        if (exactTool != null) return@filter it.group.equals(exactTool, ignoreCase = true)
        filter.isBlank() || it.title.contains(filter, true) || it.source.contains(filter, true) ||
            it.path.contains(filter, true) || it.path.abbreviated().contains(filter, true)
    }
    val byVersion = Comparator<Installation> { a, b -> a.version.naturalCompare(b.version) }
    val byColumn = when (sort?.column) {
        "size" -> compareBy<Installation> { sizes[it.path] }
        "path" -> compareBy { it.path }
        "source" -> compareBy { it.provider }
        else -> byVersion
    }
    val childOrder = byColumn.direction(sort?.ascending == true).then(byVersion.reversed()).thenBy { it.source }
    val groups = items.groupBy { it.group }
    val groupOrder = when (sort?.column) {
        "size" -> compareBy<String> { tool -> groups.getValue(tool).sumOf { sizes[it.path] ?: 0L } }
        "source" -> compareBy { tool -> groups.getValue(tool).minOf { it.source } }
        "path" -> compareBy { tool -> groups.getValue(tool).size }
        else -> naturalOrder()
    }.direction(sort?.ascending != false)
    fun isNew(tool: String) = groups.getValue(tool).any { it.id in snapshot.unread }
    val sorted = if (sort == null) compareByDescending<String> { isNew(it) }.then(groupOrder) else groupOrder
    val rows = groups.keys.sortedWith(sorted).map { tool ->
        val group = groups.getValue(tool)
        val versions = group.distinctBy { it.version }.size
        val sources = group.map { it.source }.distinct().sorted().joinToString(", ")
        val summary = if (versions == 1) "1 version" else "$versions versions"
        val children = group.sortedWith(childOrder).map { item ->
            val label = (if (item.id in snapshot.unread) "●  " else "") + item.version + when {
                item.path in staged -> "  ·  In bucket"
                item.protection != null -> "  ·  Protected"
                else -> ""
            }
            OutlineRow(item.path, mapOf(
                "tool" to OutlineCell(label, item.protection ?: item.title),
                "source" to OutlineCell(item.provider, item.provider),
                "path" to OutlineCell(item.path.abbreviated(), item.path, secondary = true),
                "size" to OutlineCell(snapshot.sizeLabel(listOf(item))),
            ))
        }
        val queued = group.count { it.path in staged }
        val suffix = if (queued == 0) "" else "  ·  $queued in bucket"
        OutlineRow("tool/$tool", mapOf(
            "tool" to OutlineCell((if (isNew(tool)) "●  $tool" else tool) + suffix),
            "source" to OutlineCell(sources, sources, secondary = true),
            "path" to OutlineCell(if (group.size == 1) group.single().version else "$summary · ${group.size} installations", secondary = true),
            "size" to OutlineCell(snapshot.sizeLabel(group)),
        ), children)
    }
    val open = expanded ?: if (filter.isNotBlank() || onlyNew) rows.mapTo(mutableSetOf()) { it.key } else emptySet()
    return OutlineTableModel(toolColumns, rows, expandedKeys = open, sort = sort)
}

internal fun bucketTable(cleanup: Cleanup, snapshot: Snapshot, order: OutlineSort?): OutlineTableModel {
    val columns = listOf(
        OutlineColumn("tool", "Installation", 240.0),
        OutlineColumn("source", "Installed by", 140.0),
        OutlineColumn("path", "Location", 330.0, truncateMiddle = true, flexible = true),
        OutlineColumn("status", "Status", 150.0),
        OutlineColumn("size", "Size", 100.0, numeric = true),
    )
    val sort = columns.valid(order)
    val inventory = snapshot.inventory?.installations?.associateBy { it.path }
    fun status(item: Installation): String {
        if (inventory == null) return "Checking…"
        val current = inventory[item.path] ?: return "Missing"
        return current.protection ?: when {
            current != item -> "Changed · add again"
            else -> cleanup.failures[item.path] ?: "Ready"
        }
    }
    val comparator = when (sort?.column) {
        "size" -> compareBy<Installation> { snapshot.sizes[it.path] }
        "source" -> compareBy { it.source }
        "path" -> compareBy { it.path }
        "status" -> compareBy { status(it) }
        else -> Comparator { a, b -> a.title.naturalCompare(b.title) }
    }
    val rows = cleanup.bucket.values.sortedWith(comparator.direction(sort?.ascending != false)).map { item ->
        val state = status(item)
        OutlineRow(item.path, mapOf(
            "tool" to OutlineCell(item.title, item.title),
            "source" to OutlineCell(item.source),
            "path" to OutlineCell(item.path.abbreviated(), item.path, secondary = true),
            "status" to OutlineCell(state, state, secondary = state == "Ready"),
            "size" to OutlineCell(if (inventory?.get(item.path) == item) snapshot.sizeLabel(listOf(item)) else "—"),
        ))
    }
    return OutlineTableModel(columns, rows, sort = sort)
}

internal fun statsTable(cleanup: Cleanup, snapshot: Snapshot, order: OutlineSort?): OutlineTableModel {
    val columns = listOf(
        OutlineColumn("tool", "Tool", 206.0, flexible = true),
        OutlineColumn("count", "Installed", 80.0, numeric = true),
        OutlineColumn("current", "On disk", 105.0, numeric = true),
        OutlineColumn("detected", "Detected", 85.0, numeric = true),
        OutlineColumn("moved", "Trashed", 80.0, numeric = true),
        OutlineColumn("bytes", "Size trashed", 108.0, numeric = true),
        OutlineColumn("errors", "Issues", 70.0, numeric = true),
        OutlineColumn("date", "Last cleanup", 112.0),
    )
    val sort = columns.valid(order) ?: OutlineSort("current", ascending = false)
    val groups = snapshot.inventory?.installations.orEmpty().groupBy { it.group }
    val stats = cleanup.stats.withDefault { ToolStats() }
    val tools = groups.keys + stats.keys
    val comparator = when (sort.column) {
        "count" -> compareBy<String> { groups[it].orEmpty().size }
        "current" -> compareBy { tool -> groups[tool].orEmpty().sumOf { snapshot.sizes[it.path] ?: 0L } }
        "detected" -> compareBy { stats.getValue(it).detected }
        "moved" -> compareBy { stats.getValue(it).moved }
        "bytes" -> compareBy { stats.getValue(it).bytes }
        "errors" -> compareBy { stats.getValue(it).failed }
        "date" -> compareBy { stats.getValue(it).lastCleanup }
        else -> naturalOrder()
    }
    val rows = tools.sortedWith(comparator.direction(sort.ascending).thenBy { it }).map { tool ->
        val stat = stats.getValue(tool)
        val items = groups[tool].orEmpty()
        OutlineRow("stats/$tool", mapOf(
            "tool" to OutlineCell(tool),
            "count" to OutlineCell(items.size.toString()),
            "current" to OutlineCell(snapshot.sizeLabel(items)),
            "detected" to OutlineCell(stat.detected.toString(), "New versions observed by source since tracking began"),
            "moved" to OutlineCell(stat.moved.toString()),
            "bytes" to OutlineCell(formatSize(stat.bytes)),
            "errors" to OutlineCell(stat.failed.toString(), "Failed moves and completion marker issues"),
            "date" to OutlineCell(stat.lastCleanup.ifBlank { "—" }),
        ))
    }
    return OutlineTableModel(columns, rows, sort = sort)
}
