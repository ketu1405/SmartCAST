package com.smartcast.tv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.smartcast.protocol.BufferState
import com.smartcast.tv.renderer.CollageStage
import com.smartcast.tv.renderer.VideoPlayerLayer
import com.smartcast.tv.ui.screens.TvLoadingScreen
import com.smartcast.tv.ui.theme.TvCinemaTheme
import com.smartcast.tv.ui.theme.TvPalette
import com.smartcast.tv.viewmodel.TvCastViewModel
import com.smartcast.tv.viewmodel.TvScreenMode

class MainActivity : ComponentActivity() {

    private val viewModel: TvCastViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            TvCinemaTheme {
                TvReceiverApp(viewModel = viewModel)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val state = viewModel.uiState.value
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                viewModel.toggleSettings()
                return true
            }

            KeyEvent.KEYCODE_BACK -> {
                if (viewModel.handleBackPress()) {
                    return true
                }
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (state.screenMode == TvScreenMode.PLAYBACK) {
                    viewModel.togglePlayPause()
                    return true
                }
            }

            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (state.screenMode == TvScreenMode.PLAYBACK) {
                    viewModel.advanceSlide(forward = true)
                    viewModel.wakeHud()
                    return true
                }
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (state.screenMode == TvScreenMode.PLAYBACK) {
                    viewModel.advanceSlide(forward = false)
                    viewModel.wakeHud()
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (state.screenMode == TvScreenMode.PLAYBACK && !state.isHudVisible && !state.isSettingsOpen) {
                    viewModel.wakeHud()
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (state.screenMode == TvScreenMode.PLAYBACK && !state.isHudVisible && !state.isSettingsOpen) {
                    viewModel.advanceSlide(forward = false)
                    viewModel.wakeHud()
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (state.screenMode == TvScreenMode.PLAYBACK && !state.isHudVisible && !state.isSettingsOpen) {
                    viewModel.advanceSlide(forward = true)
                    viewModel.wakeHud()
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (state.screenMode == TvScreenMode.PLAYBACK && !state.isHudVisible && !state.isSettingsOpen) {
                    viewModel.wakeHud()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}

@Composable
private fun TvReceiverApp(viewModel: TvCastViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var minSplashDone by remember { mutableStateOf(false) }
    var forceDismissSplash by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(800L)
        minSplashDone = true
        delay(2_700L)
        forceDismissSplash = true
    }

    val receiverReady = uiState.capabilities != null && uiState.nsdPort > 0
    val showSplash = uiState.screenMode == TvScreenMode.AMBIENT_IDLE &&
        !forceDismissSplash &&
        !(minSplashDone && receiverReady)

    val loadingStatus = when {
        uiState.capabilities == null -> "Checking display & video decoders…"
        uiState.nsdPort <= 0 -> "Starting SmartCAST receiver…"
        else -> "Ready to cast on Wi-Fi"
    }

    Box(modifier = Modifier.fillMaxSize().background(TvPalette.Obsidian)) {
        when (uiState.screenMode) {
            TvScreenMode.AMBIENT_IDLE -> {
                AmbientIdleScreen(
                    uiState = uiState,
                    onOpenSettings = { viewModel.toggleSettings() }
                )
            }

            TvScreenMode.PLAYBACK -> {
                // Seamless crossfade alpha between photo/collage stage and pre-rolled ExoPlayer
                val videoAlpha by animateFloatAsState(
                    targetValue = if (uiState.isVideoLayerActive && uiState.bufferState != BufferState.PREBUFFERING) 1f else 0f,
                    animationSpec = tween(durationMillis = 500),
                    label = "videoCrossfadeAlpha"
                )

                CollageStage(
                    activeSlide = uiState.activeSlide,
                    mediaBaseUrl = uiState.mediaBaseUrl,
                    sessionToken = uiState.sessionToken,
                    screenWidth = uiState.capabilities?.screenWidth ?: 1920,
                    screenHeight = uiState.capabilities?.screenHeight ?: 1080,
                    config = uiState.config,
                    isPlaying = uiState.isPlaying,
                    activeSpotlightTileId = uiState.activeSpotlightTileId,
                    manualTransform = uiState.manualTransform
                )

                VideoPlayerLayer(
                    player = viewModel.exoPlayer,
                    alphaProvider = { videoAlpha },
                    manualTransform = uiState.manualTransform
                )

                if (uiState.bufferState == BufferState.PREBUFFERING) {
                    BufferProgressRing(
                        percent = uiState.bufferPercent,
                        measuredLanMbps = uiState.measuredLanMbps,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                PlaybackHudOverlay(
                    uiState = uiState,
                    onPrev = { viewModel.advanceSlide(forward = false); viewModel.wakeHud() },
                    onPlayPause = { viewModel.togglePlayPause() },
                    onNext = { viewModel.advanceSlide(forward = true); viewModel.wakeHud() },
                    onToggleSpotlight = { viewModel.toggleSpotlightNextTile() },
                    onOpenSettings = { viewModel.toggleSettings() }
                )
            }

            TvScreenMode.DIAGNOSTIC_4K_TEST -> {
                Local4kTestScreen(
                    uiState = uiState,
                    onClose = { viewModel.close4kTest() }
                )
            }
        }

        // TV Settings side drawer
        AnimatedVisibility(
            visible = uiState.isSettingsOpen,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            TvSettingsDrawer(
                uiState = uiState,
                onRenameTv = { viewModel.renameTv(it) },
                onSetCacheCapMb = { viewModel.setCacheCapMb(it) },
                onClearCache = { viewModel.clearCacheNow() },
                onToggleOverscan = { viewModel.toggleOverscanSafe() },
                onToggleAmbientAudio = { viewModel.toggleAmbientAudio() },
                onOpen4kTest = { viewModel.open4kTest() },
                onDismiss = { viewModel.closeSettings() }
            )
        }

        // Subtle transient toast pill
        AnimatedVisibility(
            visible = uiState.statusNotice != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 36.dp)
        ) {
            uiState.statusNotice?.let { notice ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE6141A27))
                        .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(50))
                        .padding(horizontal = 22.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = notice,
                        color = TvPalette.TextPrimary,
                        fontSize = 16.sp
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showSplash,
            exit = fadeOut(animationSpec = tween(durationMillis = 420))
        ) {
            TvLoadingScreen(statusText = loadingStatus)
        }
    }
}
