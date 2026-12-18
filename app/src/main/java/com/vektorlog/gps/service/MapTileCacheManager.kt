package com.vektorlog.gps.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.vektorlog.gps.data.model.MapStyleMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class ParentTileFallback(
    val bitmap: Bitmap,
    val srcOffsetX: Int,
    val srcOffsetY: Int,
    val srcWidth: Int,
    val srcHeight: Int
)

/**
 * Privacy-respecting disk + memory LRU tile cache for optional Slippy Map tiles
 * (OpenStreetMap Standard, OLED Dark mode via zero-API-key OSM ColorMatrix styling, OpenTopoMap).
 *
 * Key reliability guarantees:
 * - Zero API keys required (`CARTO_DARK` reuses OpenStreetMap tiles styled with OLED Dark ColorMatrix,
 *   avoiding Carto's 2026 "API KEY REQUIRED" paywall and purging legacy cached Carto placeholder PNGs).
 * - Network concurrency throttled to 4 parallel requests (`Semaphore(4)`) with subdomain rotation
 *   and retry backoff to prevent HTTP 429 checkerboard tile drops on OpenTopoMap / OSM.
 * - Parent-tile fallback (`findParentCachedTile`) eliminates black gaps during zooming and panning.
 */
class MapTileCacheManager(context: Context) {

    private val cacheRoot = File(context.cacheDir, "map_tiles").apply { mkdirs() }
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val networkSemaphore = Semaphore(MAX_CONCURRENT_NETWORK_REQUESTS)
    private val legacyPurged = AtomicBoolean(false)

    private val memoryCache = object : LruCache<String, Bitmap>(32 * 1024) { // 32 MB
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getCachedInMemory(style: MapStyleMode, z: Int, x: Int, y: Int): Bitmap? {
        if (!style.requiresNetwork) return null
        val stored = storageStyleFor(style)
        return memoryCache.get(cacheKey(stored, z, x, y))
    }

    /**
     * Looks up the nearest cached ancestor tile (1..[maxLevelsUp] zoom levels out) in memory
     * and returns the exact sub-rectangle to draw as an instant placeholder while the target
     * tile downloads.
     */
    fun findParentCachedTile(
        style: MapStyleMode,
        z: Int,
        x: Int,
        y: Int,
        maxLevelsUp: Int = 4
    ): ParentTileFallback? {
        if (!style.requiresNetwork) return null
        val stored = storageStyleFor(style)
        for (dz in 1..maxLevelsUp) {
            val pz = z - dz
            if (pz < 0) break
            val px = x shr dz
            val py = y shr dz
            val bmp = memoryCache.get(cacheKey(stored, pz, px, py))
            if (bmp != null && !bmp.isRecycled && bmp.width >= 16 && bmp.height >= 16) {
                val scale = 1 shl dz
                val subX = x - (px shl dz)
                val subY = y - (py shl dz)
                val cellW = bmp.width.toDouble() / scale
                val cellH = bmp.height.toDouble() / scale
                val srcX = (subX * cellW).toInt().coerceIn(0, bmp.width - 1)
                val srcY = (subY * cellH).toInt().coerceIn(0, bmp.height - 1)
                val srcW = cellW.toInt().coerceIn(1, bmp.width - srcX)
                val srcH = cellH.toInt().coerceIn(1, bmp.height - srcY)
                return ParentTileFallback(bmp, srcX, srcY, srcW, srcH)
            }
        }
        return null
    }

    suspend fun loadTile(
        style: MapStyleMode,
        z: Int,
        x: Int,
        y: Int,
        allowNetworkFetch: Boolean
    ): Bitmap? {
        if (!style.requiresNetwork) return null
        val stored = storageStyleFor(style)
        val clampedZ = z.coerceIn(0, maxZoomFor(stored))
        val key = cacheKey(stored, clampedZ, x, y)
        memoryCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        purgeLegacyCartoCacheIfNeeded()

        val file = tileFile(stored, clampedZ, x, y)
        if (file.exists() && file.length() > 100L) {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null && bmp.width >= MIN_VALID_TILE_PX && bmp.height >= MIN_VALID_TILE_PX) {
                        file.setLastModified(System.currentTimeMillis())
                        memoryCache.put(key, bmp)
                        bmp
                    } else {
                        file.delete()
                        null
                    }
                }.getOrNull()
            }
            if (decoded != null) return decoded
        }

        if (!allowNetworkFetch) return null
        if (!inFlight.add(key)) return null

        return try {
            val urlStr = resolveTileUrl(stored, clampedZ, x, y) ?: return null
            fetchTileWithThrottleAndRetry(urlStr, key, file)
        } finally {
            inFlight.remove(key)
        }
    }

    private suspend fun fetchTileWithThrottleAndRetry(
        urlStr: String,
        key: String,
        file: File
    ): Bitmap? {
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) {
                delay(RETRY_BASE_DELAY_MS * attempt)
            }
            val result = networkSemaphore.withPermit {
                withContext(Dispatchers.IO) {
                    downloadTileOnce(urlStr, key, file)
                }
            }
            when (result) {
                is FetchOutcome.Success -> return result.bitmap
                FetchOutcome.PermanentFailure -> return null
                FetchOutcome.RetryableFailure -> continue
            }
        }
        return null
    }

    private sealed interface FetchOutcome {
        data class Success(val bitmap: Bitmap) : FetchOutcome
        data object RetryableFailure : FetchOutcome
        data object PermanentFailure : FetchOutcome
    }

    private fun downloadTileOnce(urlStr: String, key: String, file: File): FetchOutcome {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "image/png,image/*;q=0.9,*/*;q=0.5")
            }
            val code = conn.responseCode
            when {
                code == HttpURLConnection.HTTP_OK -> {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null && bmp.width >= MIN_VALID_TILE_PX && bmp.height >= MIN_VALID_TILE_PX) {
                        file.parentFile?.mkdirs()
                        runCatching { file.writeBytes(bytes) }
                        memoryCache.put(key, bmp)
                        FetchOutcome.Success(bmp)
                    } else {
                        FetchOutcome.PermanentFailure
                    }
                }
                code == 429 || code == 502 || code == 503 || code == 504 -> FetchOutcome.RetryableFailure
                else -> FetchOutcome.PermanentFailure
            }
        } catch (_: Throwable) {
            FetchOutcome.RetryableFailure
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun purgeLegacyCartoCacheIfNeeded() {
        if (!legacyPurged.compareAndSet(false, true)) return
        withContext(Dispatchers.IO) {
            val legacyDir = File(cacheRoot, MapStyleMode.CARTO_DARK.name)
            if (legacyDir.exists()) {
                runCatching { legacyDir.deleteRecursively() }
            }
        }
    }

    suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        memoryCache.evictAll()
        var freed = 0L
        cacheRoot.walkBottomUp().forEach { f ->
            if (f != cacheRoot) {
                if (f.isFile) freed += f.length()
                f.delete()
            }
        }
        freed
    }

    suspend fun cacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun pruneIfOversized(maxBytes: Long = 120L * 1024 * 1024) = withContext(Dispatchers.IO) {
        val files = cacheRoot.walkTopDown().filter { it.isFile }.toMutableList()
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return@withContext
        files.sortBy { it.lastModified() }
        for (f in files) {
            if (total <= maxBytes * 8 / 10) break
            total -= f.length()
            f.delete()
        }
    }

    private fun cacheKey(storedStyle: MapStyleMode, z: Int, x: Int, y: Int): String =
        "${storedStyle.name}_${z}_${x}_${y}"

    private fun tileFile(storedStyle: MapStyleMode, z: Int, x: Int, y: Int): File =
        File(cacheRoot, "${storedStyle.name}/$z/$x/$y.png")

    companion object {
        private const val USER_AGENT = "VektorLog-Android/3.0 (+https://github.com/viktors1982/VektorLog)"
        private const val MAX_CONCURRENT_NETWORK_REQUESTS = 4
        private const val MAX_RETRIES = 2
        private const val RETRY_BASE_DELAY_MS = 650L
        private const val MIN_VALID_TILE_PX = 64

        /**
         * Maps display styles to underlying tile storage styles.
         * `CARTO_DARK` shares OpenStreetMap's zero-API-key tile cache and applies an OLED Dark
         * ColorMatrix in `VektorMapCanvas`, permanently avoiding Carto's API-key paywall.
         */
        fun storageStyleFor(style: MapStyleMode): MapStyleMode = when (style) {
            MapStyleMode.CARTO_DARK -> MapStyleMode.OSM_STANDARD
            else -> style
        }

        /**
         * Maximum reliably available zoom level for each tile provider.
         * OpenTopoMap serves tiles reliably up to Z17 (higher zooms upscale smoothly from Z17).
         */
        fun maxZoomFor(style: MapStyleMode): Int = when (storageStyleFor(style)) {
            MapStyleMode.OPEN_TOPO -> 17
            MapStyleMode.OSM_STANDARD -> 19
            else -> 19
        }

        fun resolveTileUrl(style: MapStyleMode, z: Int, x: Int, y: Int): String? {
            val stored = storageStyleFor(style)
            val maxZ = maxZoomFor(stored)
            if (z < 0 || z > maxZ) return null
            val maxTile = (1 shl z) - 1
            if (x < 0 || x > maxTile || y < 0 || y > maxTile) return null
            return when (stored) {
                MapStyleMode.OFFLINE_TACTICAL -> null
                MapStyleMode.OSM_STANDARD, MapStyleMode.CARTO_DARK ->
                    "https://tile.openstreetmap.org/$z/$x/$y.png"
                MapStyleMode.OPEN_TOPO -> {
                    val sub = charArrayOf('a', 'b', 'c')[((x + y) and 0x7fffffff) % 3]
                    "https://$sub.tile.opentopomap.org/$z/$x/$y.png"
                }
            }
        }
    }
}
