package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil.memory.MemoryCache
import android.net.Uri
import coil.imageLoader
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.channels.Channel
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import xyz.plcliangpicup.phigrosscore.BuildConfig

internal fun analysisOriginal(context: Context, id: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(artworkCacheId(id).toByteArray()).joinToString("") { "%02x".format(it) }
    return File(context.cacheDir, "analysis-originals-v2/$hash.image")
}

/** Keep verified originals on disk. Never promote a thumbnail or a partial download to an original. */
internal class AnalysisArtworkLoader(
    context: Context,
    private val urls: (String) -> List<String> = { id -> listOf(
        "${BuildConfig.API_BASE_URL.trimEnd('/')}/_ill/ill/${Uri.encode(id)}.png?preview=1",
        "${BuildConfig.API_BASE_URL.trimEnd('/')}/_ill/ill/${Uri.encode(id)}.png",
        "https://raw.githubusercontent.com/Catrong/phi-plugin-ill/main/ill/${Uri.encode(id)}.png",
    ) },
) {
    private val context=context.applicationContext
    private val directory=File(this.context.cacheDir,"analysis-originals-v2").apply {mkdirs()}
    private companion object {
        val locks=ConcurrentHashMap<String,Mutex>()
        // Foreground export, prefetch and song reports share the same bandwidth limit.
        val downloads=Semaphore(3)
    }
    private val failures=ConcurrentHashMap<String,Throwable>()
    private val client=ResourceHttp.builder().connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
        .callTimeout(15,TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private fun file(id: String) = analysisOriginal(context, id)
    private fun valid(file:File, minWidth:Int=960):Boolean {
        if(!file.isFile||file.length()==0L)return false
        val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        file.inputStream().buffered().use{BitmapFactory.decodeStream(it,null,bounds)}
        return bounds.outWidth in minWidth..8192 && bounds.outHeight in 1..8192
    }
    suspend fun requireAll(ids:List<String>,offline:Boolean,deadlineMillis:Long=30000,onProgress:(Int,Int)->Unit={_,_->}):Map<String,File> = withContext(Dispatchers.IO) {
        val unique=ids.distinct();val result=ConcurrentHashMap<String,File>();val permits=Semaphore(4);val completed=AtomicInteger()
        // Queueing and sharing a prefetch must not consume another chart's download budget.
        coroutineScope {unique.map {id->async {permits.withPermit {
            val loaded=try {load(id,offline,deadlineMillis)} catch(e:CancellationException){throw e} catch(e:Exception){failures[id]=e;null}
            loaded?.let {result[id]=it;synchronized(completed){onProgress(completed.incrementAndGet(),unique.size)}}
        }}}.awaitAll()}
        val missing=unique.count {!result.containsKey(it)}
        if(missing>0) {
            unique.filterNot {result.containsKey(it)}.forEach {android.util.Log.w("AnalysisArtwork","Artwork unavailable: $it",failures[it])}
            throw IllegalStateException(if(offline)"缺少 $missing 张高清曲绘缓存，请联网后重试" else "$missing 张曲绘加载失败，请重试",unique.firstOrNull{!result.containsKey(it)}?.let{failures[it]})
        }
        result.toMap()
    }
    private suspend fun load(id:String,offline:Boolean,deadlineMillis:Long):File?=locks.getOrPut(file(id).absolutePath){Mutex()}.withLock {
        val target=file(id)
        if(valid(target)){target.setLastModified(System.currentTimeMillis());return@withLock target}
        target.delete()
        // The shared full-art cache contains original encoded bytes, not the small decoded UI bitmap.
        for(key in listOf("illustration-full-${artworkCacheId(id)}","illustration-preview-v2-${artworkCacheId(id)}")) {
            context.imageLoader.diskCache?.openSnapshot(key)?.use {snapshot->
                val cached=snapshot.data.toFile()
                if(valid(cached,960)) {
                    val temporary=File(target.path+".tmp")
                    cached.copyTo(temporary,overwrite=true)
                    if(temporary.renameTo(target))return@withLock target
                    temporary.delete()
                }
            }
            // Coil may already have the verified high-resolution image in memory while
            // its disk entry is being edited. Reuse those pixels rather than fail offline.
            val bitmap=context.imageLoader.memoryCache?.get(MemoryCache.Key(key))?.bitmap
            if(bitmap!=null&&!bitmap.isRecycled&&bitmap.width>=960) {
                val temporary=File(target.path+".tmp")
                val software=bitmap.copy(Bitmap.Config.ARGB_8888,false)
                try {
                    val stored=temporary.outputStream().use {software.compress(Bitmap.CompressFormat.PNG,100,it)}
                    if(stored&&valid(temporary)&&temporary.renameTo(target))return@withLock target
                } finally {software.recycle();temporary.delete()}
            }
        }
        if(offline)return@withLock null
        val candidates=urls(id).distinct()
        downloads.withPermit {
        withTimeoutOrNull(deadlineMillis) {
            val first=raceSources(id,target,candidates)
            if(first!=null)return@withTimeoutOrNull first
            // Retry every source: the primary may be unavailable while a backup only
            // suffered a transient error. Successfully cached charts are never retried.
            delay(200)
            raceSources(id,target,candidates)
        }
        }
    }
    private suspend fun raceSources(id:String,target:File,candidates:List<String>):File?=coroutineScope {
        val results=Channel<File?>(Channel.UNLIMITED)
        val temporary=candidates.indices.map {File(target.path+".source-$it.tmp")}
        val jobs=candidates.mapIndexed {i,url->launch {
            try {
                delay(i*750L)
                download(url,temporary[i])
                if(!valid(temporary[i]))throw IOException("Invalid artwork")
                val proof=decodeArtwork(temporary[i],160) ?: throw IOException("Unreadable artwork")
                proof.recycle()
                results.send(temporary[i])
            } catch(error:CancellationException){throw error}
            catch(error:Exception){failures[id]=error;results.send(null)}
        }}
        try {
            repeat(candidates.size) {
                val ready=results.receive()
                if(ready!=null) {
                    currentCoroutineContext().ensureActive()
                    if(!ready.renameTo(target))throw IOException("Cannot store artwork")
                    failures.remove(id)
                    return@coroutineScope target
                }
            }
            null
        } finally {
            jobs.forEach {it.cancel()}
            // Downloads cancel their OkHttp calls before their temporary files are removed.
            withContext(NonCancellable) {jobs.joinAll()}
            temporary.forEach {it.delete()}
            results.close()
        }
    }
    private suspend fun download(url:String,temporary:File)=coroutineScope {
        val call=client.newCall(Request.Builder().url(url).build())
        val cancellation=launch(start=CoroutineStart.UNDISPATCHED) {
            try {awaitCancellation()} finally {call.cancel()}
        }
        try {
                runInterruptible(Dispatchers.IO) {
                    call.execute().use {response->
                        if(!response.isSuccessful)throw IOException("Artwork HTTP ${response.code}")
                        val body=response.body ?: throw IOException("Empty artwork")
                        if(body.contentLength()>12L*1024*1024)throw IOException("Artwork too large")
                        body.byteStream().use {input->temporary.outputStream().use {output->
                            val buffer=ByteArray(32768);var total=0
                            while(true){val count=input.read(buffer);if(count<0)break;total+=count;if(total>12*1024*1024)throw IOException("Artwork too large");output.write(buffer,0,count)}
                        }}
                    }
                }
        } finally {cancellation.cancel()}
    }
}

internal fun decodeArtwork(file:File,width:Int):Bitmap? {
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    file.inputStream().buffered().use{BitmapFactory.decodeStream(it,null,bounds)}
    if(bounds.outWidth<=0||bounds.outHeight<=0)return null
    var sample=1
    while(bounds.outWidth/(sample*2)>=width)sample*=2
    while(bounds.outWidth.toLong()*bounds.outHeight/(sample.toLong()*sample)>4_000_000)sample*=2
    return file.inputStream().buffered().use {BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{
        inSampleSize=sample;inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888
    })}
}

/** At most three full-quality covers are decoded together, even in a 240-card report. */
internal class AnalysisArtworkBitmaps(private val files:Map<String,File>,private val width:Int=900):AutoCloseable {
    private val cache=object:android.util.LruCache<String,Bitmap>(3){override fun entryRemoved(evicted:Boolean,key:String,oldValue:Bitmap,newValue:Bitmap?){if(oldValue!==newValue)oldValue.recycle()}}
    fun get(id:String):Bitmap=cache.get(id) ?: checkNotNull(decodeArtwork(files.getValue(id),width)){"曲绘读取失败，请重新生成"}.also {cache.put(id,it)}
    override fun close(){cache.evictAll()}
}
