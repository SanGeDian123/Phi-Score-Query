package xyz.plcliangpicup.phigrosscore.ui

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import xyz.plcliangpicup.phigrosscore.BuildConfig
import xyz.plcliangpicup.phigrosscore.data.AnalysisImageTiles
import java.io.File
import kotlin.math.*

@Composable internal fun AnalysisImagePreview(image:File,artworkMissing:Boolean=false,onDismiss:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var zoom by remember {mutableFloatStateOf(1f)}
    var busy by remember {mutableStateOf(false)}
    var info by remember {mutableStateOf(false)}
    val source=remember(image.absolutePath,image.lastModified()){AnalysisImageTiles(image)}
    val horizontal=rememberScrollState()
    val list=rememberLazyListState()
    var panJob by remember {mutableStateOf<Job?>(null)}
    DisposableEffect(source){onDispose{source.close()}}
    fun export(share:Boolean=false) {
        if(busy)return
        busy=true
        scope.launch {
            try {
                val files=listOf(image)
                if(share)shareAnalysisFiles(context,files)
                else {
                    withContext(Dispatchers.IO){files.forEachIndexed {index,file->saveB30ImageToGallery(context,file,"Phi-Analysis-${System.currentTimeMillis()}-${index+1}.png")}}
                    Toast.makeText(context,"已保存到相册",Toast.LENGTH_SHORT).show()
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){Toast.makeText(context,e.message?:"导出失败，请重试",Toast.LENGTH_LONG).show()}
            finally{busy=false}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){if(it)export()}
    fun save() {
        if(Build.VERSION.SDK_INT<=Build.VERSION_CODES.P&&ContextCompat.checkSelfPermission(context,Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED){permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)}else export()
    }
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("综合实力分析",Modifier.weight(1f).padding(start=8.dp),style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    IconButton(onClick={info=true}){Icon(Icons.Default.Info,"导出说明")}
                    IconButton(enabled=!busy,onClick={save()}){if(busy)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)else Icon(Icons.Default.SaveAlt,"保存到相册")}
                    IconButton(enabled=!busy,onClick={export(true)}){Icon(Icons.Default.Share,"分享原图文件")}
                    IconButton(onClick=onDismiss){Icon(Icons.Default.Close,"关闭分析图片")}
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val density=LocalDensity.current
                    val viewport=with(density){maxWidth.toPx()}
                    val viewportWidth=maxWidth
                    val displayWidth=maxWidth*zoom
                    val sample=source.sampleFor((viewport*zoom).roundToInt())
                    Box(Modifier.fillMaxSize().semantics {
                        stateDescription="缩放 ${(zoom*100).roundToInt()}%"
                        customActions=listOf(CustomAccessibilityAction("放大"){zoom=(zoom*1.25f).coerceAtMost(6f);true},CustomAccessibilityAction("缩小"){zoom=(zoom/1.25f).coerceAtLeast(.5f);true},CustomAccessibilityAction("还原缩放"){zoom=1f;true})
                    }.pointerInput(source,viewport) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed=false)
                            do {
                                val event=awaitPointerEvent(PointerEventPass.Initial)
                                if(event.changes.count{it.pressed}>=2) {
                                    val factor=event.calculateZoom()
                                    val pan=event.calculatePan()
                                    val center=event.calculateCentroid(useCurrent=false)
                                    val old=zoom
                                    val next=(old*factor).coerceIn(.5f,6f)
                                    val ratio=next/old
                                    val oldTile=source.tileHeight.toFloat()/source.width*viewport*old
                                    val scrollY=list.firstVisibleItemIndex*oldTile+list.firstVisibleItemScrollOffset
                                    val desiredY=((scrollY+center.y)*ratio-center.y-pan.y).coerceAtLeast(0f)
                                    val newTile=source.tileHeight.toFloat()/source.width*viewport*next
                                    val index=floor(desiredY/newTile).toInt().coerceIn(0,source.count-1)
                                    zoom=next
                                    list.requestScrollToItem(index,(desiredY-index*newTile).roundToInt().coerceAtLeast(0))
                                    val oldInset=viewport*(1-old).coerceAtLeast(0f)/2
                                    val newInset=viewport*(1-next).coerceAtLeast(0f)/2
                                    val desiredX=((horizontal.value+center.x-oldInset)*ratio+newInset-center.x-pan.x).roundToInt().coerceAtLeast(0)
                                    panJob?.cancel();panJob=scope.launch{withFrameNanos{};horizontal.scrollTo(desiredX)}
                                    event.changes.forEach{it.consume()}
                                }
                            } while(event.changes.any{it.pressed})
                        }
                    }.horizontalScroll(horizontal)) {
                        Box(Modifier.width(viewportWidth*maxOf(1f,zoom)).fillMaxHeight(),contentAlignment=Alignment.TopCenter) {
                            LazyColumn(Modifier.width(displayWidth).fillMaxHeight().semantics{contentDescription="综合分析长图"},state=list) {
                                items((0 until source.count).toList(),key={it}) {index->
                                    val bitmap by produceState<Bitmap?>(null,source,index,sample){value=withContext(Dispatchers.IO){source.decode(index,source.width/sample)}}
                                    val tileModifier=Modifier.width(displayWidth).height(displayWidth*source.rows(index).toFloat()/source.width)
                                    val tile=bitmap
                                    if(tile!=null)Image(tile.asImageBitmap(),if(index==0)"Phigros 综合实力分析图片"else null,tileModifier,contentScale=ContentScale.FillBounds)
                                    else Box(tileModifier,contentAlignment=Alignment.Center){CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if(info)AlertDialog(onDismissRequest={info=false},text={Text((if(artworkMissing)"请重新生成以补齐曲绘。\n\n"else "")+"双指缩放，拖动查看。保存和分享均使用 PNG 原文件。")},confirmButton={TextButton(onClick={info=false}){Text("关闭")}})
}

internal fun shareAnalysisFiles(context:android.content.Context,files:List<File>) {
    require(files.isNotEmpty())
    val uris=ArrayList(files.map{FileProvider.getUriForFile(context,"${BuildConfig.APPLICATION_ID}.files",it)})
    val intent=Intent(if(uris.size==1)Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type="application/octet-stream"
        if(uris.size==1)putExtra(Intent.EXTRA_STREAM,uris.single())else putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
        clipData=ClipData.newUri(context.contentResolver,"Phigros 综合实力分析",uris.first()).apply{uris.drop(1).forEach{addItem(ClipData.Item(it))}}
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent,"分享 Phigros 综合实力分析原图"))
}
