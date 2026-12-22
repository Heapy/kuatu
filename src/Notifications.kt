package io.heapy.kuatu

import io.heapy.kinetica.store
import kotlinx.cinterop.ObjCSignatureOverride
import platform.AppKit.NSWorkspace
import platform.Foundation.*
import platform.UserNotifications.*
import platform.darwin.*

enum class Permission { Unavailable, Unknown, Off, On, Error }

class Notifications(private val show: () -> Unit) : NSObject(), UNUserNotificationCenterDelegateProtocol {
    private val center = if (NSBundle.mainBundle.bundleIdentifier == "io.heapy.kuatu") {
        UNUserNotificationCenter.currentNotificationCenter()
    } else null
    val permission = store(if (center == null) Permission.Unavailable else Permission.Unknown)

    init {
        center?.delegate = this
        refresh()
    }

    fun refresh() {
        center?.getNotificationSettingsWithCompletionHandler { settings ->
            val status = when (settings?.authorizationStatus) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional -> Permission.On
                UNAuthorizationStatusDenied -> Permission.Off
                UNAuthorizationStatusNotDetermined -> Permission.Unknown
                else -> Permission.Error
            }
            dispatch_async(dispatch_get_main_queue()) { permission.value = status }
        }
    }

    fun configure() {
        when (permission.value) {
            Permission.On, Permission.Off -> NSURL.URLWithString("x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=io.heapy.kuatu")
                ?.let { NSWorkspace.sharedWorkspace.openURL(it) }
            else -> center?.requestAuthorizationWithOptions(UNAuthorizationOptionAlert) { _, error ->
                if (error == null) refresh() else failed()
            }
        }
    }

    private fun failed() {
        dispatch_async(dispatch_get_main_queue()) { permission.value = Permission.Error }
    }

    fun send(items: List<Installation>) {
        val content = UNMutableNotificationContent()
        content.setTitle(items.singleOrNull()?.let { "${it.title} installed" } ?: "${items.size} new tool installations")
        content.setBody(items.singleOrNull()?.let { "Detected in ${it.source}" }
            ?: items.joinToString(limit = 4, truncated = "…") { it.title })
        center?.addNotificationRequest(
            UNNotificationRequest.requestWithIdentifier(NSUUID().UUIDString, content, null),
        ) { error -> if (error != null) refresh() }
    }

    @ObjCSignatureOverride
    override fun userNotificationCenter(
        center: UNUserNotificationCenter, willPresentNotification: UNNotification,
        withCompletionHandler: (ULong) -> Unit,
    ) = withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList)

    @ObjCSignatureOverride
    override fun userNotificationCenter(
        center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit,
    ) {
        dispatch_async(dispatch_get_main_queue()) { show() }
        withCompletionHandler()
    }
}
