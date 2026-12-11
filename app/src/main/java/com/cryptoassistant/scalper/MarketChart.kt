package com.cryptoassistant.scalper

import android.content.Context
import android.graphics.*
import android.view.View
import java.util.Locale
import kotlin.math.*

class MarketChart(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val green = Color.rgb(42,201,154)
    private val red = Color.rgb(247,103,119)
    private val colors = listOf(Color.rgb(45,212,191),Color.rgb(250,190,75),Color.rgb(96,165,250))
    private val muted = Color.rgb(148,163,184)
    private var points = emptyList<ChartPoint>()
    private var levels = emptyList<Triple<String,Double,Int>>()
    private var fresh = false
    private var title = ""
    private fun dp(v: Float) = v * resources.displayMetrics.density
    fun update(symbol: String, data: List<ChartPoint>, q: Quote?, position: Position?, current: Boolean) {
        title = symbol + "  /  M1"
        points = data
        fresh = current
        levels = buildList {
            if (position != null) {
                add(Triple("TP",position.targetPrice(),green))
                add(Triple("ENTRY",position.entry,Color.rgb(96,165,250)))
                add(Triple("SL",position.stopPrice(),red))
            }
            if (q != null && current) add(Triple("MARKET",if (position != null) q.exit(position.side) else (q.bid+q.ask)/2,Color.WHITE))
        }
        invalidate()
    }
    private fun line(c: Canvas,x1: Float,y1: Float,x2: Float,y2: Float,color: Int,width: Float=1f) {
        paint.color=color; paint.strokeWidth=dp(width); paint.style=Paint.Style.STROKE
        c.drawLine(x1,y1,x2,y2,paint); paint.style=Paint.Style.FILL
    }
    private fun text(c: Canvas,s: String,x: Float,y: Float,color: Int=muted,size: Float=10f) {
        paint.color=color; paint.textSize=dp(size); paint.style=Paint.Style.FILL; c.drawText(s,x,y,paint)
    }
    private fun price(v: Double): String = String.format(Locale.US,if (v>=1000) "%.2f" else if(v>=1) "%.4f" else "%.6f",v)
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val left=dp(12f); val right=width-dp(88f)
        val top=dp(52f); val bottom=height-dp(22f)
        text(c,title,left,dp(20f),Color.WHITE,14f)
        val legend=listOf("EMA 9","EMA 21","EMA 50")
        legend.forEachIndexed { i, v -> text(c,v,left+dp(63f)*i,dp(38f),colors[i],10f) }
        if (points.isEmpty() || right <= left || bottom <= top) {
            text(c,"Ожидание рыночных свечей",left,dp(85f),muted,12f); return
        }
        val values=points.flatMap { listOf(it.candle.low,it.candle.high,it.fast,it.mid,it.slow) }+levels.map { it.second }
        val minV=values.minOrNull()!!; val maxV=values.maxOrNull()!!
        val padding=max((maxV-minV)*0.09,maxV*0.0001)
        val lo=minV-padding; val hi=maxV+padding
        fun y(v: Double) = bottom-((v-lo)/(hi-lo)).toFloat()*(bottom-top)
        val step=(right-left)/points.size
        fun x(i: Int)=left+step*(i+0.5f)
        for (i in 0..4) {
            val value=lo+(hi-lo)*i/4
            val yy=y(value)
            line(c,left,yy,right,yy,Color.rgb(40,55,72))
            if(levels.none { abs(y(it.second)-yy)<dp(12f) }) text(c,price(value),right+dp(4f),yy+dp(3f))
        }
        points.forEachIndexed { i,p ->
            val b=p.candle; val color=if(b.close>=b.open) green else red
            line(c,x(i),y(b.high),x(i),y(b.low),color)
            paint.color=color; paint.style=Paint.Style.FILL
            val a=min(y(b.open),y(b.close)); val z=max(y(b.open),y(b.close))
            val half=max(0.7f,step*0.32f)
            c.drawRect(x(i)-half,a,x(i)+half,max(z,a+dp(1f)),paint)
        }
        for (k in 0..2) {
            val path=Path()
            points.forEachIndexed { i,p ->
                val v=when(k) {0->p.fast;1->p.mid;else->p.slow}
                if(i==0) path.moveTo(x(i),y(v)) else path.lineTo(x(i),y(v))
            }
            paint.color=colors[k]; paint.strokeWidth=dp(1.4f); paint.style=Paint.Style.STROKE
            c.drawPath(path,paint); paint.style=Paint.Style.FILL
        }
        val sorted=levels.sortedBy { y(it.second) }
        val gap=dp(13f)
        val labels=mutableListOf<Float>()
        sorted.forEachIndexed { i, level ->
            val yy=y(level.second)
            labels.add(max(yy,if(i==0) top else labels.last()+gap))
        }
        if(labels.isNotEmpty()) {
            labels[labels.lastIndex]=min(labels.last(),bottom)
            for(i in labels.lastIndex-1 downTo 0) labels[i]=min(labels[i],labels[i+1]-gap)
        }
        sorted.forEachIndexed { i,(name,value,color) ->
            val yy=y(value)
            paint.pathEffect=DashPathEffect(floatArrayOf(dp(4f),dp(3f)),0f)
            line(c,left,yy,right,yy,color); paint.pathEffect=null
            line(c,right,yy,right+dp(3f),labels[i],color)
            text(c,name+" "+price(value),right+dp(5f),labels[i]+dp(3f),color,9f)
        }
        text(c,if(fresh) "LIVE · Bid/Ask" else "Данные не актуальны",left,height-dp(6f),if(fresh) green else muted,10f)
    }
}
