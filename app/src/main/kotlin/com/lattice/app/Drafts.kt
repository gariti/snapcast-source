package com.lattice.app

import android.content.Context
import com.lattice.app.SessProtocol.Key

/**
 * Prompt drafts survive the process: every draft is mirrored into the prefs
 * file under `draft:<b>/<s>` and loaded back into [Sessions] at start.
 */
object Drafts {
    fun load(context: Context, sessions: Sessions) {
        val prefs = Prefs.of(context)
        for ((k, v) in prefs.all) {
            if (!k.startsWith(Prefs.DRAFT_PREFIX) || v !is String) continue
            val rest = k.removePrefix(Prefs.DRAFT_PREFIX)
            val slash = rest.indexOf('/')
            if (slash < 0) continue
            val key = Key(rest.substring(0, slash), rest.substring(slash + 1))
            if (sessions.draft(key).isEmpty()) sessions.setDraft(key, v)
        }
    }

    fun save(context: Context, sessions: Sessions, key: Key, text: String) {
        sessions.setDraft(key, text)
        val name = Prefs.DRAFT_PREFIX + key.b + "/" + key.s
        Prefs.of(context).edit().apply { if (text.isEmpty()) remove(name) else putString(name, text) }.apply()
    }
}
