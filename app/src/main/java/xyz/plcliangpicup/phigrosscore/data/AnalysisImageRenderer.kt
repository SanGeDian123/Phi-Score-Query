package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.AtomicFile
import androidx.core.content.res.ResourcesCompat
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import xyz.plcliangpicup.phigrosscore.BuildConfig
import xyz.plcliangpicup.phigrosscore.R
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

internal const val ANALYSIS_IMAGE_WIDTH = 3600
internal data class AnalysisImageResult(val file: File, val artworkMissing: Boolean)
internal data class AnalysisImageInput(val analysis: ComprehensiveAnalysis, val snapshot: B30Snapshot, val records: Map<Pair<String,String>, ScoreSnapshotEntry>)
internal data class AnalysisImageAssets(val covers: Map<String,Bitmap> = emptyMap(), val avatar: Bitmap? = null, val original: ((String)->Bitmap)? = null) {
    fun cover(id:String):Bitmap?=covers[id] ?: original?.invoke(id)
}

internal fun analysisImageInput(analysis: ComprehensiveAnalysis, snapshot: B30Snapshot): AnalysisImageInput {
    require(analysis.axes.size in 3..8) { "需要 3–8 个能力维度" }
    fun instant(value: String) = runCatching { Instant.parse(value) }.getOrNull()
    if (analysis.saveUpdatedAt != null && snapshot.saveUpdatedAt != null) {
        check(analysis.saveUpdatedAt == snapshot.saveUpdatedAt ||
            (instant(analysis.saveUpdatedAt) != null && instant(analysis.saveUpdatedAt) == instant(snapshot.saveUpdatedAt))) {
            "成绩与分析存档不同，请刷新成绩和分析后重新生成"
        }
    }
    val records = snapshot.items.associate { r -> (r.songId to r.difficulty) to ScoreSnapshotEntry(r.songId,r.songName,r.difficulty,r.score,r.accuracy,r.rks,r.isFullCombo,r.chartConstant) }.toMutableMap()
    records.putAll(snapshot.scoreRecords.associateBy { it.songId to it.difficulty })
    analysis.axes.forEach { axis ->
        check(axis.allCharts.size == axis.sampleCount) { "缺少完整贡献谱面，请刷新分析或升级服务器" }
        axis.allCharts.forEach { r -> check(records[r.songId to r.difficulty] != null) { "缺少贡献谱面成绩，请刷新成绩后重新生成" } }
    }
    return AnalysisImageInput(analysis,snapshot,records)
}

/** A single deadline covers the entire artwork batch, including stalled requests and queueing. */
internal suspend fun <T : Any> collectAnalysisAssets(keys: List<String>, deadlineMillis: Long = 2500, fetch: suspend (String) -> T?): Map<String,T> {
    val result = ConcurrentHashMap<String,T>()
    val permits = Semaphore(8)
    withTimeoutOrNull(deadlineMillis) {
        coroutineScope { keys.distinct().map { key -> async { permits.withPermit {
            try { fetch(key)?.let { result[key] = it } }
            catch(error: CancellationException){throw error}
            catch(_: Exception){ /* Optional artwork cannot discard a complete analysis. */ }
        } } }.awaitAll() }
    }
    return result.toMap()
}

internal class AnalysisImageRenderer(context: Context) {
    private val context = context.applicationContext
    private val artwork=AnalysisArtworkLoader(this.context)
    private val font = ResourcesCompat.getFont(context, R.font.source_han_sans_saira_hybrid) ?: Typeface.DEFAULT
    private val plates by lazy { mapOf(1 to R.drawable.challenge_green,2 to R.drawable.challenge_blue,3 to R.drawable.challenge_red,4 to R.drawable.challenge_gold,5 to R.drawable.challenge_rainbow).mapValues { BitmapFactory.decodeResource(context.resources,it.value) } }

    suspend fun render(analysis: ComprehensiveAnalysis, snapshot: B30Snapshot, target: File, offline: Boolean, progress: (Float) -> Unit): AnalysisImageResult = withContext(Dispatchers.IO) {
        val input = analysisImageInput(analysis,snapshot)
        progress(.03f)
        val ids = analysis.imageCharts.map { it.songId }.distinct()
        val avatarName = snapshot.playerProfile?.avatar?.takeIf { it.isNotBlank() && it != "..." }
        val files=artwork.requireAll(ids,offline,onProgress={done,total->
            if(total>0)progress(.03f+.11f*done/total)
        })
        val avatar=avatarName?.let {withTimeoutOrNull(1500){avatar(it,!offline)}}
        AnalysisArtworkBitmaps(files).use {originals->
            progress(.15f)
            renderPrepared(input,AnalysisImageAssets(avatar=avatar,original=originals::get),target,progress)
        }
        AnalysisImageResult(target,false)
    }

    suspend fun prefetch(analysis:ComprehensiveAnalysis) {artwork.requireAll(analysis.imageCharts.map{it.songId}.distinct(),false)}

    private suspend fun bitmap(url: String, cacheKey: String, width: Int, height: Int, network: Boolean): Bitmap? {
        val request = ImageRequest.Builder(context).data(url).size(width,height)
            .memoryCacheKey("analysis-software-$cacheKey").diskCacheKey(cacheKey)
            .allowHardware(false).allowRgb565(false).networkCachePolicy(if (network) CachePolicy.ENABLED else CachePolicy.DISABLED).build()
        return ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    }
    private suspend fun avatar(name: String, network: Boolean): Bitmap? {
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).joinToString("") { "%02x".format(it) }
        val url="${BuildConfig.API_BASE_URL.trimEnd('/')}/avatar/$hash.png"
        return bitmap(url,"avatar-$hash",480,240,network)
    }

    internal suspend fun renderPrepared(input: AnalysisImageInput, assets: AnalysisImageAssets, target: File, progress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        val background = input.analysis.imageCharts.firstOrNull()?.songId?.let {assets.cover(it)}?.let { art ->
            val small = Bitmap.createScaledBitmap(art,320,180,true)
            try { smoothArtworkBlur(small,12) } finally { if (small !== art) small.recycle() }
        }
        try {
            val document = AnalysisDocument(input,assets,background,font,plates)
            val scale = ANALYSIS_IMAGE_WIDTH / 1200f
            val height = (document.height * scale).roundToInt()
            val stripHeight = 384
            val strip = Bitmap.createBitmap(ANALYSIS_IMAGE_WIDTH,stripHeight,Bitmap.Config.ARGB_8888)
            target.parentFile?.mkdirs()
            val atomic = AtomicFile(target)
            val stream = atomic.startWrite()
            val png = StripPngWriter(stream,ANALYSIS_IMAGE_WIDTH,height)
            try {
                for (top in 0 until height step stripHeight) {
                    currentCoroutineContext().ensureActive()
                    val rows = minOf(stripHeight,height-top)
                    strip.eraseColor(Color.rgb(17,24,34))
                    val canvas = Canvas(strip)
                    canvas.scale(scale,scale); canvas.translate(0f,-top/scale)
                    document.draw(canvas,top/scale,(top+rows)/scale)
                    png.write(strip,rows)
                    progress(.15f+.84f*(top+rows)/height)
                }
                png.finish(); atomic.finishWrite(stream)
                check(target.isFile && !File(target.path+".new").exists()) { "无法完成图片写入，请检查存储空间" }
                progress(1f)
            } catch (error: Throwable) { png.abort(); atomic.failWrite(stream); throw error }
            finally { strip.recycle() }
        } finally { background?.recycle() }
    }
}

/** Coordinates are the approved 1200 px Phi-Plugin design; all ink is drawn natively at 3x. */
private class AnalysisDocument(
    private val input: AnalysisImageInput, private val assets: AnalysisImageAssets, private val background: Bitmap?,
    private val font: Typeface, private val plates: Map<Int,Bitmap>,
) {
    private val analysis = input.analysis
    private val sections = analysis.axes.runningFold(936f) { y,_ -> y+180f }
    val height = sections.last()+75f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val white = Color.WHITE
    private fun color(value: String) = Color.parseColor(value)
    private fun fill(canvas: Canvas, area: RectF, value: Int) { paint.shader=null;paint.color=value;paint.style=Paint.Style.FILL;canvas.drawRect(area,paint) }
    private fun path(canvas: Canvas, points: List<Pair<Float,Float>>, value: Int, stroke: Float = 0f, dashed: Boolean = false) {
        val p=Path().apply { points.forEachIndexed { i,(x,y) -> if(i==0) moveTo(x,y) else lineTo(x,y) };if(points.size>2)close() }
        paint.shader=null;paint.color=value;paint.style=if(stroke>0)Paint.Style.STROKE else Paint.Style.FILL;paint.strokeWidth=stroke
        paint.pathEffect=if(dashed)DashPathEffect(floatArrayOf(7f,7f),0f) else null
        canvas.drawPath(p,paint);paint.pathEffect=null;paint.style=Paint.Style.FILL
    }
    private fun text(canvas: Canvas, value: String, x: Float, y: Float, size: Float, align: Paint.Align=Paint.Align.LEFT, tint: Int=white, maxWidth: Float=1200f) {
        paint.shader=null;paint.color=tint;paint.typeface=font;paint.textAlign=align;paint.textSize=size;paint.style=Paint.Style.FILL
        val fitted=if(paint.measureText(value)>maxWidth) android.text.TextUtils.ellipsize(value,android.text.TextPaint(paint),maxWidth,android.text.TextUtils.TruncateAt.END).toString() else value
        canvas.drawText(fitted,x,y,paint)
    }
    private fun cover(canvas: Canvas, bitmap: Bitmap, rect: RectF) {
        val factor=maxOf(rect.width()/bitmap.width,rect.height()/bitmap.height)
        val w=bitmap.width*factor;val h=bitmap.height*factor
        val save=canvas.save();canvas.clipRect(rect)
        paint.shader=null;paint.color=white;paint.style=Paint.Style.FILL
        canvas.drawBitmap(bitmap,null,RectF(rect.centerX()-w/2,rect.centerY()-h/2,rect.centerX()+w/2,rect.centerY()+h/2),paint)
        canvas.restoreToCount(save)
    }
    private fun cutCover(canvas: Canvas, bitmap: Bitmap?, vertices: List<Pair<Float,Float>>, rect: RectF) {
        path(canvas,vertices,color("#202a34"))
        if(bitmap==null)return
        val clip=Path().apply { vertices.forEachIndexed { i,(x,y)->if(i==0)moveTo(x,y) else lineTo(x,y) };close() }
        val save=canvas.save();canvas.clipPath(clip);cover(canvas,bitmap,rect);canvas.restoreToCount(save)
    }
    fun draw(canvas: Canvas, top: Float, bottom: Float) {
        paint.shader=LinearGradient(0f,0f,1200f,height,intArrayOf(color("#111822"),color("#202a34"),color("#0a1118")),null,Shader.TileMode.CLAMP)
        paint.color=white;canvas.drawRect(0f,top,1200f,bottom,paint);paint.shader=null
        if(background!=null) { cover(canvas,background,RectF(-120f,-height*.1f,1320f,height*1.1f));fill(canvas,RectF(0f,top,1200f,bottom),Color.argb(145,0,0,0)) }
        if(top<290f) header(canvas)
        if(top<920f && bottom>315f) radar(canvas)
        analysis.axes.forEachIndexed { i,axis ->
            val y=sections[i]
            if(bottom>=y-16f && top<=y+48f) sectionHeader(canvas,axis,y)
            if(axis.representatives.isEmpty() && bottom>y+60 && top<y+125) text(canvas,"暂无代表谱面",65f,y+100f,21f,tint=Color.LTGRAY)
            axis.representatives.forEachIndexed { j,chart ->
                val cardY=y+55f
                val cardX=35f+j*395f
                if(bottom>=cardY-16f && top<=cardY+116f) card(canvas,chart,j,cardX,cardY)
            }
        }
        if(bottom>height-60f) text(canvas,"Phi Score Query · ${BuildConfig.VERSION_NAME} · https://phiscorequery.top/ · 谱面标签数据较少，结果仅供参考",1174f,height-30f,12f,Paint.Align.RIGHT,Color.LTGRAY)
    }
    private fun header(canvas: Canvas) {
        path(canvas,listOf(76f to 38f,1160f to 38f,1135f to 122f,51f to 122f),Color.argb(185,5,7,8))
        path(canvas,listOf(70f to 38f,45f to 122f),white,6f)
        text(canvas,"Phigros 综合实力分析",93f,94f,40f)
        val save=canvas.save();canvas.translate(0f,130f)
        path(canvas,listOf(117.84f to 51.6f,684f to 51.6f,662.16f to 124.4f,96f to 124.4f),Color.argb(174,5,7,8))
        path(canvas,listOf(789.6f to 32f,1056f to 32f,1022.4f to 144f,756f to 144f),Color.argb(174,5,7,8))
        path(canvas,listOf(789.6f to 32f,756f to 144f),white,4f)
        cutCover(canvas,assets.avatar,listOf(108f to 48f,244f to 48f,220f to 128f,84f to 128f),RectF(84f,48f,244f,128f))
        val profile=input.snapshot.playerProfile
        val rank=profile?.challengeModeRank ?: 0
        val rankText=rank.toString()
        val group=rankText.firstOrNull()?.digitToIntOrNull() ?: 0
        val level=if(rank>0)rankText.drop(1).trimStart('0').ifEmpty{"0"} else "—"
        plates[group]?.let { cover(canvas,it,RectF(246f,61f,310f,92.5f)) }
        text(canvas,level,278f,80f,27f,Paint.Align.CENTER)
        path(canvas,listOf(230.2f to 94f,331f to 94f,323.8f to 118f,223f to 118f),white)
        text(canvas,"%.4f".format(Locale.ROOT,input.snapshot.totalRks),277f,113f,20f,Paint.Align.CENTER,Color.BLACK)
        text(canvas,profile?.nickname ?: "Phigros Player",505f,98f,30f,Paint.Align.CENTER,maxWidth=340f)
        val time=runCatching { Instant.parse(analysis.saveUpdatedAt ?: input.snapshot.saveUpdatedAt).atOffset(ZoneOffset.ofHours(8)).format(DateTimeFormatter.ofPattern("yyyy MMM.dd HH:mm:ss",Locale.US)) }.getOrDefault("—")
        text(canvas,time,684f,45f,14f,Paint.Align.RIGHT)
        val data=input.snapshot.playerData ?: "—"
        val dataWidth=(44f+data.length*7.2f).coerceIn(112f,270f)
        path(canvas,listOf(83f to 133f,(77f+dataWidth) to 133f,(71f+dataWidth) to 153f,77f to 153f),Color.argb(180,5,7,8))
        fill(canvas,RectF(87f,137f,108f,149f),white);fill(canvas,RectF(92f,140f,103f,146f),color("#111822"))
        text(canvas,data,115f,148f,13f,maxWidth=240f)
        listOf("\\","AT","IN","HD","EZ").forEachIndexed { i,v->text(canvas,v,802.5f+i*48f,53f,15f,Paint.Align.CENTER) }
        listOf("C","FC","Phi").forEachIndexed { row,label ->
            val start=799f-row*3.5f;val y=81f+row*28f
            text(canvas,label,start,y,15f,Paint.Align.CENTER)
            listOf("AT","IN","HD","EZ").forEachIndexed { i,diff ->
                val counts=input.snapshot.gradeCounts[diff]
                val value=when(row){0->counts?.clear;1->counts?.fullCombo;else->counts?.phi}
                text(canvas,value?.toString() ?: "—",start+(i+1)*48f,y,15f,Paint.Align.CENTER)
            }
        }
        canvas.restoreToCount(save)
    }
    private fun radar(canvas: Canvas) {
        val save=canvas.save();canvas.translate(0f,120f)
        path(canvas,listOf(78f to 202f,1160f to 202f,1118f to 796f,36f to 796f),Color.argb(185,7,16,27))
        path(canvas,listOf(78f to 202f,36f to 796f),Color.argb(178,255,255,255),2f)
        val values=analysis.axes.mapNotNull { it.score?.takeIf(Double::isFinite) }
        val mean=values.takeIf { it.size>=2 }?.average()
        val range=mean?.let { m -> (.25*ceil(values.maxOf { abs(it-m) }*1.15/.25)).coerceAtLeast(.5) }
        text(canvas,if(mean!=null)"能力倾向" else "能力分布",104f,239f,21f)
        tagPanel(canvas,true,112f,338f)
        tagPanel(canvas,false,886f,338f)
        canvas.scale(.84f,.84f,600f,505f)
        val n=analysis.axes.size
        fun point(i:Int,ratio:Double): Pair<Float,Float> {val a=-PI/2+i*2*PI/n;return (600+cos(a)*185*ratio).toFloat() to (505+sin(a)*185*ratio).toFloat()}
        for(ring in 1..4)path(canvas,(0 until n).map{point(it,ring/4.0)},Color.argb(if(mean!=null&&ring==2)166 else 49,203,217,226),if(mean!=null&&ring==2)2f else 1f,mean!=null&&ring==2)
        (0 until n).forEach { path(canvas,listOf(600f to 505f,point(it,1.0)),Color.argb(41,192,212,226),1f) }
        val data=analysis.axes.mapIndexed { i,a->a.score?.takeIf(Double::isFinite)?.let {v->point(i,if(mean!=null) (.5+(v-mean)/(2*range!!)).coerceIn(0.0,1.0) else (v/analysis.axisMax.coerceAtLeast(1.0)).coerceIn(0.0,1.0))} }
        if(data.all {it!=null}) {path(canvas,data.filterNotNull(),Color.argb(75,106,208,245));path(canvas,data.filterNotNull(),color("#b7eaff"),4f)}
        else (0 until n).forEach { i->val a=data[i];val b=data[(i+1)%n];if(a!=null&&b!=null)path(canvas,listOf(a,b),color("#b7eaff"),4f) }
        analysis.axes.forEachIndexed { i,a->
            data[i]?.let {(x,y)->paint.color=white;paint.style=if(a.preliminary)Paint.Style.STROKE else Paint.Style.FILL;paint.strokeWidth=2f;canvas.drawCircle(x,y,6f,paint);paint.style=Paint.Style.FILL}
            val (x,y)=point(i,1.43)
            text(canvas,a.name,x,y-18f,if(n>=7)20f else 23f,Paint.Align.CENTER,maxWidth=if(n>=7)165f else 250f)
            text(canvas,a.score?.let {"%.2f".format(Locale.ROOT,it)} ?: "—",x,y+19f,36f,Paint.Align.CENTER)
            if(mean!=null&&a.score!=null)text(canvas,"%+.2f".format(Locale.ROOT,a.score-mean),x,y+46f,19f,Paint.Align.CENTER,Color.LTGRAY)
        }
        canvas.restoreToCount(save)
        if(mean!=null){path(canvas,listOf(904f to 877f,936f to 877f),Color.LTGRAY,2f,true);text(canvas,"均值 %.2f".format(Locale.ROOT,mean),947f,884f,18f,tint=Color.LTGRAY)}
    }
    private fun tagPanel(canvas: Canvas, strong: Boolean, x: Float, y: Float) {
        val tint=color(if(strong)"#b7eaff" else "#d9dce9")
        val edge=if(strong)x else x+202f
        val label=if(strong)x+28f else x+174f
        val align=if(strong)Paint.Align.LEFT else Paint.Align.RIGHT
        text(canvas,analysis.tagPanelTitle(strong),edge,y,21f,align,tint)
        path(canvas,listOf(x to y+15f,x+202f to y+15f),Color.argb(75,255,255,255),1f)
        val tags=analysis.imageTags(strong)
        val ranked = analysis.hasTagRankings
        if(tags.isEmpty())text(canvas,analysis.tagEmptyMessage(),edge,y+65f,16f,align,Color.LTGRAY,maxWidth=202f)
        tags.forEachIndexed {i,tag->
            val baseline=y+64f+i*75f
            text(canvas,"0${i+1}",edge,baseline,13f,align,Color.LTGRAY)
            text(canvas,tag.name,label,baseline,20f,align,white,maxWidth=174f)
            val value = if (ranked) "%+.2f RKS".format(Locale.ROOT, tag.rankingScore)
                else "%.2f RKS".format(Locale.ROOT, tag.score)
            text(canvas,value,label,baseline+25f,18f,align,tint)
            if(tag.preliminary) text(canvas,"证据不足",label,baseline+44f,12f,align,Color.LTGRAY)
        }
    }
    private fun sectionHeader(canvas: Canvas, axis: AbilityAxis, y: Float) {
        val end=49f+(axis.name.length*24f+54f).coerceAtLeast(107f)+94f
        path(canvas,listOf(49f to y,end to y,(end-10) to y+34,39f to y+34),Color.argb(192,5,7,8))
        text(canvas,axis.name,65f,y+26,24f)
        path(canvas,listOf((end-94) to y,end to y,(end-10) to y+34,(end-104) to y+34),white)
        text(canvas,axis.score?.let {"%.2f".format(Locale.ROOT,it)} ?: "—",end-51,y+25,24f,Paint.Align.CENTER,Color.BLACK)
        path(canvas,listOf((end+22) to y+17,1154f to y+17),Color.argb(90,255,255,255),1f)
        if(axis.preliminary&&axis.score!=null)text(canvas,"初步结果",1145f,y+5,15f,Paint.Align.RIGHT,Color.LTGRAY)
    }
    private fun card(canvas: Canvas, chart: AbilityRepresentative, index: Int, x: Float, y: Float) {
        val save=canvas.save();canvas.translate(x,y)
        val record=input.records.getValue(chart.songId to chart.difficulty)
        val accent=color(if(chart.difficulty=="AT")"#f00000" else "#00b7f0")
        paint.setShadowLayer(10f,0f,0f,Color.argb(90,255,255,255))
        fill(canvas,RectF(141f,5f,345.6f,95f),(accent and 0xffffff) or (77 shl 24));paint.clearShadowLayer()
        path(canvas,listOf(345.6f to 5f,345.6f to 95f),accent,3f)
        paint.typeface=font
        val title=fitImageTitle(chart.songName,paint,177f)
        val first=if(title.lines.size==1)25f else 25f-(title.size+1f)/2f
        title.lines.forEachIndexed {i,line->text(canvas,line,268f,first+i*(title.size+1f),title.size,Paint.Align.CENTER,maxWidth=177f)}
        text(canvas,"RKS",213f,54f,11f);text(canvas,"%.2f".format(Locale.ROOT,chart.rks),278f,60f,28f,Paint.Align.CENTER)
        path(canvas,listOf(206f to 66f,339f to 66f),white,2f)
        text(canvas,"%.2f%%".format(Locale.ROOT,record.accuracy),268f,85f,16f,Paint.Align.CENTER)
        cutCover(canvas,assets.cover(chart.songId),listOf(28.476f to 2.54f,180f to 2.54f,151.524f to 97.46f,0f to 97.46f),RectF(0f,2.54f,180f,97.46f))
        path(canvas,listOf(1.08f to 0f,28.8f to 0f,24.12f to 15.6f,-3.6f to 15.6f),white)
        text(canvas,"#${index+1}",12.6f,12f,12f,Paint.Align.CENTER,Color.BLACK)
        val difficulty=color(when(chart.difficulty){"EZ"->"#92d050";"HD"->"#00b0f0";"AT"->"#6e6e6e";else->"#ff0000"})
        path(canvas,listOf(-14.004f to 68.68f,44f to 68.68f,34.6f to 100f,-23.4f to 100f),difficulty)
        text(canvas,chart.difficulty+" "+(record.chartConstant?.let {"%.1f".format(Locale.ROOT,it)} ?: "—"),10f,89f,13f,Paint.Align.CENTER)
        canvas.restoreToCount(save)
    }
}
