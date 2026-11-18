package com.mmmikuuu.desklink.overlay

import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.OverlayGeometry
import com.mmmikuuu.desklink.data.OverlayInstance

/**
 * 侧边小条的几何计算与「位置存取」。
 *
 * 这里全是纯整数运算，**不碰任何 Android API**，所以可以直接用 JVM 单测覆盖
 * （见 SidebarGeometryTest）：越界钳制、居中、横竖屏各存一份这些最容易出错的地方都有测试兜着。
 *
 * 坐标约定（与 WindowManager 用 FLAG_LAYOUT_IN_SCREEN 之后的坐标系一致）：
 * - x/y 都是 **相对屏幕左上角的绝对像素**，y 向下为正；
 * - 合法范围是「安全区」（扣除状态栏、导航栏、刘海），见 [clampY]；
 * - 持久化时 y 用 dp 存，横竖屏各一份（任务书 §6 的 OverlayInstance.portrait / landscape）。
 */
object SidebarGeometry {

    /**
     * 侧边小条在 [AppSettings.overlays] 里的实例 id。
     *
     * 只借用 §6 已有的 OverlayInstance 存位置，**不新增任何顶层字段**（本任务硬性要求 6）。
     */
    const val INSTANCE_ID: String = "sidebar"

    /**
     * 把 y 钳制到合法区间。
     *
     * @param requestedY 期望的 y（px，相对屏幕顶部）
     * @param minY 安全区顶部（不小于状态栏高度）
     * @param maxY 安全区底部减去小条高度（不会压到导航栏）
     * @return 钳制后的 y；maxY 比 minY 还小（安全区比小条还矮）时返回 minY，绝不越界
     */
    fun clampY(requestedY: Int, minY: Int, maxY: Int): Int {
        val upper = maxY.coerceAtLeast(minY)
        return requestedY.coerceIn(minY, upper)
    }

    /**
     * 计算安全区能接受的**最大** y。
     *
     * @param safeTop 安全区顶部（px）
     * @param safeBottom 安全区底部（px）
     * @param stripHeight 小条高度（px）
     * @return 最大 y；安全区装不下小条时退回 safeTop
     */
    fun maxY(safeTop: Int, safeBottom: Int, stripHeight: Int): Int {
        return (safeBottom - stripHeight).coerceAtLeast(safeTop)
    }

    /**
     * 垂直居中：小条第一次出现时（还没有保存过位置）用这个值。
     */
    fun centeredY(safeTop: Int, maxY: Int): Int {
        val span = (maxY - safeTop).coerceAtLeast(0)
        return safeTop + span / 2
    }

    /**
     * 把「某个方向读到的保存值（px）」解成最终窗口 y（任务 90B）。
     *
     * 规则与界面口径完全一致，抽成纯函数后可以直接单测：
     * - [storedYPx] 为 null（没保存过 / y=0）→ 垂直居中；
     * - 有保存值但超出当前方向安全区 → 钳回边界。
     *
     * 注意：调用方必须自己按**当前方向**取保存值（[readStoredYDp] + Dp.px），
     * 不允许把竖屏的 y 直接拿来横屏用（那正是「旋转后跑到中间」的根因之一）。
     *
     * @param storedYPx 当前方向保存的 y（px）；null 表示这个方向从没拖过
     * @param safeTop 当前方向安全区顶部（px）
     * @param safeBottom 当前方向安全区底部（px）
     * @param stripHeight 小条高度（px）
     */
    fun resolveY(storedYPx: Int?, safeTop: Int, safeBottom: Int, stripHeight: Int): Int {
        val max = maxY(safeTop, safeBottom, stripHeight)
        val requested = storedYPx ?: centeredY(safeTop, max)
        return clampY(requested, safeTop, max)
    }

    /**
     * 判断「安全区变化后是否需要把 y 写回当前方向」。
     *
     * - 从没拖过（[storedDp] 为 null）：返回 null，保持「未保存」语义，下次仍按新安全区居中；
     * - 有保存值且没被钳制改变：返回 null，不写盘（系统栏显隐不该反复写 DataStore）；
     * - 有保存值且被钳制改变：返回要写回的 dp。
     */
    fun writeBackYDp(storedDp: Int?, resolvedDp: Int): Int? {
        if (storedDp == null) return null
        return if (storedDp != resolvedDp) resolvedDp else null
    }

    /**
     * 贴右边缘的 x：小条右边与安全区右边对齐。
     */
    fun rightEdgeX(safeRight: Int, stripWidth: Int): Int {
        return (safeRight - stripWidth).coerceAtLeast(0)
    }

    /**
     * 读某个方向已保存的 y（dp）。
     *
     * 「没保存过」有两种等价形态，都返回 null（调用方据此使用居中值）：
     * 1. overlays 里还没有 sidebar 实例；
     * 2. 该方向的 y 还是默认值 0 —— 真机上安全区顶部一定大于 0（状态栏至少 24dp），
     *    所以 0 不可能是「用户拖出来的位置」，只能是从未在本方向拖过。
     *    不这样处理的话，用户在竖屏拖一次后，横屏第一次出现会贴在屏幕最上面（而不是居中）。
     *
     * @return 从没保存过返回 null，否则返回 §6 里存的 dp 值
     */
    fun readStoredYDp(settings: AppSettings, portrait: Boolean): Int? {
        val instance = settings.overlays.firstOrNull { it.id == INSTANCE_ID } ?: return null
        val y = geometryOf(instance, portrait).y
        return if (y > 0) y else null
    }

    /**
     * 写某个方向的 y（dp），返回**新的** [AppSettings]（不修改传入对象）。
     *
     * 只改 OverlayInstance.portrait / landscape 里的 y：
     * - 其它字段（x/width/height、style、locked）原样保留；
     * - 另一个方向的值原样保留（横竖屏各存一份，互不覆盖）；
     * - 列表里没有侧边小条实例时，追加一个，不动别的实例。
     */
    fun withStoredYDp(settings: AppSettings, portrait: Boolean, yDp: Int): AppSettings {
        val existing = settings.overlays.firstOrNull { it.id == INSTANCE_ID }
        val base = existing ?: OverlayInstance(id = INSTANCE_ID)
        val updatedGeometry = geometryOf(base, portrait).copy(y = yDp)
        val updatedInstance = if (portrait) {
            base.copy(portrait = updatedGeometry)
        } else {
            base.copy(landscape = updatedGeometry)
        }

        val overlays = settings.overlays.map { instance ->
            if (instance.id == INSTANCE_ID) updatedInstance else instance
        }
        val merged = if (overlays.any { it.id == INSTANCE_ID }) overlays else overlays + updatedInstance
        return settings.copy(overlays = merged)
    }

    /** 取某个方向对应的几何（未保存过时是默认值，不会返回 null）。 */
    private fun geometryOf(instance: OverlayInstance, portrait: Boolean): OverlayGeometry {
        return if (portrait) instance.portrait else instance.landscape
    }
}
