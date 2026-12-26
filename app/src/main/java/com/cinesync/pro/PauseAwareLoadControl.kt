package com.cinesync.pro

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Stops background video downloads when paused (keeping a 3.5s cushion above
 * bufferForPlaybackMs so initial load never stalls while idle data drops to 0 KB/s).
 */
@OptIn(UnstableApi::class)
object PauseAwareLoadControl {

    fun create(delegate: DefaultLoadControl): LoadControl {
        return Proxy.newProxyInstance(
            LoadControl::class.java.classLoader,
            arrayOf(LoadControl::class.java)
        ) { proxy, method, args ->
            if (method.name == "equals" && args?.size == 1) {
                return@newProxyInstance args[0] === proxy || delegate == args[0]
            }
            if (method.name == "shouldContinueLoading" && args != null && args.size == 1) {
                val params = args[0] as? LoadControl.Parameters
                if (params != null && !params.playWhenReady) {
                    return@newProxyInstance params.bufferedDurationUs < 3_500_000L
                }
            }
            try {
                method.invoke(delegate, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException ?: e
            }
        } as LoadControl
    }
}
