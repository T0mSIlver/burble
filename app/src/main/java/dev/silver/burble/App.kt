package dev.silver.burble

import android.app.Application
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        S3.watchNetwork(this)
        // A dictation this process's predecessor didn't deliver waits on the bubble.
        Dictation.recover(this)
        Kept.expire(this)
        // Other apps' audio pauses while the microphone listens, and plays on after.
        MainScope().launch {
            combine(Dictation.state, Prefs.settings.map { it.pauseAudio }) { st, on -> st == Dictation.State.Listening && on }
                .distinctUntilChanged()
                .collect { if (it) AudioFocus.hold(this@App) else AudioFocus.release(this@App) }
        }
    }
}
