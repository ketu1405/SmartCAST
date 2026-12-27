package com.smartcast.mobile.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.smartcast.mobile.SmartCastMobileApp
import com.smartcast.mobile.ui.home.HomeDiscoveryScreen
import com.smartcast.mobile.ui.remote.ActiveRemoteScreen
import com.smartcast.mobile.ui.theme.CineCastTheme

class MainActivity : ComponentActivity() {

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Gracefully continue either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val controller = (application as SmartCastMobileApp).sessionController

        setContent {
            val state by controller.state.collectAsState()
            CineCastTheme {
                if (state.isSessionActive) {
                    ActiveRemoteScreen(
                        state = state,
                        onTogglePlayPause = { controller.togglePlayPause() },
                        onPrev = { controller.prevSlide() },
                        onNext = { controller.nextSlide() },
                        onSeekMs = { controller.seekToMs(it) },
                        onJumpToSlide = { controller.jumpToSlide(it) },
                        onToggleSpotlight = { controller.toggleSpotlight(it) },
                        onZoomPan = { s, x, y -> controller.sendZoomPan(s, x, y) },
                        onRotate90 = { controller.sendRotate90() },
                        onSelectPreset = { controller.applyPreset(it) },
                        onUpdateConfig = { controller.applyConfig(it) },
                        onSetDlnaVideoQuality = { controller.setDlnaVideoQuality(it) },
                        onSetAutoRotatePortraitVideos = { controller.setAutoRotatePortraitVideos(it) },
                        onAppendUris = { controller.appendUris(it) },
                        onMoveQueueItem = { from, to -> controller.moveQueueItem(from, to) },
                        onStopCast = { controller.stopSession() }
                    )
                } else {
                    HomeDiscoveryScreen(
                        state = state,
                        onStartCast = { target, uris -> controller.startCastingToTv(target, uris) },
                        onCastFolder = { treeUri, target -> controller.startCastingFolder(treeUri, target) },
                        onRefreshDiscovery = { controller.refreshDiscovery() },
                        onSetAutoCast = { controller.setAutoCastLastTv(it) },
                        onSelectPreset = { controller.applyPreset(it) },
                        onUpdateConfig = { controller.applyConfig(it) },
                        onSetDlnaVideoQuality = { controller.setDlnaVideoQuality(it) },
                        onSetAutoRotatePortraitVideos = { controller.setAutoRotatePortraitVideos(it) }
                    )
                }
            }
        }
    }
}
