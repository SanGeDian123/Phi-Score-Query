package xyz.plcliangpicup.phigrosscore.data

import android.graphics.Paint
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

internal data class ImageTitleLayout(val lines: List<String>, val size: Float)

/** Measure actual glyphs and split at character boundaries; keep all ink inside the card. */
internal fun fitImageTitle(value: String, paint: Paint, width: Float, normal: Float = 15f, wrapped: Float = 12.5f): ImageTitleLayout {
    val title=value.trim()
    paint.textSize=normal
    if(paint.measureText(title)<=width)return ImageTitleLayout(listOf(title),normal)
    paint.textSize=wrapped
    val boundaries=BreakIterator.getCharacterInstance(Locale.ROOT).apply{setText(title)}
    var offset=boundaries.first()
    var best:Pair<String,String>?=null
    var bestScore=Float.POSITIVE_INFINITY
    while(true) {
        offset=boundaries.next();if(offset==BreakIterator.DONE||offset>=title.length)break
        val left=title.take(offset).trimEnd();val right=title.drop(offset).trimStart()
        if(left.isEmpty()||right.isEmpty())continue
        val a=paint.measureText(left);val b=paint.measureText(right)
        val wordBreak=title[offset-1].isWhitespace()||title[offset].isWhitespace()||title[offset-1] in "-/：:·"
        val score=maxOf(a,b)+abs(a-b)*.15f+if(wordBreak)0f else 18f
        if(score<bestScore){bestScore=score;best=left to right}
    }
    val lines=best?.let{listOf(it.first,it.second)} ?: listOf(title)
    val size=minOf(wrapped,wrapped*width/lines.maxOf{paint.measureText(it)}.coerceAtLeast(1f)).coerceAtLeast(wrapped*.6f)
    paint.textSize=size
    return ImageTitleLayout(lines.map {line->
        if(paint.measureText(line)<=width)line else {
            val iterator=BreakIterator.getCharacterInstance(Locale.ROOT).apply{setText(line)}
            val ends=mutableListOf(0)
            while(true){val end=iterator.next();if(end==BreakIterator.DONE)break;ends+=end}
            var low=0;var high=ends.lastIndex
            while(low<high){val mid=(low+high+1)/2;if(paint.measureText(line.take(ends[mid])+"…")<=width)low=mid else high=mid-1}
            line.take(ends[low])+"…"
        }
    },size)
}
