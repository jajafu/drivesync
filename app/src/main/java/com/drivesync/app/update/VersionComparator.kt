package com.drivesync.app.update

object VersionComparator {
    /**
     * Returns true if [remoteVersion] is strictly newer than [currentVersion].
     * Supports optional leading "v" (e.g., "v1.2.3") and ignores pre-release suffix comparisons
     * except preferring stable over pre-release when numeric segments match.
     */
    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        val remote = parse(remoteVersion)
        val current = parse(currentVersion)

        val maxLen = maxOf(remote.numbers.size, current.numbers.size)
        for (i in 0 until maxLen) {
            val r = remote.numbers.getOrElse(i) { 0 }
            val c = current.numbers.getOrElse(i) { 0 }
            if (r != c) return r > c
        }

        // Same numeric version: stable (no suffix) is newer than pre-release
        return !remote.hasPreRelease && current.hasPreRelease
    }

    private data class ParsedVersion(
        val numbers: List<Int>,
        val hasPreRelease: Boolean
    )

    private fun parse(raw: String): ParsedVersion {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val hasPre = cleaned.contains("-")
        val numericPart = cleaned.substringBefore("-").substringBefore("+")
        val nums = numericPart.split(".").map { segment ->
            segment.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return ParsedVersion(nums, hasPre)
    }
}
