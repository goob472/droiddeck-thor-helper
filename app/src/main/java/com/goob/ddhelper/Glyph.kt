package com.goob.ddhelper

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/** The icons this app uses from Phosphor Icons (Fill), bundled as a font. MIT licence: assets/icons. */
enum class Glyph(private val code: Int) {
    CHECK(0xe184),
    CROSS(0xe4f8),
    WARN(0xe4e2),
    HELP(0xe3e8),
    SHIELD(0xe40c),
    MEMORY(0xe9c4),
    WRENCH(0xe5d4),
    FOLDER(0xe256),
    FOLDER_USER(0xeb46),
    UNLOCK(0xe300),
    CHEVRON(0xe13a),
    OPEN(0xe5de),
    LOG(0xe23a),
    INFO(0xe2ce),
    UNDO(0xe038),
    REFRESH(0xe094),
    TUNE(0xe434),
    GAMEPAD(0xe26e),
    TEXT_SIZE(0xe6ee),
    AUDIO(0xe44a),
    WIFI(0xe4ea),
    POWER(0xe3da),
    NOTE(0xe348),
    SEARCH(0xe30c),
    GEAR(0xe272),
    LIST(0xeadc),
    HISTORY(0xe1a0),
    TIP(0xe2dc),
    CUBE(0xe1da),
    TRASH(0xe4a6),
    ROCKET(0xe3fe),
    LIGHTNING(0xe2de),
    WAIT(0xe2b8),
    PULSE(0xe000),
    KEY(0xe2d6);

    fun drawable(ctx: Context, sizePx: Int): Drawable = GlyphDrawable(String(Character.toChars(code)), font(ctx), sizePx)

    private companion object {
        @Volatile private var font: Typeface? = null
        fun font(ctx: Context): Typeface =
            font ?: Typeface.createFromAsset(ctx.assets, "icons/Phosphor-Fill.ttf").also { font = it }
    }
}

/** One font glyph drawn to fill its bounds, tinted like any other icon. */
private class GlyphDrawable(private val char: String, face: Typeface, private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textAlign = Paint.Align.CENTER; color = -1 }
    private var tint: ColorStateList? = null
    private var fade = 255

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun isStateful() = tint?.isStateful == true
    override fun setTintList(t: ColorStateList?) { tint = t; recolor(); invalidateSelf() }
    override fun onStateChange(state: IntArray): Boolean = recolor()

    private fun recolor(): Boolean {
        val before = paint.color
        paint.color = tint?.let { it.getColorForState(state, it.defaultColor) } ?: -1
        paint.alpha = paint.alpha * fade / 255
        return paint.color != before
    }

    override fun onBoundsChange(bounds: Rect) { paint.textSize = minOf(bounds.width(), bounds.height()).toFloat() }

    override fun draw(canvas: Canvas) {
        val f = paint.fontMetrics
        canvas.drawText(char, bounds.exactCenterX(), bounds.exactCenterY() - (f.ascent + f.descent) / 2, paint)
    }

    override fun setAlpha(alpha: Int) { fade = alpha; recolor(); invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
