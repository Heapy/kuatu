package io.heapy.kuatu

import io.heapy.kinetica.HostNode
import io.heapy.kinetica.appkit.*
import io.heapy.kinetica.render.HostWidget
import kotlinx.serialization.json.Json
import platform.AppKit.*

internal class NativeTable(private val dashboard: Dashboard, private val bucket: Boolean) : HostWidget<NSView> {
    private val state = if (bucket) dashboard.bucket else dashboard.main
    private lateinit var table: OutlineTableModel
    override val view = AppKitOutlineTable { event ->
        when (event) {
            is OutlineTableEvent.SelectionChanged -> state.selection.value = event.keys
            is OutlineTableEvent.ExpansionChanged -> dashboard.expand(event.key, event.expanded, table)
            is OutlineTableEvent.SortChanged -> state.sort.value = event.sort
        }
    }
    private val height = if (bucket) view.heightAnchor.constraintEqualToConstant(134.0) else null

    init {
        height?.active = true
        view.outline.setAccessibilityIdentifier(if (bucket) "bucket-table" else "inventory-table")
        view.interactions = if (bucket) OutlineInteractions(
            commands = ::commands,
            acceptedTypes = listOf(DRAG_TYPE),
            canDrop = { dashboard.droppedItems(it).isNotEmpty() },
            drop = dashboard::drop,
        ) else OutlineInteractions(commands = ::commands, dragWriter = ::dragWriter)
    }

    override fun requestFocus() = view.window?.makeFirstResponder(view.outline) == true

    override fun update(node: HostNode) {
        height?.constant = node.props.getValue("height").toDouble()
        view.outline.setAccessibilityLabel(node.props["label"])
        table = state.table
        view.update(table)
    }

    private fun dragWriter(key: String): NSPasteboardWritingProtocol? {
        if (!dashboard.page.value.grouped || dashboard.watcher.busy.value) return null
        val items = dashboard.selected(table.pathsFor(setOf(key))).available
        if (items.isEmpty()) return null
        return NSPasteboardItem().apply { setString(Json.encodeToString(items), DRAG_TYPE) }
    }

    private fun commands(keys: Set<String>): List<OutlineCommand> = buildList {
        if (keys.isEmpty()) return@buildList
        val page = dashboard.page.value
        val watcher = dashboard.watcher
        val picked = dashboard.selected(table.pathsFor(keys))
        val single = keys.singleOrNull()
        if (!bucket && page == Page.Stats) {
            if (single != null) add(OutlineCommand("Show Installations", "list.bullet", OutlineShortcut.Return) {
                dashboard.showVersions(single.removePrefix("stats/"))
            })
            add(OutlineCommand("Copy Rows", "doc.on.doc", OutlineShortcut.Copy) {
                copyText(table.rows.filter { it.key in keys }.joinToString("\n") { row ->
                    table.columns.joinToString("\t") { row.cells[it.id]?.text.orEmpty() }
                })
            })
            return@buildList
        }
        if (!bucket && page.grouped) {
            if (picked.available.isNotEmpty() || picked.queued.isEmpty()) {
                add(OutlineCommand(picked.addLabel, "tray.and.arrow.down", OutlineShortcut.Delete,
                    !watcher.busy.value && picked.available.isNotEmpty()) { watcher.add(picked.items) })
            }
            if (single?.startsWith("tool/") == true) {
                val expanded = single in table.expandedKeys
                add(OutlineCommand(if (expanded) "Collapse Versions" else "Expand Versions",
                    if (expanded) "chevron.up" else "chevron.down", OutlineShortcut.Return) {
                    dashboard.expand(single, !expanded, table)
                })
            }
        }
        if (picked.queued.isNotEmpty()) {
            add(OutlineCommand("Remove from Bucket", "tray.and.arrow.up",
                if (bucket) OutlineShortcut.Delete else null, !watcher.busy.value) { dashboard.remove(picked.queued) })
        }
        val group = single?.startsWith("tool/") == true
        add(OutlineCommand("Show in Finder", "folder",
            if (group) OutlineShortcut.CommandReturn else OutlineShortcut.Return) { reveal(picked.paths) })
        add(OutlineCommand(if (picked.paths.size == 1) "Copy Path" else "Copy Paths", "doc.on.doc",
            OutlineShortcut.Copy) { copyText(picked.paths.joinToString("\n")) })
    }

    override fun dispose() = view.dispose()
}
