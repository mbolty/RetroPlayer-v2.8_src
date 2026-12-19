package com.retro.player.ui
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.retro.player.R
class VerticalSlider @JvmOverloads constructor(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d) {
    var max = 3000; var min = -1500
    var progress = 0; set(v) { field = v.coerceIn(min,max); onProgressChanged?.invoke(field); invalidate() }
    var onProgressChanged: ((Int) -> Unit)? = null
    private val rp = Paint(Paint.ANTI_ALIAS_FLAG); private val pp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val zp = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ep = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = c.getColor(R.color.bg_black) }
    private val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.getColor(R.color.lcd_amber_bright); strokeWidth = 2f }
    private val tk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.getColor(R.color.chrome_mid); strokeWidth = 1f }
    private var drag = false
    init { isClickable = true; isFocusable = true }
    override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(maxOf(MeasureSpec.getSize(w),(48*resources.displayMetrics.density).toInt()),maxOf(0,MeasureSpec.getSize(h))) }
    override fun onDraw(cv: Canvas) {
        val w=width.toFloat(); val h=height.toFloat(); if(w<=0||h<=0) return
        val tH=(52*resources.displayMetrics.density).toFloat(); val rT=tH/2; val rB=h-tH/2; val rH=rB-rT; if(rH<=0) return
        val rW=(10*resources.displayMetrics.density).toFloat(); val rL=(w-rW)/2; val rR=rL+rW
        rp.color=context.getColor(R.color.bg_dark); rp.style=Paint.Style.FILL; cv.drawRoundRect(RectF(rL,rT,rR,rB),2f,2f,rp)
        rp.style=Paint.Style.STROKE; rp.color=context.getColor(R.color.chrome_dark); rp.strokeWidth=1f; cv.drawRoundRect(RectF(rL,rT,rR,rB),2f,2f,rp)
        for(i in 0..6){val y=rT+rH*(i.toFloat()/6); cv.drawLine(rL-6f,y,rL,y,tk); cv.drawLine(rR,y,rR+6f,y,tk)}
        val rng=(max-min).toFloat(); val n=((progress-min).toFloat()/rng).coerceIn(0f,1f); val tY=rB-n*rH
        val zN=((0-min).toFloat()/rng).coerceIn(0f,1f); val zY=rB-zN*rH
        pp.color=if(tY<zY) context.getColor(R.color.lcd_amber_bright) else context.getColor(R.color.lcd_amber_dim)
        cv.drawRect(RectF(rL+1f,Math.min(tY,zY),rR-1f,Math.max(tY,zY)),pp)
        zp.color=context.getColor(R.color.lcd_amber_glow); cv.drawLine(rL-8f,zY,rR+8f,zY,zp)
        val tW=w*0.85f; val tL=(w-tW)/2; val tR=tL+tW; val tT=tY-tH/2; val tB=tY+tH/2
        tp.setShadowLayer(if(drag)12f else 4f,0f,0f,if(drag)context.getColor(R.color.cyan_glow) else context.getColor(R.color.cyan_dim))
        tp.shader=LinearGradient(tL,tY,tR,tY,intArrayOf(context.getColor(R.color.chrome_dark),context.getColor(R.color.chrome_light),context.getColor(R.color.chrome_mid),context.getColor(R.color.chrome_dark)),floatArrayOf(0f,0.3f,0.7f,1f),Shader.TileMode.CLAMP)
        tp.style=Paint.Style.FILL; cv.drawRoundRect(RectF(tL,tT,tR,tB),3f,3f,tp); tp.shader=null
        cv.drawRoundRect(RectF(tL,tT,tR,tB),3f,3f,ep); cv.drawLine(tL+4f,tY,tR-4f,tY,lp)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when(e.action){MotionEvent.ACTION_DOWN->{drag=true;parent?.requestDisallowInterceptTouchEvent(true);upd(e.y);return true}
        MotionEvent.ACTION_MOVE->{upd(e.y);return true}
        MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{drag=false;invalidate();return true}}
        return super.onTouchEvent(e)
    }
    private fun upd(y:Float){val h=height.toFloat();if(h<=0) return;val tH=(52*resources.displayMetrics.density).toFloat();val rT=tH/2;val rB=h-tH/2;val rH=rB-rT;if(rH<=0) return
        val n=((rB-y)/rH).coerceIn(0f,1f);val rng=(max-min).toFloat();progress=(min+(n*rng).toInt()).coerceIn(min,max)}
}
