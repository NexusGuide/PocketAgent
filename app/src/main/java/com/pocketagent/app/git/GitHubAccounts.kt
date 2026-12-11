package com.pocketagent.app.git

import kotlinx.serialization.Serializable

/** One connected GitHub account. The token lives only in [com.pocketagent.app.data.SecureStore] (encrypted). */
@Serializable
data class GitHubAccount(
    val login: String,
    val token: String,
    val id: Long = 0,
    val name: String? = null,
    val email: String? = null,          // public email from /user (null when private)
    val via: String = "token",          // token | device
    val addedAt: Long = 0,
    // v1.3.3: OAuth scopes GitHub reported for the token (X-OAuth-Scopes; null = unknown, e.g. fine-grained tokens),
    // refresh token + expiry for expiring user tokens (0 = never expires), last successful check
    val scopes: String? = null,
    val refreshToken: String? = null,
    val expiresAt: Long = 0,
    val checkedAt: Long = 0,
) {
    /** Commit identity: display name (or login) and the public email, else the GitHub noreply address. */
    fun identity(): Pair<String, String> = (name?.ifBlank { null } ?: login) to (email?.ifBlank { null } ?: GitHubAccounts.noreplyEmail(id, login))
    override fun toString() = "GitHubAccount(login=$login, via=$via)"   // never print the token
}

/** Pure helpers for the multi-account list (unit-tested). */
object GitHubAccounts {
    fun noreplyEmail(id: Long, login: String) = if (id > 0) "$id+$login@users.noreply.github.com" else "$login@users.noreply.github.com"

    /**
     * The account a project uses: its own choice if that account still exists, else the default account,
     * else the first connected one, else null.
     */
    fun resolve(accounts: List<GitHubAccount>, defaultLogin: String?, projectLogin: String?): GitHubAccount? =
        accounts.firstOrNull { projectLogin != null && it.login.equals(projectLogin, true) }
            ?: accounts.firstOrNull { defaultLogin != null && it.login.equals(defaultLogin, true) }
            ?: accounts.firstOrNull()

    /** Adds or replaces (same login, case-insensitive) an account. Returns the new list and default. */
    fun upsert(accounts: List<GitHubAccount>, defaultLogin: String?, a: GitHubAccount, makeDefault: Boolean = false): Pair<List<GitHubAccount>, String?> {
        val i = accounts.indexOfFirst { it.login.equals(a.login, true) }
        val list = if (i >= 0) accounts.toMutableList().also { it[i] = a } else accounts + a
        val def = when {
            makeDefault -> a.login
            defaultLogin == null || list.none { it.login.equals(defaultLogin, true) } -> a.login
            else -> defaultLogin
        }
        return list to def
    }

    /** Removes an account; the default moves to the first remaining account when the default was removed. */
    fun remove(accounts: List<GitHubAccount>, defaultLogin: String?, login: String): Pair<List<GitHubAccount>, String?> {
        val list = accounts.filterNot { it.login.equals(login, true) }
        val def = if (defaultLogin != null && list.any { it.login.equals(defaultLogin, true) }) defaultLogin else list.firstOrNull()?.login
        return list to def
    }
}
