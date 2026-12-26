package com.example.omnilive

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.omnilive.ui.theme.OmniLiveTheme

class MainActivity : ComponentActivity() {
    private val liveViewModel: LiveViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) liveViewModel.startCall() else liveViewModel.showMicrophonePermissionNotice()
            }
            OmniLiveTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainNavigation(onRequestMicrophone = { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) }, liveViewModel)
                }
            }
        }
    }

    override fun onResume() { super.onResume(); liveViewModel.refreshPermissionState() }

    override fun onStop() {
        if (!isChangingConfigurations && liveViewModel.state.value.active) liveViewModel.stopCall()
        super.onStop()
    }
}
