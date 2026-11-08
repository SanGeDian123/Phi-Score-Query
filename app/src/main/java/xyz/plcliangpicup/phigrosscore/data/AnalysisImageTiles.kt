package xyz.plcliangpicup.phigrosscore.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.Closeable
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Preview the actual export file without decoding a 100+ megapixel poster into one texture. */
@Suppress("DEPRECATION")
internal class AnalysisImageTiles(file: File) : Closeable {
    private val decoder = BitmapRegionDecoder.newInstance(file.absolutePath,false)
        ?: error("无法读取分析图片")
    val width = decoder.width
    val height = decoder.height
    val tileHeight = 1024
    val count get() = (height+tileHeight-1)/tileHeight
    private val lock = ReentrantLock()
    @Volatile private var closed = false
    fun rows(index: Int) = minOf(tileHeight,height-index*tileHeight)
    fun sampleFor(displayWidth:Int):Int {var sample=1;while(width/(sample*2)>=displayWidth.coerceAtLeast(1))sample*=2;return sample}
    fun decode(index: Int, displayWidth: Int): Bitmap? = lock.withLock {
        if(closed)return@withLock null
        val sample=sampleFor(displayWidth)
        try {
            val bitmap=decoder.decodeRegion(Rect(0,index*tileHeight,width,index*tileHeight+rows(index)),BitmapFactory.Options().apply {
                inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888
            })
            // PNG region codecs on some Android versions ignore inSampleSize.
            val expected=(width+sample-1)/sample
            if(bitmap!=null&&bitmap.width>expected) {
                Bitmap.createScaledBitmap(bitmap,expected,((rows(index)+sample-1)/sample).coerceAtLeast(1),true).also {if(it!==bitmap)bitmap.recycle()}
            } else bitmap
        } finally { if(closed&&!decoder.isRecycled)decoder.recycle() }
    }
    override fun close() {
        closed=true
        // Leaving the preview never waits for an in-flight native decode on the UI thread.
        if(lock.tryLock())try{if(!decoder.isRecycled)decoder.recycle()}finally{lock.unlock()}
    }
}
