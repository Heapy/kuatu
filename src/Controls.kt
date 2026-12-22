package io.heapy.kuatu

import io.heapy.kinetica.HostNode
import io.heapy.kinetica.render.HostWidget
import kotlinx.cinterop.*
import kotlinx.serialization.json.Json
import platform.AppKit.*
import platform.Foundation.*
import platform.darwin.NSObject

internal class Navigation(model: Dashboard) : HostWidget<NSView> {
    private val controller = NavigationController(model)
    override val view get() = controller.view
    override fun update(node: HostNode) = controller.update(node)
    override fun dispose() = controller.dispose()
}

private class NavigationController(private val model: Dashboard) : NSObject() {
    val view = NSSegmentedControl().apply {
        segmentCount = Page.entries.size.toLong()
        target = this@NavigationController
        action = NSSelectorFromString("changePage:")
        setAccessibilityLabel("View")
        setContentHuggingPriority(750f, NSUserInterfaceLayoutOrientationHorizontal)
    }

    @ObjCAction fun changePage(sender: NSSegmentedControl) {
        Page.entries.getOrNull(sender.selectedSegment.toInt())?.let(model::switch)
    }

    fun update(node: HostNode) {
        Page.entries.forEachIndexed { index, page ->
            val title = if (page == Page.New) "New (${node.props["count"]})" else page.title
            view.setLabel(title, index.toLong())
        }
        view.selectedSegment = Page.valueOf(node.props.getValue("page")).ordinal.toLong()
    }

    fun dispose() { view.target = null; view.action = null }
}

internal class Search(model: Dashboard) : HostWidget<NSView> {
    private val controller = SearchController(model)
    override val view get() = controller.view
    override fun requestFocus() = view.window?.makeFirstResponder(view) == true
    override fun update(node: HostNode) = controller.update(node)
    override fun dispose() = controller.dispose()
}

private class SearchController(private val model: Dashboard) : NSObject(), NSSearchFieldDelegateProtocol {
    val view = NSSearchField().apply {
        delegate = this@SearchController
        setAccessibilityLabel("Filter")
        setContentHuggingPriority(1f, NSUserInterfaceLayoutOrientationHorizontal)
        widthAnchor.constraintGreaterThanOrEqualToConstant(145.0).active = true
    }

    override fun controlTextDidChange(obj: NSNotification) = model.filter(view.stringValue)
    fun update(node: HostNode) {
        val query = node.props.getValue("query")
        if (view.stringValue != query) view.stringValue = query
        view.placeholderString = node.props["placeholder"]
    }
    fun dispose() { view.delegate = null }
}

internal const val DRAG_TYPE = "io.heapy.kuatu.installation"

internal fun Dashboard.droppedItems(info: NSDraggingInfoProtocol): List<Installation> {
    if (info.draggingSource() !is NSOutlineView) return emptyList()
    val values = info.draggingPasteboard().pasteboardItems.orEmpty().filterIsInstance<NSPasteboardItem>()
        .mapNotNull { it.stringForType(DRAG_TYPE) }
    val dragged = try {
        values.flatMap { Json.decodeFromString<List<Installation>>(it) }
    } catch (_: IllegalArgumentException) {
        return emptyList()
    }
    return droppable(dragged)
}

internal fun Dashboard.drop(info: NSDraggingInfoProtocol): Boolean {
    val items = droppedItems(info)
    if (items.isEmpty()) return false
    watcher.add(items)
    return true
}

internal class BucketTarget(model: Dashboard) : HostWidget<NSView> {
    override val view: NSView = DropView(model)
    override fun update(node: HostNode) {}
    override fun dispose() { view.unregisterDraggedTypes() }
}

private class DropView(private val model: Dashboard) : NSView(NSMakeRect(0.0, 0.0, 400.0, 76.0)) {
    private var hot = false
    private val label = NSTextField.labelWithString("Drag tools or versions here, or select rows and press Delete")
    private val icon = NSImageView()

    init {
        registerForDraggedTypes(listOf(DRAG_TYPE))
        heightAnchor.constraintEqualToConstant(76.0).active = true
        setAccessibilityLabel("Drop installations into the bucket")
        icon.image = NSImage.imageWithSystemSymbolName("tray.and.arrow.down", "Add to bucket")
        icon.imageScaling = NSImageScaleProportionallyUpOrDown
        icon.contentTintColor = NSColor.controlAccentColor
        label.textColor = NSColor.secondaryLabelColor
        val content = NSStackView()
        content.addArrangedSubview(icon)
        content.addArrangedSubview(label)
        content.spacing = 12.0
        content.translatesAutoresizingMaskIntoConstraints = false
        addSubview(content)
        icon.widthAnchor.constraintEqualToConstant(26.0).active = true
        icon.heightAnchor.constraintEqualToConstant(26.0).active = true
        content.centerXAnchor.constraintEqualToAnchor(centerXAnchor).active = true
        content.centerYAnchor.constraintEqualToAnchor(centerYAnchor).active = true
    }

    override fun drawRect(dirtyRect: CValue<NSRect>) {
        val color = if (hot) NSColor.controlAccentColor else NSColor.secondaryLabelColor
        val shape = NSBezierPath.bezierPathWithRoundedRect(NSInsetRect(bounds, 1.0, 1.0), 10.0, 10.0)
        color.colorWithAlphaComponent(if (hot) 0.15 else 0.045).setFill()
        shape.fill()
        color.colorWithAlphaComponent(if (hot) 0.95 else 0.4).setStroke()
        shape.lineWidth = if (hot) 2.0 else 1.0
        if (!hot) memScoped { shape.setLineDash(doubleArrayOf(6.0, 4.0).toCValues().getPointer(this), 2, 0.0) }
        shape.stroke()
    }

    private fun highlight(active: Boolean) {
        if (hot != active) {
            hot = active
            needsDisplay = true
            label.stringValue = if (active) "Release to add to the bucket" else "Drag tools or versions here, or select rows and press Delete"
        }
    }
    override fun draggingEntered(sender: NSDraggingInfoProtocol): ULong {
        highlight(model.droppedItems(sender).isNotEmpty())
        return if (hot) NSDragOperationCopy else NSDragOperationNone
    }
    override fun draggingUpdated(sender: NSDraggingInfoProtocol) = if (hot) NSDragOperationCopy else NSDragOperationNone
    override fun draggingExited(sender: NSDraggingInfoProtocol?) = highlight(false)
    override fun prepareForDragOperation(sender: NSDraggingInfoProtocol) = hot
    override fun performDragOperation(sender: NSDraggingInfoProtocol): Boolean {
        highlight(false)
        return model.drop(sender)
    }
}
