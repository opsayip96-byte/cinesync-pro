package com.cinesync.pro

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/**
 * Stops all background video downloading the moment playback is paused
 * (retaining only a 2-second instant-resume cushion) to eliminate
 * wasted mobile data and 4G/5G modem overheating.
 */
@OptIn(UnstableApi::class)
class PauseAwareLoadControl(
    private val delegate: DefaultLoadControl
) : LoadControl by delegate {

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (!parameters.playWhenReady) {
            return parameters.bufferedDurationUs < 2_000_000L
        }
        return delegate.shouldContinueLoading(parameters)
    }
}
