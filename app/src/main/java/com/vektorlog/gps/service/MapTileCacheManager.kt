package com.vektorlog.gps.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.vektorlog.gps.data.model.MapStyleMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Privacy-respecting disk + memory LRU tile cache for optional Slippy Map tiles
 * (CartoDB Dark Matter, OpenStreetMap Standard, OpenTopoMap).
 *
 * Zero network calls are ever made unless the user explicitly enables `onlineTilesAllowed`
 * AND selects a non-offline MapStyleMode. Previously viewed tiles stay cached offline.
 */
class MapTileCacheManager(context: Context) {

    private val cacheRoot = File(context.cacheDir, "map_tiles").apply { mkdirs() }
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    private val memoryCache = object : LruCache<String, Bitmap>(16 * 1024) { // 16 MB
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getCachedInMemory(style: MapStyleMode, z: Int, x: Int, y: Int): Bitmap? {
        if (!style.requiresNetwork) return null
        return memoryCache.get(cacheKey(style, z, x, y))
    }

    suspend fun loadTile(
        style: MapStyleMode,
        z: Int,
        x: Int,
        y: Int,
        allowNetworkFetch: Boolean
    ): Bitmap? {
        if (!style.requiresNetwork) return null
        val key = cacheKey(style, z, x, y)
        memoryCache.get(key)?.let { return it }

        val file = tileFile(style, z, x, y)
        if (file.exists() && file.length() > 100L) {
            return withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        file.setLastModified(System.currentTimeMillis())
                        memoryCache.put(key, bmp)
                    }
                    bmp
                }.getOrNull()
            }
        }

        if (!allowNetworkFetch) return null
        if (!inFlight.add(key)) return null

        return try {
            withContext(Dispatchers.IO) {
                val urlStr = buildTileUrl(style, z, x, y) ?: return@withContext null
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", "VektorLog-Android/1.0 (+https://github.com/viktors1982/VektorLog)")
                }
                try {
                    if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                        val bytes = conn.inputStream.use { it.readBytes() }
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            file.parentFile?.mkdirs()
                            file.writeBytes(bytes)
                            memoryCache.put(key, bmp)
                        }
                        bmp
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            inFlight.remove(key)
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

    private fun cacheKey(style: MapStyleMode, z: Int, x: Int, y: Int): String =
        "${style.name}_${z}_${x}_${y}"

    private fun tileFile(style: MapStyleMode, z: Int, x: Int, y: Int): File =
        File(cacheRoot, "${style.name}/$z/$x/$y.png")

    private fun buildTileUrl(style: MapStyleMode, z: Int, x: Int, y: Int): String? {
        val maxTile = (1 shl z) - 1
        if (z < 0 || z > 19 || x < 0 || x > maxTile || y < 0 || y > maxTile) return null
        return when (style) {
            MapStyleMode.OFFLINE_TACTICAL -> null
            MapStyleMode.CARTO_DARK -> "https://a.basemaps.cartocdn.com/dark_all/$z/$x/$y.png"
            MapStyleMode.OSM_STANDARD -> "https://tile.openstreetmap.org/$z/$x/$y.png"
            MapStyleMode.OPEN_TOPO -> "https://a.tile.opentopomap.org/$z/$x/$y.png"
        }
    }
}
