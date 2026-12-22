package io.heapy.kuatu

import io.heapy.kinetica.appkit.*
import io.heapy.kinetica.application.*
import io.heapy.kinetica.render.HostWidgetFactory
import kotlinx.cinterop.ObjCAction
import platform.AppKit.*
import platform.Foundation.*
import platform.darwin.NSObject

fun main(args: Array<String>) {
    val locations = caches()
    if ("--list" in args) {
        inventory(locations).installations.sortedBy { it.path }.forEach {
            println("${it.source}\t${it.title}\t${it.path}")
        }
        return
    }
    Kuatu(locations).run()
}

private class Kuatu(locations: List<Cache>) : NSObject() {
    private val app = AppKitApplication("Kuatu", quitAfterLastWindow = false)
    private val alerts = Notifications { showNew() }
    private val watcher = Watcher(locations, alerts::send, ::setUnread)
    private val model = Dashboard(watcher, alerts)
    private val status = NSStatusBar.systemStatusBar.statusItemWithLength(NSVariableStatusItemLength)

    private fun setUnread(count: Int) {
        status.button?.title = if (count > 0) " $count" else ""
    }

    private fun showNew() {
        model.switch(Page.New)
        showWindow()
    }

    @ObjCAction
    fun openDashboard(sender: NSObject?) = showWindow()

    private fun showWindow() {
        app.nativeApplication.activateIgnoringOtherApps(true)
        val window = app.window("inventory")
        if (window != null) window.show() else app.openWindow(
            ApplicationWindow("inventory", "Kuatu", WindowSize(1060.0, 760.0), WindowSize(930.0, 610.0)),
            hostWidgets = mapOf(
                "kuatu:icon" to HostWidgetFactory { AppIcon() },
                "kuatu:table" to HostWidgetFactory { NativeTable(model, false) },
                "kuatu:bucket" to HostWidgetFactory { NativeTable(model, true) },
                "kuatu:navigation" to HostWidgetFactory { Navigation(model) },
                "kuatu:search" to HostWidgetFactory { Search(model) },
                "kuatu:drop" to HostWidgetFactory { BucketTarget(model) },
            ),
            callbacks = WindowCallbacks(canClose = { !watcher.busy.value }, closed = { app.hide() }),
        ) { dashboard(model) }
    }

    private fun menus() {
        fun command(id: String, title: String, key: String, action: () -> Unit): MenuItem {
            app.commands.register(ApplicationCommand(id, title, listOf(KeyShortcut(key))) { action() })
            return MenuItem.Command(id)
        }
        val edits = listOf(EditingCommand.CUT to "x", EditingCommand.COPY to "c", EditingCommand.PASTE to "v",
            EditingCommand.SELECT_ALL to "a").map { (edit, key) ->
            val title = edit.name.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            app.editingCommand(edit.name, title, KeyShortcut(key), edit)
            MenuItem.Command(edit.name)
        }
        app.setMenus(listOf(
            ApplicationMenu("Kuatu", listOf(command("hide", "Hide Kuatu", "h", app::hide),
                command("quit", "Quit Kuatu", "q", app::requestQuit))),
            ApplicationMenu("Edit", edits + command("find", "Find…", "f") { app.activeWindow?.focus("search") }),
            ApplicationMenu("Window", listOf(command("open", "Show Kuatu", "1", ::showWindow),
                command("refresh", "Scan Now", "r", watcher::refresh),
                command("close", "Close Window", "w") { app.activeWindow?.close() })),
        ))
    }

    fun run() {
        menus()
        app.install()
        status.button?.apply {
            image = NSImage.imageWithSystemSymbolName("eye", accessibilityDescription = "Show Kuatu")
            target = this@Kuatu
            action = NSSelectorFromString("openDashboard:")
            toolTip = "Kuatu · Toolchain Watcher"
        }
        val notifications = NSNotificationCenter.defaultCenter
        val observer = notifications.addObserverForName(NSApplicationDidBecomeActiveNotification, null, null) {
            alerts.refresh()
            if (app.windows.isEmpty()) showWindow()
        }
        try {
            showWindow()
            app.run()
        } finally {
            notifications.removeObserver(observer)
            NSStatusBar.systemStatusBar.removeStatusItem(status)
            watcher.close()
        }
    }
}
