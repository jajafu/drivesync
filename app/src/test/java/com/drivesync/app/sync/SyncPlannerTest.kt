package com.drivesync.app.sync

import com.drivesync.app.data.ConflictPolicy
import com.drivesync.app.data.SyncDirection
import com.drivesync.app.data.SyncedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlannerTest {

    @Test
    fun twoWay_uploadsNewLocalAndDownloadsNewRemote() {
        val local = mapOf(
            "notes/a.txt" to LocalFileSnapshot("notes/a.txt", size = 100, modifiedMs = 10_000L)
        )
        val remote = mapOf(
            "notes/b.txt" to RemoteFileSnapshot("notes/b.txt", fileId = "r-b", size = 200, modifiedMs = 20_000L, md5 = "bbb")
        )

        val actions = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = true,
            localFiles = local,
            remoteFiles = remote,
            previousEntries = emptyMap()
        )

        assertEquals(
            listOf(
                SyncAction.UploadNew("notes/a.txt"),
                SyncAction.DownloadNew("notes/b.txt", "r-b", 20_000L)
            ),
            actions
        )
    }

    @Test
    fun twoWay_conflictNewerWins_picksNewerTimestamp() {
        val prev = mapOf(
            "doc.md" to SyncedEntry("t1", "doc.md", false, "r-doc", 10_000L, 50, 10_000L, "oldmd5", 10_000L)
        )
        val localNewer = mapOf(
            "doc.md" to LocalFileSnapshot("doc.md", size = 60, modifiedMs = 50_000L)
        )
        val remoteOlder = mapOf(
            "doc.md" to RemoteFileSnapshot("doc.md", "r-doc", size = 55, modifiedMs = 30_000L, md5 = "newmd5")
        )

        val actionsLocalWins = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = localNewer,
            remoteFiles = remoteOlder,
            previousEntries = prev
        )
        assertEquals(listOf(SyncAction.UploadUpdate("doc.md", "r-doc")), actionsLocalWins)

        val remoteNewer = mapOf(
            "doc.md" to RemoteFileSnapshot("doc.md", "r-doc", size = 55, modifiedMs = 90_000L, md5 = "newmd5")
        )
        val actionsRemoteWins = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = localNewer,
            remoteFiles = remoteNewer,
            previousEntries = prev
        )
        assertEquals(listOf(SyncAction.DownloadUpdate("doc.md", "r-doc", 90_000L)), actionsRemoteWins)
    }

    @Test
    fun twoWay_conflictKeepBoth_emitsKeepBothAction() {
        val prev = mapOf(
            "photo.jpg" to SyncedEntry("t1", "photo.jpg", false, "r-1", 10_000L, 100, 10_000L, "m0", 10_000L)
        )
        val actions = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH,
            syncDeletions = false,
            localFiles = mapOf("photo.jpg" to LocalFileSnapshot("photo.jpg", 120, 40_000L)),
            remoteFiles = mapOf("photo.jpg" to RemoteFileSnapshot("photo.jpg", "r-1", 130, 50_000L, "m2")),
            previousEntries = prev
        )
        assertEquals(
            listOf(SyncAction.ResolveConflictKeepBoth("photo.jpg", "r-1", 50_000L)),
            actions
        )
    }

    @Test
    fun twoWay_sameMd5WithDifferentTimestamp_doesNotReupload() {
        val actions = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = mapOf(
                "same.bin" to LocalFileSnapshot("same.bin", 512, 100_000L, md5Provider = { "abc123" })
            ),
            remoteFiles = mapOf(
                "same.bin" to RemoteFileSnapshot("same.bin", "r-same", 512, 200_000L, md5 = "ABC123")
            ),
            previousEntries = emptyMap()
        )
        assertEquals(1, actions.size)
        assertTrue(actions.first() is SyncAction.RecordAlreadySynced)
    }

    @Test
    fun twoWay_deletionPropagation_respectsSyncDeletionsFlag() {
        val prev = mapOf(
            "removed_remote.txt" to SyncedEntry("t1", "removed_remote.txt", false, "r-1", 10_000L, 10, 10_000L, "m1", 10_000L),
            "removed_local.txt" to SyncedEntry("t1", "removed_local.txt", false, "r-2", 10_000L, 20, 10_000L, "m2", 10_000L)
        )
        val local = mapOf(
            "removed_remote.txt" to LocalFileSnapshot("removed_remote.txt", 10, 10_000L)
        )
        val remote = mapOf(
            "removed_local.txt" to RemoteFileSnapshot("removed_local.txt", "r-2", 20, 10_000L, "m2")
        )

        val withDeletes = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = true,
            localFiles = local,
            remoteFiles = remote,
            previousEntries = prev
        )
        assertEquals(
            listOf(
                SyncAction.TrashRemote("removed_local.txt", "r-2"),
                SyncAction.DeleteLocal("removed_remote.txt")
            ),
            withDeletes
        )

        val withoutDeletes = SyncPlanner.plan(
            direction = SyncDirection.TWO_WAY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = local,
            remoteFiles = remote,
            previousEntries = prev
        )
        assertEquals(
            listOf(
                SyncAction.DownloadNew("removed_local.txt", "r-2", 10_000L),
                SyncAction.UploadNew("removed_remote.txt")
            ),
            withoutDeletes
        )
    }

    @Test
    fun uploadOnly_andDownloadOnly_respectDirection() {
        val local = mapOf("local.txt" to LocalFileSnapshot("local.txt", 10, 50_000L))
        val remote = mapOf("remote.txt" to RemoteFileSnapshot("remote.txt", "r-rem", 20, 50_000L, "m"))

        val uploadOnly = SyncPlanner.plan(
            direction = SyncDirection.UPLOAD_ONLY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = local,
            remoteFiles = remote,
            previousEntries = emptyMap()
        )
        assertEquals(listOf(SyncAction.UploadNew("local.txt")), uploadOnly)

        val downloadOnly = SyncPlanner.plan(
            direction = SyncDirection.DOWNLOAD_ONLY,
            conflictPolicy = ConflictPolicy.NEWER_WINS,
            syncDeletions = false,
            localFiles = local,
            remoteFiles = remote,
            previousEntries = emptyMap()
        )
        assertEquals(listOf(SyncAction.DownloadNew("remote.txt", "r-rem", 50_000L)), downloadOnly)
    }
}
