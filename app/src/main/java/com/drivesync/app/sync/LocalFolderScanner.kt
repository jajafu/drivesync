package com.drivesync.app.sync

import java.io.File

internal fun <T> collectLocalFolderFiles(
    root: File,
    ignoreHidden: Boolean,
    mapper: (File) -> T
): Map<String, T> {
    val map = mutableMapOf<String, T>()
    root.walkTopDown()
        .onEnter { dir ->
            if (dir == root) {
                true
            } else if (dir.name.startsWith(".trashed")) {
                false
            } else {
                !ignoreHidden || !dir.name.startsWith(".")
            }
        }
        .forEach { file ->
            if (!file.isFile) return@forEach
            val name = file.name
            if (name.endsWith(".drivesync.tmp") || name == ".DS_Store" || name == "Thumbs.db") {
                return@forEach
            }
            if (ignoreHidden && name.startsWith(".")) {
                return@forEach
            }
            val relPath = file.relativeTo(root).path.replace('\\', '/')
            map[relPath] = mapper(file)
        }
    return map
}
