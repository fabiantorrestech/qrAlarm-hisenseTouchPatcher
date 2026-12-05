package com.sweak.qralarm.sync

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.sweak.qralarm.app.activity.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Opens when the phone's camera app scans the pairing QR code shown on the other device
 * (a qralarmsync://pair link). Saves the pairing and returns to the app. No screen of its own.
 */
@AndroidEntryPoint
class SyncPairActivity : ComponentActivity() {

    @Inject
    lateinit var syncCoordinator: SyncCoordinator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString
        lifecycleScope.launch {
            val result = if (link != null) {
                syncCoordinator.join(link)
            } else {
                SyncCoordinator.JoinResult.NotAPairingCode
            }
            Toast.makeText(
                this@SyncPairActivity,
                if (result == SyncCoordinator.JoinResult.Joined) {
                    "Paired. Alarms will sync with your other device."
                } else {
                    result.message
                },
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(this@SyncPairActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
            finish()
        }
    }
}
