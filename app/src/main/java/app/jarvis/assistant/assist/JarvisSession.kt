package app.jarvis.assistant.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionSession
import app.jarvis.assistant.ListenerService
import app.jarvis.assistant.overlay.Bubble
import app.jarvis.assistant.ui.MainActivity

/**
 * What happens when you call up the phone's assistant (side button, corner swipe) with Jarvis
 * picked: Jarvis starts listening for a command right away, shown in the floating bubble so the
 * app you're in stays on screen. If Jarvis isn't running yet, the app opens and starts listening.
 */
class JarvisSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val ctx = context.applicationContext
        if (ListenerService.isRunning && Settings.canDrawOverlays(ctx)) {
            ctx.startService(Intent(ctx, ListenerService::class.java).setAction(ListenerService.ACTION_TEST))
            Bubble.show(ctx, force = true)
        } else {
            startAssistantActivity(
                Intent(ctx, MainActivity::class.java)
                    .putExtra("autostart", true).putExtra(MainActivity.EXTRA_TALK, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        // Jarvis has no assistant panel of its own; get out of the way immediately.
        Handler(Looper.getMainLooper()).post { hide() }
    }
}
