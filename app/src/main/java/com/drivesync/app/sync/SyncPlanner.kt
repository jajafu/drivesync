package com.drivesync.app.sync

import com.drivesync.app.data.ConflictPolicy
import com.drivesync.app.data.SyncDirection
import com.drivesync.app.data.SyncedEntry
import kotlin.math.abs

data class LocalFileSnapshot(
    val relativePath: String,
    val size: Long,
    val modifiedMs: Long,
    val md5Provider: () -> String? = { null }
)

data class RemoteFileSnapshot(
    val relativePath: String,
    val fileId: String,
    val size: Long,
    val modifiedMs: Long,
    val md5: String?
)

sealed class SyncAction {
    abstract val relativePath: String

    data class UploadNew(override val relativePath: String) : SyncAction()
    data class UploadUpdate(override val relativePath: String, val remoteFileId: String) : SyncAction()
    data class DownloadNew(
        override val relativePath: String,
        val remoteFileId: String,
        val remoteModifiedMs: Long
    ) : SyncAction()

    data class DownloadUpdate(
        override val relativePath: String,
        val remoteFileId: String,
        val remoteModifiedMs: Long
    ) : SyncAction()

    data class DeleteLocal(override val relativePath: String) : SyncAction()
    data class TrashRemote(override val relativePath: String, val remoteFileId: String) : SyncAction()
    data class ResolveConflictKeepBoth(
        override val relativePath: String,
        val remoteFileId: String,
        val remoteModifiedMs: Long
    ) : SyncAction()

    data class RecordAlreadySynced(
        override val relativePath: String,
        val remoteFileId: String,
        val localModifiedMs: Long,
        val localSize: Long,
        val remoteModifiedMs: Long,
        val remoteMd5: String?
    ) : SyncAction()
}

object SyncPlanner {
    const val TIME_TOLERANCE_MS = 2_000L

    fun plan(
        direction: SyncDirection,
        conflictPolicy: ConflictPolicy,
        syncDeletions: Boolean,
        localFiles: Map<String, LocalFileSnapshot>,
        remoteFiles: Map<String, RemoteFileSnapshot>,
        previousEntries: Map<String, SyncedEntry>
    ): List<SyncAction> {
        val actions = mutableListOf<SyncAction>()
        val allPaths = (localFiles.keys + remoteFiles.keys).sorted()

        for (path in allPaths) {
            val local = localFiles[path]
            val remote = remoteFiles[path]
            val prev = previousEntries[path]

            when (direction) {
                SyncDirection.TWO_WAY -> planTwoWay(
                    path = path,
                    local = local,
                    remote = remote,
                    prev = prev,
                    conflictPolicy = conflictPolicy,
                    syncDeletions = syncDeletions,
                    out = actions
                )

                SyncDirection.UPLOAD_ONLY -> planUploadOnly(
                    path = path,
                    local = local,
                    remote = remote,
                    prev = prev,
                    syncDeletions = syncDeletions,
                    out = actions
                )

                SyncDirection.DOWNLOAD_ONLY -> planDownloadOnly(
                    path = path,
                    local = local,
                    remote = remote,
                    prev = prev,
                    syncDeletions = syncDeletions,
                    out = actions
                )
            }
        }

        return actions
    }

    private fun planTwoWay(
        path: String,
        local: LocalFileSnapshot?,
        remote: RemoteFileSnapshot?,
        prev: SyncedEntry?,
        conflictPolicy: ConflictPolicy,
        syncDeletions: Boolean,
        out: MutableList<SyncAction>
    ) {
        when {
            local != null && remote != null -> {
                if (areContentEquivalent(local, remote)) {
                    if (prev == null ||
                        prev.remoteFileId != remote.fileId ||
                        abs(prev.lastLocalModifiedMs - local.modifiedMs) > TIME_TOLERANCE_MS ||
                        abs(prev.lastRemoteModifiedMs - remote.modifiedMs) > TIME_TOLERANCE_MS
                    ) {
                        out += SyncAction.RecordAlreadySynced(
                            relativePath = path,
                            remoteFileId = remote.fileId,
                            localModifiedMs = local.modifiedMs,
                            localSize = local.size,
                            remoteModifiedMs = remote.modifiedMs,
                            remoteMd5 = remote.md5
                        )
                    }
                    return
                }

                val localChanged = isLocalChanged(local, prev)
                val remoteChanged = isRemoteChanged(remote, prev)

                when {
                    localChanged && !remoteChanged -> {
                        out += SyncAction.UploadUpdate(path, remote.fileId)
                    }

                    !localChanged && remoteChanged -> {
                        out += SyncAction.DownloadUpdate(path, remote.fileId, remote.modifiedMs)
                    }

                    !localChanged && !remoteChanged -> {
                        // Snapshot matches both sides even though raw timestamps differ
                        return
                    }

                    else -> {
                        // Both sides changed or first-time conflict -> resolve via policy
                        resolveConflict(path, local, remote, conflictPolicy, out)
                    }
                }
            }

            local != null && remote == null -> {
                if (prev != null && syncDeletions && !isLocalChanged(local, prev)) {
                    out += SyncAction.DeleteLocal(path)
                } else {
                    out += SyncAction.UploadNew(path)
                }
            }

            local == null && remote != null -> {
                if (prev != null && syncDeletions && !isRemoteChanged(remote, prev)) {
                    out += SyncAction.TrashRemote(path, remote.fileId)
                } else {
                    out += SyncAction.DownloadNew(path, remote.fileId, remote.modifiedMs)
                }
            }
        }
    }

    private fun planUploadOnly(
        path: String,
        local: LocalFileSnapshot?,
        remote: RemoteFileSnapshot?,
        prev: SyncedEntry?,
        syncDeletions: Boolean,
        out: MutableList<SyncAction>
    ) {
        when {
            local != null && remote == null -> {
                out += SyncAction.UploadNew(path)
            }

            local != null && remote != null -> {
                if (areContentEquivalent(local, remote)) {
                    if (prev == null || prev.remoteFileId != remote.fileId) {
                        out += SyncAction.RecordAlreadySynced(
                            relativePath = path,
                            remoteFileId = remote.fileId,
                            localModifiedMs = local.modifiedMs,
                            localSize = local.size,
                            remoteModifiedMs = remote.modifiedMs,
                            remoteMd5 = remote.md5
                        )
                    }
                } else if (prev == null || isLocalChanged(local, prev) || local.size != remote.size || local.modifiedMs > remote.modifiedMs + TIME_TOLERANCE_MS) {
                    out += SyncAction.UploadUpdate(path, remote.fileId)
                }
            }

            local == null && remote != null -> {
                if (syncDeletions) {
                    out += SyncAction.TrashRemote(path, remote.fileId)
                }
            }
        }
    }

    private fun planDownloadOnly(
        path: String,
        local: LocalFileSnapshot?,
        remote: RemoteFileSnapshot?,
        prev: SyncedEntry?,
        syncDeletions: Boolean,
        out: MutableList<SyncAction>
    ) {
        when {
            remote != null && local == null -> {
                out += SyncAction.DownloadNew(path, remote.fileId, remote.modifiedMs)
            }

            remote != null && local != null -> {
                if (areContentEquivalent(local, remote)) {
                    if (prev == null || prev.remoteFileId != remote.fileId) {
                        out += SyncAction.RecordAlreadySynced(
                            relativePath = path,
                            remoteFileId = remote.fileId,
                            localModifiedMs = local.modifiedMs,
                            localSize = local.size,
                            remoteModifiedMs = remote.modifiedMs,
                            remoteMd5 = remote.md5
                        )
                    }
                } else if (prev == null || isRemoteChanged(remote, prev) || local.size != remote.size || remote.modifiedMs > local.modifiedMs + TIME_TOLERANCE_MS) {
                    out += SyncAction.DownloadUpdate(path, remote.fileId, remote.modifiedMs)
                }
            }

            remote == null && local != null -> {
                if (syncDeletions) {
                    out += SyncAction.DeleteLocal(path)
                }
            }
        }
    }

    private fun resolveConflict(
        path: String,
        local: LocalFileSnapshot,
        remote: RemoteFileSnapshot,
        policy: ConflictPolicy,
        out: MutableList<SyncAction>
    ) {
        when (policy) {
            ConflictPolicy.NEWER_WINS -> {
                if (local.modifiedMs >= remote.modifiedMs) {
                    out += SyncAction.UploadUpdate(path, remote.fileId)
                } else {
                    out += SyncAction.DownloadUpdate(path, remote.fileId, remote.modifiedMs)
                }
            }

            ConflictPolicy.LOCAL_WINS -> {
                out += SyncAction.UploadUpdate(path, remote.fileId)
            }

            ConflictPolicy.REMOTE_WINS -> {
                out += SyncAction.DownloadUpdate(path, remote.fileId, remote.modifiedMs)
            }

            ConflictPolicy.KEEP_BOTH -> {
                out += SyncAction.ResolveConflictKeepBoth(path, remote.fileId, remote.modifiedMs)
            }
        }
    }

    private fun areContentEquivalent(local: LocalFileSnapshot, remote: RemoteFileSnapshot): Boolean {
        if (local.size != remote.size) return false
        if (abs(local.modifiedMs - remote.modifiedMs) <= TIME_TOLERANCE_MS) {
            return true
        }
        if (!remote.md5.isNullOrBlank()) {
            val localMd5 = local.md5Provider()
            if (localMd5 != null && localMd5.equals(remote.md5, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun isLocalChanged(local: LocalFileSnapshot, prev: SyncedEntry?): Boolean {
        if (prev == null) return true
        return local.size != prev.lastLocalSize ||
            abs(local.modifiedMs - prev.lastLocalModifiedMs) > TIME_TOLERANCE_MS
    }

    private fun isRemoteChanged(remote: RemoteFileSnapshot, prev: SyncedEntry?): Boolean {
        if (prev == null) return true
        if (prev.remoteFileId != remote.fileId) return true
        if (!prev.lastRemoteMd5.isNullOrBlank() && !remote.md5.isNullOrBlank()) {
            return !prev.lastRemoteMd5.equals(remote.md5, ignoreCase = true)
        }
        return abs(remote.modifiedMs - prev.lastRemoteModifiedMs) > TIME_TOLERANCE_MS
    }
}
