package app.jarvis.assistant.vision

import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.Intent
import app.jarvis.assistant.chat.Conversation

/** Invisible screen that only shows Android's "share your screen with Jarvis?" prompt. */
class ScreenShareActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            ContextCompat.startForegroundService(this, Intent(this, ScreenService::class.java)
                .putExtra(ScreenService.EXTRA_CODE, res.resultCode)
                .putExtra(ScreenService.EXTRA_DATA, res.data))
        } else {
            Eyes.pendingScreen = null
            Conversation.reply(this, "Alright sir, I won't look.")
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            ask.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }
}
