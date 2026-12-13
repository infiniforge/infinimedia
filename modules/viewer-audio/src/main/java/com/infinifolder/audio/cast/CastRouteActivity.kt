package com.infinifolder.audio.cast

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.mediarouter.app.MediaRouteButton
import androidx.core.content.ContextCompat
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener

/** Hosts the Cast route chooser and returns to the player when it closes. */
class CastRouteActivity : AppCompatActivity() {
    companion object {
        fun show(activity: Activity) {
            activity.startActivity(Intent(activity, CastRouteActivity::class.java))
        }
    }

    private var castContext: CastContext? = null
    private var chooserWasVisible = false
    private var leftForSystemChooser = false
    private val fragmentCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: FragmentManager, fragment: Fragment) {
            if (fragment is DialogFragment) chooserWasVisible = true
        }
        override fun onFragmentViewDestroyed(fm: FragmentManager, fragment: Fragment) {
            if (chooserWasVisible && fragment is DialogFragment && !isFinishing && !isChangingConfigurations) finish()
        }
        override fun onFragmentDetached(fm: FragmentManager, fragment: Fragment) {
            if (chooserWasVisible && fragment is DialogFragment && !isFinishing && !isChangingConfigurations) finish()
        }
    }
    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) { finish() }
        override fun onSessionStarted(session: CastSession, sessionId: String) { finish() }
        override fun onSessionStartFailed(session: CastSession, error: Int) { finish() }
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) { finish() }
        override fun onSessionEnding(session: CastSession) { finish() }
        override fun onSessionEnded(session: CastSession, error: Int) { finish() }
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The native chooser/controller is the entire UI. Keep its host transparent
        // so dismissal or Stop cast cannot expose an obsolete device-picker screen.
        val layout = FrameLayout(this)
        val button = MediaRouteButton(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        layout.addView(button, FrameLayout.LayoutParams(1, 1))
        setContentView(layout)
        try {
            supportFragmentManager.registerFragmentLifecycleCallbacks(fragmentCallbacks, false)
            castContext = CastContext.getSharedInstance(applicationContext)
            castContext?.sessionManager?.addSessionManagerListener(sessionListener, CastSession::class.java)
            CastButtonFactory.setUpMediaRouteButton(applicationContext, ContextCompat.getMainExecutor(this), button)
                .addOnSuccessListener(this) {
                    button.post {
                        if (!isFinishing && supportFragmentManager.fragments.none { it is DialogFragment }) {
                            if (!button.showDialog()) finish()
                        }
                    }
                }
                .addOnFailureListener(this) { showUnavailable() }
        } catch (_: Exception) {
            showUnavailable()
        }
    }

    private fun showUnavailable() {
        Toast.makeText(this, "Google Cast is unavailable on this device", Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onPause() {
        super.onPause()
        // On Android 13+ the chooser may be a separate system activity.
        if (!isFinishing) leftForSystemChooser = true
    }

    override fun onResume() {
        super.onResume()
        if (leftForSystemChooser && !isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(fragmentCallbacks)
        castContext?.sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java)
        super.onDestroy()
    }
}
