package com.mmmikuuu.desklink.util

import android.content.Context
import android.util.TypedValue
import kotlin.math.roundToInt

/**
 * dp 与 px 的**唯一**换算入口（PLAN.md §6.5：单位一律 dp 存储、px 渲染）。
 *
 * 为什么必须集中：
 * - 项目里到处自己乘 [android.util.DisplayMetrics.density]，换机或改密度后各处的取整方式就会不一致，
 *   悬浮窗会出现「存的位置和显示的位置差 1~2px」「旋转后往回跳」这类难查的问题；
 * - 存储一律用 dp（[toDp]），窗口参数一律用 px（[px]），两边都经过这里，取整规则就只有一套。
 *
 * 约定：**别的文件不许再出现 `* density` / `/ density` / `applyDimension` 这类写法**，
 * 一律改成 `Dp.px(...)` 或 `Dp.toDp(...)`。
 */
object Dp {

    /**
     * dp → px（四舍五入）。
     *
     * @param dp 以 dp 为单位的长度，可以是小数
     * @return 以 px 为单位的长度
     */
    fun px(context: Context, dp: Float): Int {
        // TypedValue.applyDimension 内部就是 dp * density，但它是系统实现，取整与缩放都按系统规则来
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        ).roundToInt()
    }

    /**
     * dp → px 的整数重载：调用点写 `Dp.px(ctx, 12)` 比写 `12f` 更不容易写错。
     */
    fun px(context: Context, dp: Int): Int = px(context, dp.toFloat())

    /**
     * px → dp（四舍五入），用于**持久化**：位置、尺寸落盘前都要先转成 dp。
     *
     * 密度非法（<= 0，理论上不会出现）时原样返回，绝不让调用点除零崩溃。
     */
    fun toDp(context: Context, px: Int): Int {
        val density = context.resources.displayMetrics.density
        if (density <= 0f) return px
        return (px / density).roundToInt()
    }
}
