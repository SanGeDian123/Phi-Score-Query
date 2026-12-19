package xyz.plcliangpicup.phigrosscore

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import xyz.plcliangpicup.phigrosscore.data.CachedImageTransition
import xyz.plcliangpicup.phigrosscore.data.ResourceHttp
import xyz.plcliangpicup.phigrosscore.data.ArtworkPreviewDeadline
import xyz.plcliangpicup.phigrosscore.data.SharedAssetRequests

class PhigrosScoreApplication : Application(), ImageLoaderFactory {
    private val artworkMemory by lazy { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
    private val artworkCache by lazy {
        DiskCache.Builder()
            .directory(cacheDir.resolve("artwork_cache"))
            .maxSizeBytes(384L * 1024L * 1024L)
            .build()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { artworkMemory }
        .diskCache { artworkCache }
        .respectCacheHeaders(false)
        .allowRgb565(true)
        .transitionFactory(CachedImageTransition)
        .addLastModifiedToFileCacheKey(true)
        .okHttpClient {
            ResourceHttp.builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
        .components {
            add(SharedAssetRequests())
            add(ArtworkPreviewDeadline(memory = { artworkMemory }) { artworkCache })
            add(SvgDecoder.Factory())
        }
        .build()
}
