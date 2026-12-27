package com.smartcast.mobile.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartcast.mobile.SmartCastMobileApp
import com.smartcast.mobile.data.SavedTvTarget
import com.smartcast.mobile.data.toSavedTarget
import com.smartcast.mobile.discovery.TvProtocol
import com.smartcast.mobile.ui.remote.PillChip
import com.smartcast.mobile.ui.theme.CineCastTheme
import com.smartcast.mobile.ui.theme.CinePalette
import com.smartcast.protocol.MoodPreset

/**
 * Translucent floating bottom-sheet Share target handling `ACTION_SEND` & `ACTION_SEND_MULTIPLE`
 * directly over Google Photos, Gallery, or any file manager without hijacking the full screen.
 */
class ShareCastActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val sharedUris = extractSharedMediaUris(intent)
        if (sharedUris.isEmpty()) {
            finish()
            return
        }

        val controller = (application as SmartCastMobileApp).sessionController
        val photoCount = sharedUris.count { !isVideoUri(it) }
        val videoCount = sharedUris.size - photoCount

        setContent {
            val state by controller.state.collectAsState()
            var selectedPreset by remember { mutableStateOf(state.config.preset) }
            var didAutoCast by remember { mutableStateOf(false) }
            val haptics = LocalHapticFeedback.current

            // Optional zero-tap auto-cast when the last-used TV is discovered
            LaunchedEffect(state.autoCastLastTv, state.lastTv, state.discoveredTvs) {
                if (!didAutoCast && state.autoCastLastTv && state.lastTv != null) {
                    val liveMatch = state.discoveredTvs.firstOrNull { it.id == state.lastTv!!.id }
                    if (liveMatch != null) {
                        didAutoCast = true
                        launchCastAndOpenRemote(
                            controller,
                            liveMatch.toSavedTarget(),
                            sharedUris,
                            selectedPreset
                        )
                    }
                }
            }

            CineCastTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { finish() },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                            .background(Color(0xF5121620))
                            .border(
                                width = 1.dp,
                                color = CinePalette.GlassBorder,
                                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                            )
                            .clickable(enabled = false) {}
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Sheet grabber
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(width = 40.dp, height = 4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x44FFFFFF))
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Cast, contentDescription = null, tint = CinePalette.DefaultAccent)
                            Column {
                                Text(
                                    text = "Cast to TV",
                                    color = CinePalette.TextPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val summary = buildList {
                                    if (photoCount > 0) add("$photoCount photo${if (photoCount > 1) "s" else ""}")
                                    if (videoCount > 0) add("$videoCount video${if (videoCount > 1) "s" else ""}")
                                }.joinToString(" · ")
                                Text(text = summary, color = CinePalette.TextSecondary, fontSize = 13.sp)
                            }
                        }

                        // Instant Preset Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(MoodPreset.CINEMA, MoodPreset.ALBUM, MoodPreset.DYNAMIC).forEach { preset ->
                                PillChip(
                                    label = preset.name.lowercase().replaceFirstChar { it.uppercase() },
                                    selected = selectedPreset == preset,
                                    accent = CinePalette.DefaultAccent,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedPreset = preset
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        // Last Used TV highlighted with 1-tap "Cast Now"
                        val lastTv = state.lastTv
                        if (lastTv != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(CinePalette.DefaultAccent.copy(alpha = 0.14f))
                                    .border(1.5.dp, CinePalette.DefaultAccent.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.Tv, contentDescription = null, tint = CinePalette.DefaultAccent)
                                    Column {
                                        Text(lastTv.name, color = CinePalette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                        Text("Last used TV", color = CinePalette.DefaultAccent, fontSize = 11.sp)
                                    }
                                }
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        launchCastAndOpenRemote(controller, lastTv, sharedUris, selectedPreset)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = CinePalette.DefaultAccent,
                                        contentColor = Color(0xFF0A0F1F)
                                    )
                                ) {
                                    Text("Cast Now", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        // Other discovered TVs
                        val otherTvs = state.discoveredTvs.filter { it.id != lastTv?.id }
                        if (otherTvs.isEmpty() && lastTv == null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.size(10.dp))
                                Text("Looking for SmartCAST, Google Cast & DLNA TVs…", color = CinePalette.TextSecondary, fontSize = 14.sp)
                            }
                        } else {
                            otherTvs.forEach { tv ->
                                val badgeColor = when (tv.protocol) {
                                    TvProtocol.CINECAST_PRO -> CinePalette.Emerald
                                    TvProtocol.GOOGLE_CAST -> Color(0xFF4FC3F7)
                                    TvProtocol.DLNA -> Color(0xFFF5B041)
                                }
                                val badgeLabel = when (tv.protocol) {
                                    TvProtocol.CINECAST_PRO -> "Pro"
                                    TvProtocol.GOOGLE_CAST -> "Cast"
                                    TvProtocol.DLNA -> "DLNA"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(CinePalette.GlassSurface)
                                        .border(1.dp, CinePalette.GlassBorder, RoundedCornerShape(14.dp))
                                        .clickable {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            launchCastAndOpenRemote(
                                                controller,
                                                tv.toSavedTarget(),
                                                sharedUris,
                                                selectedPreset
                                            )
                                        }
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.Tv, contentDescription = null, tint = badgeColor)
                                        Text(tv.name, color = CinePalette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(badgeColor.copy(alpha = 0.18f))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = badgeLabel,
                                                color = badgeColor,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    Text("Cast", color = CinePalette.DefaultAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        // Optional Auto-cast toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Auto-cast to last TV", color = CinePalette.TextSecondary, fontSize = 13.sp)
                            Switch(
                                checked = state.autoCastLastTv,
                                onCheckedChange = { controller.setAutoCastLastTv(it) }
                            )
                        }

                        Spacer(modifier = Modifier.height(2.dp))
                    }
                }
            }
        }
    }

    private fun launchCastAndOpenRemote(
        controller: com.smartcast.mobile.service.CastSessionController,
        target: SavedTvTarget,
        uris: List<Uri>,
        preset: MoodPreset
    ) {
        val override = if (preset == MoodPreset.CUSTOM) null else preset
        controller.startCastingToTv(target = target, uris = uris, presetOverride = override)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        finish()
    }

    private fun isVideoUri(uri: Uri): Boolean {
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull().orEmpty()
        return mime.startsWith("video/")
    }

    @Suppress("DEPRECATION")
    private fun extractSharedMediaUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = LinkedHashSet<Uri>()

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val single = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                single?.let { uris.add(it) }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list?.let { uris.addAll(it) }
            }
        }

        // Also check ClipData fallback used by some galleries
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        }

        return uris.filter { uri ->
            val mime = runCatching { contentResolver.getType(uri) }.getOrNull().orEmpty()
            mime.isBlank() || mime.startsWith("image/") || mime.startsWith("video/")
        }
    }
}
