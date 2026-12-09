package com.lattice.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * The trusted door into a session page. NOT exported: only this app (its
 * agent notifications and the Converse tile, through immutable
 * PendingIntents) can start it, so what it carries may open a page in
 * conversation mode. MainActivity is the launcher and exported; what IT is
 * handed by an intent may only navigate ([SessionLogic.open]).
 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OpenGate.offer(
            SessionLogic.OpenRequest(
                session = intent.getStringExtra(EXTRA_SESSION),
                converse = intent.getBooleanExtra(EXTRA_CONVERSE, false),
                trusted = true,
            ),
        )
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    companion object {
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_CONVERSE = "converse"

        fun intent(context: Context, session: String?, converse: Boolean): Intent =
            Intent(context, OpenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_SESSION, session)
                .putExtra(EXTRA_CONVERSE, converse)
    }
}

/** The one trusted request in flight, in memory only: handed from [OpenActivity] to MainActivity. */
object OpenGate {
    @Volatile private var pending: SessionLogic.OpenRequest? = null
    fun offer(r: SessionLogic.OpenRequest) { pending = r }
    fun take(): SessionLogic.OpenRequest? = pending.also { pending = null }
}
