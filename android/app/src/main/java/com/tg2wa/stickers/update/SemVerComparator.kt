package com.tg2wa.stickers.update

/**
 * Compares semantic version strings such as "1.1.0", "v1.0.10", or "1.0".
 */
object SemVerComparator {

    fun normalize(rawVersion: String): String =
        rawVersion.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .substringBefore('-')
            .trim()

    fun parseOrNull(rawVersion: String): List<Int>? {
        val cleaned = normalize(rawVersion)
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split('.')
        val numbers = parts.map { part ->
            part.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        }
        return numbers
    }

    /**
     * Returns > 0 if [first] > [second], 0 if equal, < 0 if [first] < [second].
     * Missing trailing segments (e.g. "1.1" vs "1.1.0") are treated as 0.
     */
    fun compare(first: String, second: String): Int {
        val a = parseOrNull(first) ?: return 0
        val b = parseOrNull(second) ?: return 0
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    fun isNewerVersion(remoteVersion: String, localVersion: String): Boolean {
        val remote = parseOrNull(remoteVersion) ?: return false
        val local = parseOrNull(localVersion) ?: return false
        val maxLen = maxOf(remote.size, local.size)
        for (i in 0 until maxLen) {
            val rv = remote.getOrElse(i) { 0 }
            val lv = local.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    fun shouldAutoNotify(
        remoteVersion: String,
        localVersion: String,
        ignoredVersion: String?
    ): Boolean {
        if (!isNewerVersion(remoteVersion, localVersion)) return false
        val normalizedIgnored = ignoredVersion?.let(::normalize)?.takeIf { it.isNotEmpty() }
            ?: return true
        return normalize(remoteVersion) != normalizedIgnored
    }
}
