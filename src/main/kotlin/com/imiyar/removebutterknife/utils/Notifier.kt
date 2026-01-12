package com.imiyar.removebutterknife.utils

import com.intellij.notification.Notification
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

object Notifier {

    private const val GROUP_ID = "RemoveButterKnife.Notifications"

    private fun createNotification(title: String = "RemoveButterKnife",
                                   content: String,
                                   type: NotificationType): Notification {
        return Notification(
            GROUP_ID,
            title,
            content,
            type
        )
    }

    fun notifyError(project: Project, content: String) {
        createNotification(content = content, type = NotificationType.ERROR)
            .notify(project)
    }

    fun notifyInfo(project: Project, content: String) {
        createNotification(content = content, type = NotificationType.INFORMATION)
            .notify(project)
    }

    fun notifyWarning(project: Project, content: String) {
        createNotification(content = content, type = NotificationType.WARNING)
            .notify(project)
    }
}