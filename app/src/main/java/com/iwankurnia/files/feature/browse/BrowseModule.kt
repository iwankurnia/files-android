package com.iwankurnia.files.feature.browse

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

/** Called once from FilesApplication.onCreate. Cheap: no disk or network. */
object BrowseModule {
    /** The channel FileOpService posts copy/move progress to. */
    const val CHANNEL_FILE_OPS = "file_ops"

    fun init(app: Application) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_FILE_OPS, "File operations", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of copies, moves and other long file jobs"
                setShowBadge(false)
            },
        )
    }
}
