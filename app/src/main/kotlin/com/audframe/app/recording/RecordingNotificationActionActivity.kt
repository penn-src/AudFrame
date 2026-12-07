package com.audframe.app.recording

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** Brings notification resume through a visible Activity before routing back to the FGS. */
class RecordingNotificationActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent.getStringExtra(EXTRA_ACTION)
        if (action == RecordingForegroundService.ACTION_PAUSE ||
            action == RecordingForegroundService.ACTION_RESUME ||
            action == RecordingForegroundService.ACTION_STOP
        ) {
            startService(RecordingForegroundService.visibleActivityActionIntent(this, action))
        }
        finish()
    }

    companion object {
        private const val EXTRA_ACTION = "recording_action"

        fun createIntent(context: Context, action: String): Intent =
            Intent(context, RecordingNotificationActionActivity::class.java)
                .putExtra(EXTRA_ACTION, action)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
