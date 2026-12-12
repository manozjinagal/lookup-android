package com.lookup.app

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable

/**
 * "Liquid glass" look: a see-through tinted fill, a soft white sheen at the top
 * and a thin bright rim. The window behind is blurred by the system (Android 12+);
 * when blur isn't available the fill is made more solid so text stays readable.
 */
object Glass {

    fun isDark(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun dp(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density

    /** The popup window itself. */
    fun panel(ctx: Context, blurred: Boolean): Drawable {
        val dark = isDark(ctx)
        val r = dp(ctx, 30f)
        val fill = when {
            dark && blurred -> intArrayOf(0x8C2A2A33.toInt(), 0x7314141A)
            dark -> intArrayOf(0xF22A2A33.toInt(), 0xF214141A.toInt())
            blurred -> intArrayOf(0x99FFFFFF.toInt(), 0x66F2F4FA)
            else -> intArrayOf(0xF7FFFFFF.toInt(), 0xF2F2F4FA.toInt())
        }
        val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, fill).apply { cornerRadius = r }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (dark) intArrayOf(0x26FFFFFF, 0x08FFFFFF, 0x00FFFFFF)
            else intArrayOf(0x80FFFFFF.toInt(), 0x1AFFFFFF, 0x00FFFFFF)
        ).apply { cornerRadius = r }
        val rim = GradientDrawable().apply {
            cornerRadius = r
            setColor(0)
            setStroke(dp(ctx, 1.2f).toInt().coerceAtLeast(1), if (dark) 0x4DFFFFFF else 0xCCFFFFFF.toInt())
        }
        return LayerDrawable(arrayOf(base, sheen, rim))
    }

    /** A glass card inside the popup, lightly tinted with [tint] (an opaque colour). */
    fun card(ctx: Context, tint: Int, radiusDp: Float = 20f): Drawable {
        val dark = isDark(ctx)
        val r = dp(ctx, radiusDp)
        val rgb = tint and 0x00FFFFFF
        val fill = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf((if (dark) 0x40000000 else 0x38000000) or rgb, (if (dark) 0x26000000 else 0x1F000000) or rgb)
        ).apply { cornerRadius = r }
        val rim = GradientDrawable().apply {
            cornerRadius = r
            setColor(0)
            setStroke(dp(ctx, 1f).toInt().coerceAtLeast(1), if (dark) 0x33FFFFFF else 0x99FFFFFF.toInt())
        }
        return LayerDrawable(arrayOf(fill, rim))
    }

    /** Round or pill-shaped glass button. */
    fun button(ctx: Context, accent: Boolean = false): Drawable {
        val dark = isDark(ctx)
        val r = dp(ctx, 100f)
        val fill = GradientDrawable().apply {
            cornerRadius = r
            setColor(
                when {
                    accent && dark -> 0x598AB4F8
                    accent -> 0x402F6FED
                    dark -> 0x26FFFFFF
                    else -> 0x73FFFFFF
                }
            )
        }
        val rim = GradientDrawable().apply {
            cornerRadius = r
            setColor(0)
            setStroke(dp(ctx, 1f).toInt().coerceAtLeast(1), if (dark) 0x33FFFFFF else 0xB3FFFFFF.toInt())
        }
        return LayerDrawable(arrayOf(fill, rim))
    }

    fun chipFill(ctx: Context): ColorStateList =
        ColorStateList.valueOf(if (isDark(ctx)) 0x26FFFFFF else 0x66FFFFFF)

    fun chipStroke(ctx: Context): ColorStateList =
        ColorStateList.valueOf(if (isDark(ctx)) 0x40FFFFFF else 0xCCFFFFFF.toInt())
}
