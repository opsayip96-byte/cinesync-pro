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
    private const val MAX_CACHE_BYTES = 256L * 1024L * 1024L // 256 MB LRU disk cache
    private const val FRAGMENT_BYTES = 5L * 1024L * 1024L

    @Volatile
    private var cache: SimpleCache? = null

    @Synchronized
    fun getCache(context: Context): SimpleCache {
        cache?.let { return it }
        val dir = File(context.applicationContext.cacheDir, "cinesync_media_cache")
        if (!dir.exists()) dir.mkdirs()
        val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
        val db = StandaloneDatabaseProvider(context.applicationContext)
        return SimpleCache(dir, evictor, db).also { cache = it }
    }

    fun wrapHttpFactory(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        val c = getCache(context)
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
