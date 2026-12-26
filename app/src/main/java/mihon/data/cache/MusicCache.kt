package mihon.data.cache

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/** The music of chapters read online, stored as it streams so that playing a track again doesn't request it again. */
@OptIn(UnstableApi::class)
@Inject
@SingleIn(AppScope::class)
class MusicCache(
    private val context: Context,
) {

    private val directory = File(context.cacheDir, "music_cache")

    // Opening it creates its directory and reads its index on a thread of its own, which the calls below wait for
    private val lazyCache = lazy {
        SimpleCache(directory, LeastRecentlyUsedCacheEvictor(MAX_SIZE), StandaloneDatabaseProvider(context))
    }

    /** Reads the track of [page] through the cache, requesting what it lacks from [upstream] and storing it. */
    fun dataSourceFactory(source: HttpSource, page: Page, upstream: DataSource.Factory): DataSource.Factory {
        val musicId = musicId(source, page)
        return CacheDataSource.Factory()
            .setCache(lazyCache.value)
            .setCacheKeyFactory { musicId }
            .setUpstreamDataSourceFactory(upstream)
            // Waits for a track still being written by the load it replaces rather than requesting it again, and plays
            // on from the network when the cache fails
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Reads the track of [page], or returns null when the cache doesn't hold all of it. */
    fun openTrack(source: HttpSource, page: Page): InputStream? {
        val cache = existingCache() ?: return null
        val musicId = musicId(source, page)
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(musicId))
        if (length == C.LENGTH_UNSET.toLong() || !cache.isCached(musicId, 0, length)) return null
        val dataSpec = DataSpec.Builder().setUri(Uri.EMPTY).setKey(musicId).build()
        return DataSourceInputStream(CacheDataSource(cache, PlaceholderDataSource.INSTANCE), dataSpec)
    }

    suspend fun remove(source: HttpSource, page: Page) = withContext(Dispatchers.IO) {
        lazyCache.value.removeResource(musicId(source, page))
    }

    suspend fun size(): Long = withContext(Dispatchers.IO) { existingCache()?.cacheSpace ?: 0 }

    /** Removes every track, returning how many there were. */
    @IgnorableReturnValue
    suspend fun clear(): Int = withContext(Dispatchers.IO) {
        val cache = existingCache() ?: return@withContext 0
        cache.keys.toList().onEach(cache::removeResource).size
    }

    // Different sources can use the same key
    private fun musicId(source: HttpSource, page: Page) = "${source.id}/${page.musicKey}"

    private fun existingCache(): SimpleCache? {
        return if (lazyCache.isInitialized() || directory.exists()) lazyCache.value else null
    }
}

// About a hundred minutes of music at 128 kbit/s, many chapters' worth
private const val MAX_SIZE = 100L * 1024 * 1024
