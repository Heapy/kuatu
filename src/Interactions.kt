package io.heapy.kuatu

import io.heapy.kinetica.appkit.OutlineSort
import io.heapy.kinetica.appkit.OutlineTableModel
import io.heapy.kinetica.store
import platform.AppKit.*
import platform.Foundation.NSURL

enum class Page(val title: String) {
    Tools("Installations"), New("New"), Stats("Statistics"), Folders("Watched folders");
    val grouped get() = this == Tools || this == New
}

internal data class TableInputs(
    val snapshot: Snapshot,
    val cleanup: Cleanup,
    val order: OutlineSort?,
    val page: Page? = null,
    val query: String = "",
    val expanded: Set<String>? = null,
)

class TableState {
    val selection = store(emptySet<String>())
    val sort = store<OutlineSort?>(null)

    // The dashboard and its native host share a single immutable table on the main thread.
    // Only the revision crosses Kinetica's string property boundary.
    private var inputs: TableInputs? = null
    internal lateinit var table: OutlineTableModel
        private set
    internal var revision = 0L
        private set

    internal fun project(next: TableInputs, build: () -> OutlineTableModel): OutlineTableModel {
        val changed = next != inputs
        val rows = if (changed) build() else table
        val selected = rows.visibleSelection(selection.value)
        if (changed || selected != rows.selectedKeys) {
            inputs = next
            table = rows.copy(selectedKeys = selected)
            revision++
        }
        return table
    }
}

internal fun OutlineTableModel.visibleSelection(keys: Set<String>) = buildSet {
    for (row in rows) {
        if (row.key in keys) add(row.key)
        if (row.key in expandedKeys) for (child in row.children) {
            if (child.key in keys) add(child.key)
        }
    }
}

// Use the displayed children so a filtered group cannot enqueue hidden versions.
internal fun OutlineTableModel.pathsFor(keys: Set<String>): Set<String> = buildSet {
    for (row in rows) {
        if (row.key in keys && row.key.startsWith('/')) add(row.key)
        for (child in row.children) {
            if (row.key in keys || (row.key in expandedKeys && child.key in keys)) add(child.key)
        }
    }
}

internal data class Selection(
    val paths: Set<String>,
    val items: List<Installation>,
    val queued: Set<String>,
    val available: List<Installation>,
) {
    val addLabel get() = if (available.size > 1) "Add ${available.size} to Bucket" else "Add to Bucket"
}

internal fun selection(paths: Set<String>, current: List<Installation>, staged: Set<String>): Selection {
    val items = current.filter { it.path in paths }
    return Selection(paths, items, paths intersect staged,
        items.filter { it.path !in staged && it.protection == null && it.identity != null })
}

internal fun eligibleDrop(dragged: List<Installation>, current: List<Installation>, staged: Set<String>): List<Installation> {
    val existing = current.associateBy { it.path }
    return dragged.distinctBy { it.path }.filter {
        it == existing[it.path] && it.path !in staged && it.protection == null && it.identity != null
    }
}

internal fun reveal(paths: Collection<String>) {
    if (paths.isNotEmpty()) NSWorkspace.sharedWorkspace.activateFileViewerSelectingURLs(paths.map { NSURL.fileURLWithPath(it) })
}

internal fun copyText(text: String) {
    if (text.isEmpty()) return
    NSPasteboard.generalPasteboard.apply {
        clearContents()
        setString(text, forType = NSPasteboardTypeString)
    }
}

class Dashboard(val watcher: Watcher, val alerts: Notifications) {
    val page = store(Page.Tools)
    val query = store("")
    val main = TableState()
    val bucket = TableState()
    val expanded = store<Set<String>?>(null)
    val largeBucket = store(false)

    fun filter(text: String) {
        query.value = text
        expanded.value = null
        main.selection.value = emptySet()
    }

    fun switch(to: Page) {
        if (!watcher.busy.value) watcher.message.value = ""
        page.value = to
        filter("")
        main.sort.value = null
    }

    fun showVersions(tool: String) {
        switch(Page.Tools)
        filter("tool:$tool")
    }

    fun remove(paths: Set<String>) {
        if (watcher.busy.value) return
        watcher.unstage(paths)
        bucket.selection.value -= paths
        if (watcher.cleanup.value.bucket.isEmpty()) largeBucket.value = false
    }

    internal fun selected(paths: Set<String>) =
        selection(paths, watcher.snapshot.value.inventory?.installations.orEmpty(), watcher.cleanup.value.bucket.keys)

    internal fun droppable(dragged: List<Installation>) = if (watcher.busy.value) emptyList() else
        eligibleDrop(dragged, watcher.snapshot.value.inventory?.installations.orEmpty(), watcher.cleanup.value.bucket.keys)

    fun expand(key: String, open: Boolean, table: OutlineTableModel) {
        val existing = expanded.value ?: table.expandedKeys
        expanded.value = if (open) existing + key else existing - key
        if (!open) {
            val children = table.rows.firstOrNull { it.key == key }?.children.orEmpty()
            main.selection.value -= children.map { it.key }.toSet()
        }
    }
}
