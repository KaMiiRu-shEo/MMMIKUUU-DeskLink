package com.mmmikuuu.desklink.core

import com.mmmikuuu.desklink.data.OverlayGeometry
import com.mmmikuuu.desklink.data.OverlayInstance
import com.mmmikuuu.desklink.overlay.AlignGuide
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.BoxDp
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.SafeAreaDp

/**
 * 悬浮窗几何的按方向存取（任务书 §9.3、§20.3，任务 14 的骨架）。
 *
 * 数据放在哪里：**沿用 OverlayInstance 里已有的 portrait / landscape**，
 * 不新建第二套存储。原因见台账第 42E 条：侧边小条（任务 09）已经把这套结构
 * 写进 AppSettings.overlays，性能悬浮窗只是同一个列表里的另一个 id。
 *
 * 三条约定：
 * 1. 坐标与尺寸全部是 **dp**，窗口渲染前再用 OverlayGeometryHelper 换成 px；
 * 2. 横竖屏各存一份，互不覆盖；旋转时读目标方向的那一份，不拿竖屏的坐标硬套；
 * 3. locked = true 时**短路**：不计算吸附、不返回参考线、写入直接不生效。
 *    「不显示参考线」是任务书 §9.3 的硬要求，所以锁定判断必须放在计算之前。
 *
 * 本类不持有 Context、不创建窗口、不读 DataStore，可以在 JVM 单测里完整跑。
 */
// 预留：默认关闭，启用见 README
object GeometryStore {

    /**
     * 读某个方向保存的几何。
     *
     * 注意：locked 时仍然返回存储值 —— 窗口还要按它渲染，只是不许再拖。
     * 锁定只影响「能不能改 / 要不要算吸附」，不影响「画在哪里」。
     */
    fun read(instance: OverlayInstance, portrait: Boolean): OverlayGeometry {
        return if (portrait) instance.portrait else instance.landscape
    }

    /**
     * 写某个方向的几何。
     *
     * locked = true 时直接原样返回，连 copy 都不做（短路，零分配）。
     *
     * @return 新的 [OverlayInstance]；原对象不会被就地修改
     */
    fun write(
        instance: OverlayInstance,
        portrait: Boolean,
        geometry: OverlayGeometry
    ): OverlayInstance {
        if (instance.locked) return instance
        return if (portrait) {
            instance.copy(portrait = geometry)
        } else {
            instance.copy(landscape = geometry)
        }
    }

    /** 当前实例是否允许编辑（locked = false 才允许）。 */
    fun canEdit(instance: OverlayInstance): Boolean = !instance.locked

    /**
     * 边界钳制：委托给 OverlayGeometryHelper，保证「最小 80×48dp、最大安全区」只有一份实现。
     */
    fun clamp(proposed: BoxDp, safe: SafeAreaDp): BoxDp =
        OverlayGeometryHelper.clampDp(proposed, safe)

    /**
     * 把某个方向保存的几何还原成「已经钳进安全区」的矩形。
     *
     * 旋转后安全区会变（状态栏 / 导航栏方向变了），旧坐标可能越界，
     * 所以读出来之后必须再过一次钳制。
     */
    fun boxOf(instance: OverlayInstance, portrait: Boolean, safe: SafeAreaDp): BoxDp {
        val geometry = read(instance, portrait)
        return OverlayGeometryHelper.clampDp(
            BoxDp(
                x = geometry.x,
                y = geometry.y,
                width = geometry.width,
                height = geometry.height
            ),
            safe
        )
    }

    /**
     * 计算一次拖动吸附。
     *
     * locked = true 时返回 null：既不计算候选点，也不生成参考线。
     * 调用方看到 null 就不要进入吸附/参考线绘制流程。
     *
     * @param proposed 手指当前的提议位置（dp）
     * @param safe 当前方向的安全区（dp）
     * @param gridSizeDp 网格间距（来自 settings.gridSizeDp）
     */
    fun snap(
        instance: OverlayInstance,
        portrait: Boolean,
        safe: SafeAreaDp,
        proposed: BoxDp,
        gridSizeDp: Int
    ): AlignGuide.Snap? {
        if (instance.locked) return null
        // portrait 目前不参与吸附计算，但保留在签名里：以后若「横竖屏不同阈值」只需改这里
        return AlignGuide.snap(proposed, safe, gridSizeDp)
    }

    /**
     * 旋转换算：读目标方向保存的几何，并钳进目标方向的安全区。
     *
     * 不把竖屏的 x/y 直接搬到横屏 —— 屏幕比例变了，那样做十有八九会越界。
     */
    fun rotate(instance: OverlayInstance, toPortrait: Boolean, safe: SafeAreaDp): BoxDp {
        return boxOf(instance, toPortrait, safe)
    }

    /** 把吸附结果写回 OverlayGeometry（仍为 dp，落盘交给 SettingsStore）。 */
    fun toGeometry(box: BoxDp): OverlayGeometry = OverlayGeometry(
        x = box.x,
        y = box.y,
        width = box.width,
        height = box.height
    )

    /** 把吸附结果直接写进指定方向的实例；locked 时原样返回。 */
    fun applySnap(
        instance: OverlayInstance,
        portrait: Boolean,
        snap: AlignGuide.Snap
    ): OverlayInstance = write(instance, portrait, toGeometry(snap.box))

    /** 把像素矩形换成 dp 矩形（渲染层反推存储值用）。 */
    fun fromPx(x: Int, y: Int, width: Int, height: Int, density: Float): BoxDp = BoxDp(
        x = OverlayGeometryHelper.pxToDp(x, density),
        y = OverlayGeometryHelper.pxToDp(y, density),
        width = OverlayGeometryHelper.pxToDp(width, density),
        height = OverlayGeometryHelper.pxToDp(height, density)
    )
}
