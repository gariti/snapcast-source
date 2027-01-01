package com.lattice.app

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Private copies of desk files, for viewing and handing out. Kept under the
 * pairing they came from, each in a folder nothing else will ever use (a share
 * granted on one copy can never come to mean another file), and dropped after
 * an hour or when the pairing changes.
 */
object FileCache {
    private const val KEEP_MS = 60 * 60 * 1000L

    /** This pairing's folder, after dropping what should not be there. */
    @Synchronized
    fun check(ctx: Context): File {
        val prefs = Prefs.of(ctx)
        val now = sha(prefs.getString(Prefs.KEY_PSK, "").orEmpty() + "|" + (DevicePairing.get(ctx)?.hk ?: "")).take(24)
        val top = File(ctx.cacheDir, "files")
        val dir = File(top, now)
        top.listFiles()?.filter { it.name != now }?.forEach { it.deleteRecursively() }
        val old = System.currentTimeMillis() - KEEP_MS
        dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
        dir.mkdirs()
        return dir
    }

    fun fresh(ctx: Context): File = File(check(ctx), UUID.randomUUID().toString()).apply { mkdirs() }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
