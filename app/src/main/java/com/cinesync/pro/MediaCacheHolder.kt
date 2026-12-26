package com.cinesync.pro

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

@OptIn(UnstableApi::class)
object MediaCacheHolder {
    private const val MAX_CACHE_BYTES = 128L * 1024L * 1024L
    private const val FRAGMENT_BYTES = 5L * 1024L * 1024L

    @Volatile
    private var cache: SimpleCache? = null

    @Synchronized
    fun getCache(context: Context): SimpleCache? {
        cache?.let { return it }
        val appCtx = context.applicationContext
        val dir = File(appCtx.cacheDir, "cinesync_media_cache")
        repeat(2) { attempt ->
            try {
                if (attempt == 1) dir.deleteRecursively()
                if (!dir.exists()) dir.mkdirs()
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                val db = StandaloneDatabaseProvider(appCtx)
                return SimpleCache(dir, evictor, db).also { cache = it }
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun wrapHttpFactory(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        val c = getCache(context) ?: return upstream
        val sink = CacheDataSink.Factory()
            .setCache(c)
            .setFragmentSize(FRAGMENT_BYTES)
        return CacheDataSource.Factory()
            .setCache(c)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(sink)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}
