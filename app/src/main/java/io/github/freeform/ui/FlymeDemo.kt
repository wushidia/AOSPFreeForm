package io.github.freeform.ui

import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.*

// The reference compositions use a 60 Hz timebase. Drive the timeline from
// display time so fast displays and skipped frames keep the same duration.
@Composable
internal fun FlymeDemo(asset: String, night: Boolean, active: Boolean, modifier: Modifier) {
    val scene = remember(asset, night) { DemoScene(asset, night) }
    val frame = remember(scene) { mutableFloatStateOf(0f) }
    LaunchedEffect(scene, active) {
        if (!active) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            frame.floatValue = ((now - start) * 6e-8 % scene.frames).toFloat()
        }
    }
    Canvas(modifier) { scene.draw(drawContext.canvas.nativeCanvas, size.width, size.height, frame.floatValue) }
}

private class DemoScene(val name: String, val night: Boolean) {
    val frames = when (name) {
        "gesture_open_window" -> if (night) 352 else 353
        "float_window" -> 301
        "close_float_window" -> 451
        "close_normal_window" -> 122
        "float_switch_full_window" -> 158
        "float_switch_normal_window" -> 195
        "float_window_hide" -> 199
        "normal_switch_float_window" -> 194
        "normal_switch_full_window" -> 187
        "normal_window_hide" -> 413
        "swipe_up_open_float_window" -> 209
        else -> error(name)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val shell = if (night) 0xff434348.toInt() else 0xffdbdbdf.toInt()
    private val paper = if (night) 0xff242426.toInt() else 0xfffafafb.toInt()
    private val tile = if (night) shell else 0xffe1e1e5.toInt()
    private val blue = 0xff206cff.toInt()
    private val vivid = name in setOf("swipe_up_open_float_window", "gesture_open_window", "float_window_hide", "normal_window_hide")
    private val gradient = LinearGradient(0f, 0f, 0f, 1f,
        (if (vivid) 0xff3068e8 else 0xff4275e9).toInt(),
        (if (!vivid) 0xffbdd0f8 else if (night) 0xffcdd6df else 0xffeaf0fc).toInt(), Shader.TileMode.CLAMP)
    private val transform = Matrix()
    private val clip = Path().apply { addRoundRect(12f,12f,348f,740f,48f,48f,Path.Direction.CW) }
    private var f = 0f
    private fun ease(a: Int, b: Int, time: Float = f): Float {
        val t = ((time - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
    private fun pulse(a: Int, b: Int, fade: Int = 9, time: Float = f) =
        ease(a,a+fade,time) * (1-ease(b-fade,b,time))
    private fun Canvas.rect(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int, opacity: Float = 1f) {
        paint.color = color
        paint.alpha = (255 * opacity).roundToInt()
        drawRoundRect(x,y,x+w,y+h,r,r,paint)
    }
    private fun Canvas.touch(x: Float, y: Float, alpha: Float, radius: Float = 23f) {
        if (alpha <= 0f) return
        paint.color = if (night) 0xff1962da.toInt() else blue
        paint.alpha = (32*alpha).toInt()
        drawCircle(x,y,radius*1.42f,paint)
        paint.alpha = (213*alpha).toInt()
        drawCircle(x,y,radius,paint)
    }
    // Window geometry in a 360 x 752 design space, anchored by centre.
    private fun Canvas.card(cx: Float, cy: Float, w: Float, h: Float, bar: Float = 0f, alpha: Float = 1f) {
        if (alpha <= 0f) return
        val x = cx - w/2; val y = cy - h/2
        transform.setScale(1f,h); transform.postTranslate(0f,y)
        gradient.setLocalMatrix(transform)
        paint.shader = gradient
        val r = w * .082f
        rect(x,y,w,h,r,Color.WHITE,alpha)
        paint.shader = null
        val ink = if (vivid && !night) 0xffdce7ff.toInt() else Color.WHITE
        val opacity = alpha * (if (vivid && !night) 1f else .65f)
        val header = y + w * .12f
        rect(x+w*.09f,header,w*.82f,w*.32f,w*.045f,ink,opacity)
        rect(x+w*.09f,header+w*.41f,w*.82f,w*.055f,w*.028f,ink,opacity)
        rect(x+w*.09f,header+w*.54f,w*.55f,w*.055f,w*.028f,ink,opacity)
        if (bar > 0f) rect(cx-w*.17f,cy+h/2+10f,w*.34f,4f,2f,blue,bar*alpha*.65f)
    }
    private fun Canvas.lightToPin(t: Float) = card(180+84*t,366-220*t,268-156*t,430-248*t,1-t)
    private fun Canvas.expand(t: Float, mini: Boolean) {
        val w = if (mini) 112f else 268f
        val h = if (mini) 182f else 430f
        card(180+if (mini) 84*(1-t) else 0f,376-(if (mini) 230 else 10)*(1-t),
            w+(336-w)*t,h+(728-h)*t,if (mini) 0f else 1-t)
    }
    private fun Canvas.handle(y: Float, a: Float) {
        rect(330f,y-40,32f,80f,10f,blue,a*.13f)
        rect(338f,y-24,4f,48f,2f,blue,a)
    }
    private fun Canvas.wheel() {
        val second = f >= 191
        val t = f - if (second) 162 else 0
        val dir = if (second) -1 else 1
        val start = if (second) 348f else 12f
        val enter = ease(40,62,time = t) * (1-ease(115,130,time = t))
        val angle = (25+56*ease(56,114,time = t))*PI/180
        for (i in 0..4) {
            val theta = (14+16*i)*PI/180
            val radius = 220f*enter
            val x = start + dir*radius*sin(theta).toFloat()
            val y = 740-radius*cos(theta).toFloat()
            val r = 21f*enter
            rect(x-r,y-r,2*r,2*r,r,blue,enter)
        }
        val open = ease(119,143,time = t)
        val alpha = open * (if (second) 1f else 1-ease(179,191,time = t))
        card(180f,366f,240+28*open,385+45*open,1f,alpha)
        val reach = 220*ease(35,60,time = t)
        touch(start+dir*reach*sin(angle).toFloat(),740-reach*cos(angle).toFloat(),pulse(34,130,time = t))
        touch(180-dir*87f,632f,pulse(141,191,time = t))
    }
    private fun Canvas.desktop() {
        val open = ease(187,213)
        val a = 1-open
        for (i in 0..3) {
            val x = 40+i*76f
            if (i<2) rect(40+i*152f,245f,126f,126f,12f,tile,a)
            for (j in 0..2) rect(x,415+j*94f,50f,50f,11f,tile,a)
            rect(x,650f,50f,50f,11f,if (i==2) blue else tile,a)
            for (j in 0..1) rect(x+4,475+j*63f,42f,42f,21f,tile,open)
        }
        rect(48f,340f,264f,64f,12f,tile,open)
        paint.textSize = 78f; paint.color = if (night) Color.GRAY else Color.LTGRAY
        paint.alpha = (255*open).toInt(); drawText("Flyme",180f,289f,paint)
        val t = ease(57,93); val p = ease(87,125)
        card(180+84*p,366-220*p,268-156*t,430-248*t,1-t)
        touch(180f,594-135*t,pulse(51,94))
        touch(218f,675f,pulse(173,195))
    }
    private fun Canvas.animate() {
        when (name) {
            "gesture_open_window" -> wheel()
            "float_window" -> desktop()
            "normal_switch_float_window" -> {
                val t = ease(59,96); val p = ease(84,127)
                card(180+84*p,366-220*p,268-156*t,430-248*t,1-t)
                touch(180f,594-143*t,pulse(50,96))
            }
            "normal_switch_full_window" -> {
                val t = ease(59,121); expand(t,false)
                touch(180f,594+85*ease(61,94),pulse(52,99))
            }
            "swipe_up_open_float_window" -> {
                val t = ease(60,90); val p = ease(123,160)
                card(180+84*p,376-142*t-88*p,336-224*t,728-546*t)
                touch(180f,730-407*t,pulse(40,129))
            }
            "float_switch_normal_window" -> {
                lightToPin(1-ease(70,108));touch(268f,156f,pulse(51,89))
            }
            "float_switch_full_window" -> {
                expand(ease(62,96),true);touch(268f,192f,pulse(20,46)+pulse(46,73))
            }
            "close_normal_window" -> {
                val t = ease(60,80);card(180f,366f,268-42*t,430-67*t,1f,1-t)
                touch(230f,662f,pulse(37,80))
            }
            "close_float_window" -> {
                val up = f < 210
                val y = if (up) 146-124*ease(76,113)-141*ease(152,172)
                    else 146+575*ease(290,334)+148*ease(372,388)
                card(264f,y,112f,182f,alpha=if (up) ease(0,13) else ease(222,238))
                touch(264f,y+if (up) 84 else -88,if (up) pulse(65,158) else pulse(266,381))
            }
            "float_window_hide" -> {
                val t = ease(74,97)
                card(264+164*t,146f,112f,182f);handle(146f,ease(93,112))
                touch(211+129*ease(48,84),154f,pulse(44,89))
            }
            "normal_window_hide" -> {
                val second = f >= 210
                val t = if (second) ease(287,310) else ease(85,108)
                val w = if (second) 213f else 268f
                card(180+336*t,366f,w,w*1.605f,1f,if (second) ease(221,247) else 1f)
                val y = if (second) 195f else 582f
                handle(y,if (second) pulse(305,412,18) else pulse(103,200,18))
                val p = if (second) ease(262,305) else ease(63,105)
                touch(143+196*p,y,if (second) pulse(258,311) else pulse(59,108))
            }
        }
    }
    fun draw(canvas: Canvas, width: Float, height: Float, frame: Float) {
        f = frame
        val scale = min(width/360,height/752)
        canvas.save()
        canvas.translate((width-360*scale)/2,(height-752*scale)/2)
        canvas.scale(scale,scale)
        canvas.rect(0f,0f,360f,752f,60f,shell)
        canvas.clipPath(clip)
        canvas.drawColor(paper)
        canvas.animate()
        canvas.restore()
    }
}
