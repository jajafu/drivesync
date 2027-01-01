package com.drivesync.app.sync

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalFolderScannerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ignoreHiddenTrue_skipsDotFilesAndDotFolders() {
        val root = tempFolder.newFolder("sync_root")
        File(root, "normal.txt").writeText("ok")
        File(root, ".nomedia").writeText("hidden")
        File(root, ".DS_Store").writeText("mac")
        File(root, ".hidden.drivesync.tmp").writeText("tmp")

        val hiddenDir = File(root, ".git").apply { mkdirs() }
        File(hiddenDir, "config").writeText("inside hidden dir")

        val subDir = File(root, "docs").apply { mkdirs() }
        File(subDir, "note.md").writeText("ok")
        File(subDir, ".secret").writeText("hidden in subdir")
        val nestedHiddenDir = File(subDir, ".cache").apply { mkdirs() }
        File(nestedHiddenDir, "item.bin").writeText("nested hidden")

        val filtered = collectLocalFolderFiles(root, ignoreHidden = true) { it.name }
        assertEquals(setOf("normal.txt", "docs/note.md"), filtered.keys)
    }

    @Test
    fun ignoreHiddenFalse_includesDotFilesAndDotFoldersExceptSystemTmp() {
        val root = tempFolder.newFolder("sync_root_all")
        File(root, "normal.txt").writeText("ok")
        File(root, ".nomedia").writeText("hidden")
        File(root, ".DS_Store").writeText("mac")
        File(root, "a.drivesync.tmp").writeText("tmp")

        val hiddenDir = File(root, ".obsidian").apply { mkdirs() }
        File(hiddenDir, "app.json").writeText("{}")

        val trashedDir = File(root, ".trashed-123").apply { mkdirs() }
        File(trashedDir, "old.txt").writeText("trash")

        val included = collectLocalFolderFiles(root, ignoreHidden = false) { it.name }
        assertEquals(
            setOf("normal.txt", ".nomedia", ".obsidian/app.json"),
            included.keys
        )
    }

    @Test
    fun dotNamedRootFolderItself_isStillScanned() {
        val dotRoot = tempFolder.newFolder(".my_sync_root")
        File(dotRoot, "file.txt").writeText("hello")
        File(dotRoot, ".hidden").writeText("skip")

        val result = collectLocalFolderFiles(dotRoot, ignoreHidden = true) { it.name }
        assertEquals(setOf("file.txt"), result.keys)
    }
}
