package com.example.omnilive.avatar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Art-space controls calibrated to companion.png, a square 1254 px portrait. */
internal class PortraitRig(private val portrait: Bitmap) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val skin = RadialGradient(635f, 737f, 64f, intArrayOf(0xfffde7de.toInt(), 0xfffde7de.toInt(), 0x00fde7de),
        floatArrayOf(0f, .69f, 1f), Shader.TileMode.CLAMP)
    private val cheek = RadialGradient(0f, 0f, 72f, 0x72ff8085, 0x00ff8085, Shader.TileMode.CLAMP)

    // Attach the skull at the neck and shoulders at the base of the torso. Keep the
    // centre of the face rigid. Longer outer locks follow the head with a delay.
    private class Joint(val x: Float, val y: Float) {
        val head = smooth((1050f - y) / 240f)
        val shoulder = smooth((1254f - y) / 340f)
        val hair = smooth((abs(x - 635f) - 275f) / 205f) * smooth((y - 290f) / 620f)
        val jaw = smooth(1 - abs(x - 635f) / 158f) * smooth(1 - abs(y - 839f) / 126f)
        private val eyeX = if (x < 632f) x - 503f else x - 760f
        val side = if (x < 632f) -1f else 1f
        private val eye = smooth((110f - abs(eyeX)) / 42f)
        val brow = eye * smooth((47f - abs(y - 474f)) / 36f)
        val inner = -side * eyeX / 76f
        val pupil = smooth((65f - abs(eyeX)) / 30f) * smooth((45f - abs(y - 560f)) / 28f)
    }

    private val joints = Array((GRID + 1) * (GRID + 1)) { i ->
        Joint((i % (GRID + 1)) * STEP, (i / (GRID + 1)) * STEP)
    }
    private val vertices = FloatArray(joints.size * 2)
    private var opening = 0f
    private var smile = .45f
    private var lift = 0f
    private var tilt = 0f
    private var focus = 0f
    private var think = 0f
    private var joy = 0f
    private var amused = 0f
    private var lastTime = -1f
    private var nextBlink = 2.2f
    private var blinkNumber = 0

    fun draw(canvas: Canvas, time: Float, expression: Expression, energy: Float?,
             attention: Float, thinking: Boolean, still: Boolean) {
        val dt = if (lastTime < 0f) .1f else (time - lastTime).coerceIn(.001f, .1f)
        lastTime = time
        val ease = (dt * 8).coerceAtMost(1f)
        val target = energy ?: 0f
        opening = if (energy == null) 0f else opening + (target - opening) *
            (dt * if (target > opening) 24f else 15f).coerceAtMost(1f)
        focus += (attention - focus) * ease
        think += ((if (thinking) 1f else 0f) - think) * ease
        smile += (expression.smile - smile) * ease
        lift += (expression.lift - lift) * ease
        tilt += (expression.tilt - tilt) * ease
        val laugh = expression == Expression.AMUSED || expression == Expression.DELIGHTED
        joy += ((if (laugh) 1f else 0f) - joy) * ease
        amused += ((if (expression == Expression.AMUSED) 1f else 0f) - amused) * ease
        val motion = if (still) 0f else 1f
        val t = time * motion
        val breath = sin(t * 1.66f)
        val beat = if (energy != null) sin(t * 5.2f) * 3.2f * motion else 0f
        val nod = focus * (6f + 11f * sin(t * 4.4f)) + beat
        val rise = (breath * 7f + nod - joy * 8f - think * 14f) * motion
        val shift = (sin(t * .83f) * 9f + think * 15f) * motion
        val rotation = (tilt + sin(t * 1.2f) * 1.45f + think * 4f + focus * 2f) * motion
        val radians = rotation * .017453293f
        val c = cos(radians)
        val s = sin(radians)
        val swing = (sin(t * 1.71f - .7f) * 13f + tilt * 2.2f) * motion
        val glance = (sin(t * 1.51f) * 2f + think * 10f) * motion
        if (t > nextBlink + .22f) {
            blinkNumber++
            nextBlink = t + if (blinkNumber % 6 == 3) .17f else 3.3f + sin(blinkNumber * 4.7f) * 1.3f
        }
        val blink = smooth(1f - abs(t - nextBlink - .11f) / .11f)
        val close = maxOf(blink, amused, joy * .16f)
        val browTilt = if (expression == Expression.CURIOUS) 7f else 0f
        for (i in joints.indices) {
            val j = joints[i]
            val x = j.x + j.pupil * glance
            val y = j.y + j.jaw * opening * 10f -
                j.pupil * think * 6f * (1f - close) -
                j.brow * (lift * 16f + j.side * browTilt - minOf(0f, lift) * j.inner * 23f)
            val dx = (x - 635f) * (c - 1) - (y - 866f) * s
            val dy = (x - 635f) * s + (y - 866f) * (c - 1)
            vertices[2 * i] = x + j.head * (dx + shift) + j.hair * swing
            vertices[2 * i + 1] = y + j.head * (dy + rise) + (1f - j.head) * j.shoulder * breath * 9f
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawBitmapMesh(portrait, GRID, GRID, vertices, 0, null, 0, paint)
        canvas.save()
        canvas.translate(shift, rise)
        canvas.rotate(rotation, 635f, 866f)
        if (close > .03f) drawLids(canvas, close)
        if (smile > .1f) {
            paint.style = Paint.Style.FILL
            paint.shader = cheek
            paint.alpha = (smile * 190).toInt()
            for (x in EYES) {
                canvas.save()
                canvas.translate(x, 629f)
                canvas.scale(.95f, .5f)
                canvas.drawCircle(0f, 0f, 72f, paint)
                canvas.restore()
            }
            paint.shader = null
        }
        drawMouth(canvas)
        canvas.restore()
    }

    // The two moving lids cover the iris without distorting it. Coordinates are
    // mirrored at the bridge of the nose. The lash curves up during a laugh.
    private fun drawLids(canvas: Canvas, close: Float) {
        val shut = 597f - joy * 62f
        val upper = 482f + (shut - 482f) * close
        val lower = 648f + (shut - 648f) * close
        val corner = 542f + close * 19f
        val alpha = (smooth(close * 5f) * 255).toInt()
        for (side in 0..1) {
            canvas.save()
            if (side == 1) canvas.scale(-1f, 1f, 630f, 0f)
            path.rewind()
            path.moveTo(415f, corner)
            path.quadTo(491f, upper, 578f, 565f)
            path.cubicTo(532f, 485f, 466f, 494f, 413f, 532f)
            path.close()
            path.moveTo(415f, corner)
            path.quadTo(491f, lower, 578f, 565f)
            path.cubicTo(558f, 630f, 463f, 621f, 415f, 549f)
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = 0xfffde5dc.toInt()
            paint.alpha = alpha
            canvas.drawPath(path, paint)
            // Taper at the inner corner, leaving the outside lash heavier.
            path.rewind()
            path.moveTo(399f, corner - 5f)
            path.lineTo(421f, corner - 7f)
            path.quadTo(491f, upper - 10f, 578f, 565f)
            path.quadTo(491f, upper + 8f, 415f, corner + 5f)
            path.close()
            paint.color = 0xff4a1e27.toInt()
            paint.alpha = alpha
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }

    private fun drawMouth(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = skin
        canvas.drawCircle(635f, 737f, 65f, paint)
        paint.shader = null
        val half = 29f + smile * 13f + opening * 8f
        val corner = 737f - smile * 10f
        val high = 737f + smile * 10f - opening * 19f
        val low = high + opening * 82f
        path.rewind()
        path.moveTo(635f - half, corner)
        path.quadTo(635f, high, 635f + half, corner)
        if (opening > .055f) {
            path.quadTo(635f, low, 635f - half, corner)
            path.close()
            paint.color = 0xff873744.toInt()
            canvas.drawPath(path, paint)
            canvas.save()
            canvas.clipPath(path)
            paint.color = 0xffef9290.toInt()
            val bottom = (corner + low) / 2f
            canvas.drawOval(601f, bottom - 15f * opening, 670f, bottom + 20f, paint)
            if (opening > .32f) {
                paint.color = 0xfffff6ef.toInt()
                canvas.drawOval(589f, 704f, 681f, (corner + high) * .5f + 7f, paint)
            }
            canvas.restore()
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.7f
        paint.color = 0xff713336.toInt()
        canvas.drawPath(path, paint)
    }

    companion object {
        private const val GRID = 76
        private const val STEP = 1254f / GRID
        private val EYES = floatArrayOf(503f, 760f)
        private fun smooth(value: Float): Float {
            val x = value.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }
    }
}
