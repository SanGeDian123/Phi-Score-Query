package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt
import okio.ByteString.Companion.decodeHex
import java.security.MessageDigest

/** Resolve a round against the packaged index once. Never open a path supplied by the room. */
internal class GuessArtworkSession(private val context: Context? = null) {
    private suspend fun thumbnail(game: MusicGameStatus): Bitmap? {
        val app = context ?: return null
        val token = game.artworkSource?.thumbnailKey ?: return null
        if (token.length != 32) return null
        val expected = runCatching { token.decodeHex().toByteArray() }.getOrNull() ?: return null
        return withContext(Dispatchers.IO) {
            val prefix = "psq-guess-v1\n${game.gameId}\n${game.matchNumber}\n${game.round}\n".toByteArray()
            val sha = MessageDigest.getInstance("SHA-256")
            val match = BundledCovers.index(app).entries.firstOrNull { (id, _) ->
                sha.update(prefix)
                val digest = sha.digest(id.toByteArray())
                expected.indices.all { digest[it] == expected[it] }
            } ?: return@withContext null
            ensureActive()
            try {
                app.assets.open("covers/${match.value}").use { BitmapFactory.decodeStream(it) }
            } catch (_: java.io.IOException) { null }
        }
    }
    private val lock=Mutex()
    private var key:String?=null
    private var source:Bitmap?=null
    fun clear(){key=null;source=null}
    suspend fun render(game:MusicGameStatus,fetch:suspend()->ByteArray):Bitmap=lock.withLock {
        val descriptor=checkNotNull(game.artworkSource)
        check(descriptor.round==game.round){"曲绘轮次已变化"}
        val requested="${game.matchKey}/${game.round}"
        var original=source.takeIf {key==requested} ?: thumbnail(game)
        if(original==null) {
            val bytes=fetch()
            original=withContext(Dispatchers.Default) {
                val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                check(bounds.outWidth in 1..2048&&bounds.outHeight in 1..2048){"曲绘数据不可用，请重试"}
                checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false})){"曲绘读取失败，请重试"}
            }
        }
        currentCoroutineContext().ensureActive()
        key=requested;source=original
        val image=original
        withContext(Dispatchers.Default) {
            if(game.phase !in setOf("loading","playing"))return@withContext checkNotNull(image.copy(Bitmap.Config.ARGB_8888,false))
            val stage=game.stage.coerceIn(0,12)
            val ratio=(.14f+stage*.065f).coerceAtMost(.92f)
            val w=(image.width*ratio).toInt().coerceIn(1,image.width)
            val h=(image.height*ratio).toInt().coerceIn(1,image.height)
            val x=((image.width-w)*descriptor.cropX.coerceIn(0f,1f)).toInt()
            val y=((image.height-h)*descriptor.cropY.coerceIn(0f,1f)).toInt()
            val crop=Bitmap.createBitmap(image,x,y,w,h)
            val scaled=Bitmap.createScaledBitmap(crop,720,405,true)
            if(crop!==scaled&&crop!==image)crop.recycle()
            if(stage<4)try {smoothArtworkBlur(scaled,((4-stage)*1.3f).roundToInt())}finally{if(scaled!==image)scaled.recycle()}
            else scaled
        }
    }
}
