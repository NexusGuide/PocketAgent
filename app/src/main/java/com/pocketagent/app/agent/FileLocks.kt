package com.pocketagent.app.agent

/**
 * Advisory per-file locks between parallel sub-agents of one chat: the first writer of a path owns it until it
 * finishes; other writers get a clear error instead of silently overwriting each other's work. Thread-safe.
 */
class FileLockTable {
    private val owners = HashMap<String, String>()   // normalized path → owner id

    private fun norm(p: String) = p.trim().replace('\\', '/').removePrefix("./").trimStart('/').lowercase()

    /** Returns null when [owner] now holds [path], else the id of the current owner. */
    @Synchronized fun tryAcquire(path: String, owner: String): String? {
        val k = norm(path)
        val cur = owners[k]
        if (cur == null || cur == owner) { owners[k] = owner; return null }
        return cur
    }

    @Synchronized fun owner(path: String): String? = owners[norm(path)]

    @Synchronized fun releaseAll(owner: String): Int { val n = owners.values.count { it == owner }; owners.values.removeAll { it == owner }; return n }

    @Synchronized fun clear() = owners.clear()

    @Synchronized fun held(owner: String): List<String> = owners.filterValues { it == owner }.keys.sorted()
}
