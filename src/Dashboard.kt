package io.heapy.kuatu

import io.heapy.kinetica.*
import io.heapy.kinetica.appkit.*
import io.heapy.kinetica.render.HostWidget
import platform.AppKit.*
import platform.Foundation.*

class AppIcon : HostWidget<NSView> {
    override val view = NSImageView().apply {
        image = NSBundle.mainBundle.pathForResource("Kuatu", "icns")
            ?.let { NSImage(contentsOfFile = it) } ?: NSApplication.sharedApplication().applicationIconImage
        imageScaling = NSImageScaleProportionallyUpOrDown
        widthAnchor.constraintEqualToConstant(52.0).active = true
        heightAnchor.constraintEqualToConstant(52.0).active = true
    }
    override fun update(node: HostNode) {}
    override fun dispose() {}
}

private fun confirmTrash(items: List<Installation>, summary: String): Boolean {
    val alert = NSAlert()
    val target = items.singleOrNull()?.title ?: "${items.size} installations"
    alert.messageText = "Move $target to Trash?"
    val paths = items.joinToString("\n", limit = 5, truncated = "…") { it.path.abbreviated() }
    alert.informativeText = "$summary\n\n$paths\n\n" +
        "This includes matching download markers. Stop builds using these tools first. " +
        "Files can be restored from Trash until you empty it."
    alert.alertStyle = NSAlertStyleWarning
    alert.addButtonWithTitle("Cancel")
    alert.addButtonWithTitle("Move to Trash")
    return alert.runModal() == NSAlertSecondButtonReturn
}

@UiComponent
private fun ComponentScope.caption(value: String) {
    host("appkit:label", props = mapOf("value" to value, "fontSize" to "12", "secondary" to "true"))
}

@UiComponent
private fun ComponentScope.header(model: Dashboard, current: Snapshot) {
    val watcher = model.watcher
    val permission = model.alerts.permission.value
    val scan = current.inventory
    val status = if (scan == null) "Scanning watched folders…" else {
        val mode = if (watcher.live) "Watching" else "Polling"
        val access = if (scan.unreadable.isEmpty()) "" else "  ·  ${scan.unreadable.size} inaccessible"
        "$mode  ·  ${scan.installations.size} installations  ·  ${current.sizeLabel(scan.installations)}  ·  Checked ${current.checked}$access"
    }
    row {
        host("kuatu:icon")
        host("column", props = mapOf("spacing" to "3")) {
            row {
                host("appkit:label", props = mapOf("value" to "Toolchain Watcher", "fontSize" to "21"))
                host("appkit:spacer")
            }
            row {
                caption(status)
                host("appkit:spacer")
            }
        }
        host("appkit:spacer")
        button(onClick = event { model.alerts.configure() }, enabled = permission != Permission.Unavailable) {
            text(when (permission) {
                Permission.On -> "Notifications On"
                Permission.Off -> "Notifications Blocked…"
                Permission.Unknown -> "Enable Notifications…"
                Permission.Error -> "Retry Notifications"
                Permission.Unavailable -> "Open Kuatu.app for alerts"
            })
        }
        button(onClick = event { watcher.refresh() }) { text("Scan Now") }
    }
}

@UiComponent
private fun ComponentScope.navigation(model: Dashboard, current: Snapshot, table: OutlineTableModel) {
    val page = model.page.value
    row {
        host("kuatu:navigation", props = mapOf("page" to page.name, "count" to current.unread.size.toString()))
        if (page == Page.Stats) {
            host("appkit:spacer")
            val stats = model.watcher.cleanup.value.stats.values
            caption("${stats.sumOf { it.moved }} moved to Trash  ·  ${formatSize(stats.sumOf { it.bytes })}")
        } else {
            host("kuatu:search", props = mapOf("query" to model.query.value,
                "placeholder" to if (page.grouped) "Filter tools, versions or paths" else "Filter folders"),
                semantics = Semantics(testTag = "search", label = "Filter", focusable = true))
        }
        if (page.grouped) {
            val allOpen = table.rows.isNotEmpty() && table.rows.all { it.key in table.expandedKeys }
            button(onClick = event {
                model.expanded.value = if (allOpen) emptySet() else table.rows.mapTo(mutableSetOf()) { it.key }
                if (allOpen) model.main.selection.value = model.main.selection.value.filterTo(mutableSetOf()) { it.startsWith("tool/") }
            }, enabled = table.rows.isNotEmpty()) { text(if (allOpen) "Collapse All" else "Expand All") }
            if (current.unread.isNotEmpty()) {
                button(onClick = event { model.watcher.markRead() }) { text("Mark All as Read") }
            }
        }
    }
}

@UiComponent
private fun ComponentScope.outline(revision: Long, label: String, height: Int = 0) {
    val tag = if (height == 0) "kuatu:table" else "kuatu:bucket"
    host(tag, key = label, props = mapOf("revision" to revision.toString(),
        "label" to label, "height" to height.toString()), semantics = Semantics(label = label, focusable = true))
}

@UiComponent
private fun ComponentScope.selectionBar(model: Dashboard, table: OutlineTableModel, selected: Set<String>) {
    val page = model.page.value
    val current = model.watcher.snapshot.value
    val busy = model.watcher.busy.value
    val pick = model.selected(table.pathsFor(selected))
    val one = pick.items.singleOrNull()
    val hint = when {
        current.inventory == null -> "Scanning…"
        table.rows.isEmpty() && model.query.value.isNotEmpty() -> "No matches. Try another filter."
        table.rows.isEmpty() && page == Page.New -> "No new installations."
        table.rows.isEmpty() -> "No installations found. Check Watched folders."
        page == Page.Stats -> "Double-click a tool to see its installations."
        page == Page.Folders -> "Double-click to show a folder in Finder. Waiting folders are checked automatically."
        pick.items.isEmpty() -> "Select a tool or version. Shift-click or ⌘-click to select multiple rows."
        one != null -> one.protection ?: one.path.abbreviated().compact(66)
        else -> "${pick.items.size} selected  ·  ${current.sizeLabel(pick.items)}  ·  ${pick.available.size} available to add"
    }
    row {
        caption(hint)
        host("appkit:spacer")
        if (page == Page.Stats) {
            val tool = selected.singleOrNull()?.removePrefix("stats/")
            button(onClick = event { if (tool != null) model.showVersions(tool) }, enabled = tool != null) {
                text("Show Installations")
            }
        } else {
            button(onClick = event { reveal(pick.paths) }, enabled = pick.paths.isNotEmpty()) { text("Show in Finder") }
            if (page.grouped) {
                if (pick.available.isEmpty() && pick.queued.isNotEmpty()) {
                    button(onClick = event { model.remove(pick.queued) }, enabled = !busy) { text("Remove from Bucket") }
                } else {
                    button(onClick = event { model.watcher.add(pick.items) }, enabled = !busy && pick.available.isNotEmpty()) {
                        text(pick.addLabel)
                    }
                }
            }
        }
    }
}

@UiComponent
private fun ComponentScope.bucket(model: Dashboard, current: Snapshot, cleanup: Cleanup) {
    val queued = cleanup.bucket
    val watcher = model.watcher
    val busy = watcher.busy.value
    val order = model.bucket.sort.value
    val table = model.bucket.project(TableInputs(current, cleanup, order)) { bucketTable(cleanup, current, order) }
    val selected = table.selectedKeys.orEmpty()
    val staged = current.inventory?.installations.orEmpty().filter { queued[it.path] == it }
    val total = when {
        queued.isEmpty() -> "0 KB"
        current.inventory == null -> "Checking…"
        staged.size < queued.size -> "${current.sizeLabel(staged)} available"
        else -> current.sizeLabel(staged)
    }
    val large = model.largeBucket.value && queued.isNotEmpty()
    row {
        host("appkit:label", props = mapOf("value" to "Bucket (${queued.size})", "fontSize" to "17"))
        caption(total)
        host("appkit:spacer")
        if (queued.isNotEmpty()) {
            button(onClick = event { model.largeBucket.value = !large }) { text(if (large) "Shrink" else "Enlarge") }
            button(onClick = event { model.remove(selected) }, enabled = !busy && selected.isNotEmpty()) { text("Remove Selected") }
            button(onClick = event { model.remove(queued.keys) }, enabled = !busy) { text("Clear Bucket") }
        }
        button(onClick = event { watcher.emptyBucket { confirmTrash(it, "Estimated size · $total") } },
            enabled = !busy && queued.isNotEmpty() && current.inventory != null) { text("Move to Trash…") }
    }
    if (queued.isEmpty()) host("kuatu:drop")
    else outline(model.bucket.revision, "Bucket", if (large) 232 else 134)
    row {
        caption(watcher.message.value.ifBlank {
            if (queued.isEmpty()) "Files stay in place until you confirm Move to Trash."
            else "Drag more rows here. Press Delete in the bucket to remove a selection without changing files."
        })
        host("appkit:spacer")
    }
}

@UiComponent
fun ComponentScope.dashboard(model: Dashboard) {
    val watcher = model.watcher
    val current = watcher.snapshot.value
    val cleanup = watcher.cleanup.value
    val query = model.query.value.trim()
    val page = model.page.value
    val order = model.main.sort.value
    val expanded = model.expanded.value
    val table = model.main.project(TableInputs(current, cleanup, order, page, query, expanded)) {
        when (page) {
            Page.Stats -> statsTable(cleanup, current, order)
            Page.Folders -> foldersTable(watcher.locations, current.inventory, query, order)
            else -> toolsTable(current, page == Page.New, query, order, expanded, cleanup.bucket.keys)
        }
    }
    host("column", props = mapOf("padding" to "18", "spacing" to "10")) {
        header(model, current)
        navigation(model, current, table)
        outline(model.main.revision, page.title)
        selectionBar(model, table, table.selectedKeys.orEmpty())
        bucket(model, current, cleanup)
    }
}
