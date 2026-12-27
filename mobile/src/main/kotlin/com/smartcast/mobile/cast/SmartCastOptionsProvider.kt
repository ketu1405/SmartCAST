package com.smartcast.mobile.cast

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/**
 * Registers Google's Default Media Receiver (`CC1AD845`) for zero-install casting to
 * Chromecast, Google TV, Android TV, TCL, Vu, Hisense, and Sony Cast-enabled TVs.
 */
class SmartCastOptionsProvider : OptionsProvider {

    override fun getCastOptions(context: Context): CastOptions {
        // Disable default Cast notification since CastServerService owns our media notification
        val mediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(null)
            .build()

        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(mediaOptions)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setResumeSavedSession(false)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
