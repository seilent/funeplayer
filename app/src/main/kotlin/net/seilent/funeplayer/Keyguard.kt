package net.seilent.funeplayer

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import androidx.annotation.VisibleForTesting

enum class Dismissal { Done, Failed, Cancelled }

interface Keyguard {
    val locked: Boolean
    val secure: Boolean

    fun dismiss(activity: Activity, done: (Dismissal) -> Unit)

    companion object {
        @VisibleForTesting
        internal var of: (Context) -> Keyguard = { SystemKeyguard(it.getSystemService(KeyguardManager::class.java)) }
    }
}

private class SystemKeyguard(private val km: KeyguardManager) : Keyguard {
    override val locked: Boolean get() = km.isKeyguardLocked

    override val secure: Boolean get() = km.isKeyguardSecure

    override fun dismiss(activity: Activity, done: (Dismissal) -> Unit) {
        km.requestDismissKeyguard(
            activity,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = done(Dismissal.Done)

                override fun onDismissError() = done(Dismissal.Failed)

                override fun onDismissCancelled() = done(Dismissal.Cancelled)
            },
        )
    }
}
