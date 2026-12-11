package com.cryptoassistant.scalper

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

class SparkChart(context: Context): View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var points=emptyList<Double>()
    private var color=Color.rgb(42,201,154)
    fun update(values:List<Double>,tint:Int) {
        if(points==values && color==tint) return
        points=values.toList(); color=tint; invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        if(points.size<2 || width<=0 || height<=0) return
        val lo=points.minOrNull()!!; val hi=points.maxOrNull()!!
        val spread=max(hi-lo,max(abs(hi)*0.00001,1e-9))
        val inset=3f*resources.displayMetrics.density
        val w=max(1f,width-2*inset); val h=max(1f,height-2*inset)
        val path=Path()
        points.forEachIndexed { i,v ->
            val x=inset+w*i/(points.size-1)
            val y=if(hi==lo) height/2f else inset+h*(1-(v-lo)/spread).toFloat()
            if(i==0) path.moveTo(x,y) else path.lineTo(x,y)
        }
        val area=Path(path).apply { lineTo(inset+w,height.toFloat()); lineTo(inset,height.toFloat()); close() }
        paint.style=Paint.Style.FILL
        paint.shader=LinearGradient(0f,0f,0f,height.toFloat(),(color and 0x00ffffff) or 0x30000000,color and 0x00ffffff,Shader.TileMode.CLAMP)
        canvas.drawPath(area,paint); paint.shader=null
        paint.color=color; paint.style=Paint.Style.STROKE; paint.strokeWidth=1.6f*resources.displayMetrics.density
        canvas.drawPath(path,paint); paint.style=Paint.Style.FILL
    }
}

class OutcomeChart(context:Context):View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var counts=listOf(0,0,0,0)
    private val colors=listOf(0xff2ac99a.toInt(),0xff60a5fa.toInt(),0xfffabe4b.toInt(),0xfff76777.toInt())
    fun update(values:List<Int>) { if(counts!=values) { counts=values.toList(); invalidate() } }
    override fun onDraw(c:Canvas) {
        val d=resources.displayMetrics.density
        val size=min(width,height)*0.75f
        if(size<=0) return
        val r=RectF((width-size)/2,(height-size)/2,(width+size)/2,(height+size)/2)
        paint.style=Paint.Style.STROKE; paint.strokeWidth=12*d; paint.color=0xff324152.toInt()
        c.drawOval(r,paint)
        val total=counts.sum()
        var angle=-90f
        if(total>0) counts.forEachIndexed { i,n ->
            val sweep=360f*n/total
            paint.color=colors[i]; c.drawArc(r,angle,sweep,false,paint); angle+=sweep
        }
        paint.style=Paint.Style.FILL; paint.color=Color.WHITE; paint.textAlign=Paint.Align.CENTER; paint.textSize=23*d
        c.drawText(total.toString(),width/2f,height/2f+8*d,paint)
        paint.textAlign=Paint.Align.LEFT
    }
}

class NavIcon(context:Context,private val kind:Int):View(context) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    var tint=0xff94a3b8.toInt()
        set(value) { field=value; invalidate() }
    override fun onDraw(c:Canvas) {
        super.onDraw(c)
        c.save(); c.translate(width/2f,height/2f)
        val scale=min(width,height)/28f; c.scale(scale,scale)
        p.color=tint; p.strokeWidth=1.8f; p.style=Paint.Style.STROKE; p.strokeCap=Paint.Cap.ROUND; p.strokeJoin=Paint.Join.ROUND
        fun line(a:Float,b:Float,x:Float,y:Float)=c.drawLine(a,b,x,y,p)
        when(kind) {
            0 -> for(x in listOf(-10f,2f)) for(y in listOf(-10f,2f)) c.drawRoundRect(x,y,x+8,y+8,2f,2f,p)
            1 -> { c.drawCircle(0f,0f,10f,p); c.drawCircle(0f,0f,5f,p); line(0f,0f,8f,-8f); p.style=Paint.Style.FILL; c.drawCircle(4f,-4f,2f,p) }
            2 -> { for(i in 0..2) { val x=-8f+i*8; val y=if(i==1) -7f else -3f; line(x,y-3,x,y+12); c.drawRect(x-2.5f,y,x+2.5f,y+7,p) } }
            3 -> { line(-10f,10f,10f,10f); line(-10f,10f,-10f,-10f); line(-6f,6f,-6f,0f); line(0f,6f,0f,-4f); line(6f,6f,6f,-9f) }
            else -> { c.drawCircle(0f,0f,8f,p); c.drawCircle(0f,0f,3f,p); for(i in 0..7) { val a=i*PI/4; line((cos(a)*8).toFloat(),(sin(a)*8).toFloat(),(cos(a)*11).toFloat(),(sin(a)*11).toFloat()) } }
        }
        c.restore()
    }
}
