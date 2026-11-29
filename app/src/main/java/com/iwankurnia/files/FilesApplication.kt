package com.iwankurnia.files

import android.app.Application
import com.iwankurnia.files.feature.browse.BrowseModule
import com.iwankurnia.files.feature.network.NetworkModule
import com.iwankurnia.files.feature.vault.VaultModule

class FilesApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Each feature wires itself up here; keep these calls cheap (no disk or network on the main thread).
        BrowseModule.init(this)
        VaultModule.init(this)
        NetworkModule.init(this)
    }
}
