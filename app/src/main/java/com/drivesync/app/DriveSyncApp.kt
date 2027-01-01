package com.drivesync.app

import android.app.Application
import com.drivesync.app.auth.GoogleDriveAuthManager
import com.drivesync.app.data.DriveSyncDatabase
import com.drivesync.app.data.SyncRepository
import com.drivesync.app.drive.GoogleDriveClient
import com.drivesync.app.scheduler.SyncScheduler
import com.drivesync.app.sync.SyncEngine
import com.drivesync.app.update.AppUpdateManager

class DriveSyncApp : Application() {

    lateinit var database: DriveSyncDatabase
        private set

    lateinit var repository: SyncRepository
        private set

    lateinit var driveClient: GoogleDriveClient
        private set

    lateinit var authManager: GoogleDriveAuthManager
        private set

    lateinit var syncEngine: SyncEngine
        private set

    lateinit var scheduler: SyncScheduler
        private set

    lateinit var updateManager: AppUpdateManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = DriveSyncDatabase(this)
        repository = SyncRepository(database)
        driveClient = GoogleDriveClient()
        authManager = GoogleDriveAuthManager(this, driveClient)
        syncEngine = SyncEngine(this, repository, authManager, driveClient)
        scheduler = SyncScheduler(this, repository)
        updateManager = AppUpdateManager(this)
        scheduler.reconcile()
    }
}
