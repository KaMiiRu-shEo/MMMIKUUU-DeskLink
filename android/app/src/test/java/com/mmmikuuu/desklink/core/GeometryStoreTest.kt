package com.mmmikuuu.desklink.core

import com.mmmikuuu.desklink.data.OverlayGeometry
import com.mmmikuuu.desklink.data.OverlayInstance
import com.mmmikuuu.desklink.overlay.AlignGuide
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.BoxDp
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.SafeAreaDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GeometryStore / AlignGuide / OverlayGeometryHelper 的 8 个 JVM 单测。
 *
 * 这些类全部是纯整数运算，不碰 Context、不建窗口，所以不需要真机。
 * 8 个用例对应任务 14 的验收清单：
 * 四边吸附、中心线吸附、网格吸附、越界钳制、最小尺寸、旋转换算、locked 短路、dp/px 往返。
 *
 * 安全区统一用「竖屏」：left=0、top=100、right=1000、bottom=1900（单位 dp），
 * 这样顶部 100dp 相当于状态栏，底部到 1900dp 相当于导航栏之上。
 */
class GeometryStoreTest {

    /** 测试用安全区：宽 1000dp、高 1800dp，中心线在 (500, 1000)。 */
    private val safe = SafeAreaDp(left = 0, top = 100, right = 1000, bottom = 1900)

    /** 一个可编辑的性能悬浮窗实例（id 固定用以后要接的 perf）。 */
    private fun instance(): OverlayInstance = OverlayInstance(
        id = "perf",
        portrait = OverlayGeometry(x = 100, y = 200, width = 300, height = 200),
        landscape = OverlayGeometry(x = 50, y = 150, width = 400, height = 250)
    )

    /**
     * 用例 1：四边吸附。
     *
     * 分别把窗口放到安全区四条边附近（距离 3~5dp），
     * 期望吸附到 0 / 100 / 1000 / 1900 对应的边，并返回边参考线。
     */
    @Test
    fun snapToFourSafeEdges() {
        // 左上角：x=4 → 左边 0；y=104 → 上边 100
        val topLeft = GeometryStore.snap(
            instance = instance(),
            portrait = true,
            safe = safe,
            proposed = BoxDp(x = 4, y = 104, width = 200, height = 100),
            gridSizeDp = 24
        )
        assertNotNull(topLeft)
        assertEquals(0, topLeft!!.box.x)
        assertEquals(100, topLeft.box.y)
        assertTrue(
            topLeft.lines.any { it.axis == AlignGuide.Axis.VERTICAL && it.positionDp == 0 }
        )
        assertTrue(
            topLeft.lines.any { it.axis == AlignGuide.Axis.HORIZONTAL && it.positionDp == 100 }
        )

        // 右下角：x=797 → 右边 1000（窗口宽 200，落点 800）；y=1797 → 下边 1900（落点 1800）
        val bottomRight = GeometryStore.snap(
            instance = instance(),
            portrait = true,
            safe = safe,
            proposed = BoxDp(x = 797, y = 1797, width = 200, height = 100),
            gridSizeDp = 24
        )
        assertNotNull(bottomRight)
        assertEquals(800, bottomRight!!.box.x)
        assertEquals(1800, bottomRight.box.y)
        assertTrue(
            bottomRight.lines.any { it.axis == AlignGuide.Axis.VERTICAL && it.positionDp == 1000 }
        )
        assertTrue(
            bottomRight.lines.any { it.axis == AlignGuide.Axis.HORIZONTAL && it.positionDp == 1900 }
        )
    }

    /**
     * 用例 2：中心线吸附。
     *
     * 窗口中心离中心线 4dp，应该吸到中心线，并返回 CENTER 类型的参考线。
     */
    @Test
    fun snapToCenterLines() {
        val snap = GeometryStore.snap(
            instance = instance(),
            portrait = true,
            safe = safe,
            proposed = BoxDp(x = 396, y = 946, width = 200, height = 100),
            gridSizeDp = 24
        )
        assertNotNull(snap)
        // 窗口中心 (496, 996) → 吸附到 (500, 1000)，窗口左上角变成 (400, 950)
        assertEquals(400, snap!!.box.x)
        assertEquals(950, snap.box.y)

        val vertical = snap.lines.firstOrNull { it.axis == AlignGuide.Axis.VERTICAL }
        val horizontal = snap.lines.firstOrNull { it.axis == AlignGuide.Axis.HORIZONTAL }
        assertNotNull(vertical)
        assertNotNull(horizontal)
        assertEquals(AlignGuide.Kind.CENTER, vertical!!.kind)
        assertEquals(500, vertical.positionDp)
        assertEquals(AlignGuide.Kind.CENTER, horizontal!!.kind)
        assertEquals(1000, horizontal.positionDp)
    }

    /**
     * 用例 3：网格吸附。
     *
     * 网格 20dp；窗口左上角放在 43 / 123，离最近的网格线 40 / 120 各 3dp。
     * 期望吸到网格，而不是中心线，并返回 GRID 类型的参考线。
     */
    @Test
    fun snapToGrid() {
        val snap = GeometryStore.snap(
            instance = instance(),
            portrait = true,
            safe = safe,
            proposed = BoxDp(x = 43, y = 123, width = 100, height = 100),
            gridSizeDp = 20
        )
        assertNotNull(snap)
        assertEquals(40, snap!!.box.x)
        assertEquals(120, snap.box.y)

        assertTrue(
            snap.lines.any {
                it.axis == AlignGuide.Axis.VERTICAL &&
                    it.positionDp == 40 &&
                    it.kind == AlignGuide.Kind.GRID
            }
        )
        assertTrue(
            snap.lines.any {
                it.axis == AlignGuide.Axis.HORIZONTAL &&
                    it.positionDp == 120 &&
                    it.kind == AlignGuide.Kind.GRID
            }
        )
    }

    /**
     * 用例 4：越界钳制。
     *
     * 左上越界 → 压回 (left, top)；右下越界 → 压回右下角；
     * 尺寸超过安全区 → 缩到安全区大小。
     */
    @Test
    fun clampKeepsBoxInsideSafeArea() {
        val tooFarLeftTop = GeometryStore.clamp(
            BoxDp(x = -500, y = -500, width = 200, height = 100),
            safe
        )
        assertEquals(0, tooFarLeftTop.x)
        assertEquals(100, tooFarLeftTop.y)

        val tooFarRightBottom = GeometryStore.clamp(
            BoxDp(x = 5000, y = 5000, width = 200, height = 100),
            safe
        )
        assertEquals(800, tooFarRightBottom.x)
        assertEquals(1800, tooFarRightBottom.y)

        val tooBig = GeometryStore.clamp(
            BoxDp(x = 10, y = 110, width = 5000, height = 5000),
            safe
        )
        assertEquals(1000, tooBig.width)
        assertEquals(1800, tooBig.height)
        assertEquals(0, tooBig.x)
        assertEquals(100, tooBig.y)
    }

    /**
     * 用例 5：最小尺寸。
     *
     * 小于 80×48dp 的提议尺寸必须被抬到最小尺寸；
     * 正好等于最小尺寸时保持不变。
     */
    @Test
    fun clampEnforcesMinimumSize() {
        val tiny = GeometryStore.clamp(
            BoxDp(x = 10, y = 110, width = 10, height = 10),
            safe
        )
        assertEquals(80, tiny.width)
        assertEquals(48, tiny.height)
        assertEquals(10, tiny.x)
        assertEquals(110, tiny.y)

        val exact = GeometryStore.clamp(
            BoxDp(x = 50, y = 150, width = 80, height = 48),
            safe
        )
        assertEquals(80, exact.width)
        assertEquals(48, exact.height)
    }

    /**
     * 用例 6：旋转换算。
     *
     * 横竖屏各存一份，旋转时读目标方向的那一份；
     * 目标方向的旧坐标如果在新安全区里越界，会被钳回来。
     */
    @Test
    fun rotationReadsEachOrientationAndClamps() {
        val original = instance()

        // 竖屏 → 横屏：读 landscape，不能被 portrait 的 100/200 覆盖
        val toLandscape = GeometryStore.rotate(original, toPortrait = false, safe = safe)
        assertEquals(50, toLandscape.x)
        assertEquals(150, toLandscape.y)
        assertEquals(400, toLandscape.width)
        assertEquals(250, toLandscape.height)

        // 横屏 → 竖屏：读 portrait
        val toPortrait = GeometryStore.rotate(original, toPortrait = true, safe = safe)
        assertEquals(100, toPortrait.x)
        assertEquals(200, toPortrait.y)
        assertEquals(300, toPortrait.width)
        assertEquals(200, toPortrait.height)

        // 横屏的旧坐标在竖屏安全区里越界：读出来必须钳到右下角
        val outOfBounds = original.copy(
            landscape = OverlayGeometry(x = 900, y = 1800, width = 400, height = 300)
        )
        val clamped = GeometryStore.rotate(outOfBounds, toPortrait = false, safe = safe)
        assertEquals(600, clamped.x)
        assertEquals(1600, clamped.y)

        // 写横屏不能动竖屏
        val written = GeometryStore.write(
            instance = original,
            portrait = false,
            geometry = OverlayGeometry(x = 0, y = 100, width = 500, height = 400)
        )
        assertEquals(original.portrait, GeometryStore.read(written, portrait = true))
        assertEquals(0, GeometryStore.read(written, portrait = false).x)
    }

    /**
     * 用例 7：locked 短路。
     *
     * locked=true 时：snap 返回 null（不计算、不显示参考线）、write 原样返回（零分配）、
     * canEdit=false；但 read 仍然返回存储值，窗口还要按它渲染。
     */
    @Test
    fun lockedShortCircuitsSnapAndWrite() {
        val locked = instance().copy(locked = true)

        assertNull(
            GeometryStore.snap(
                instance = locked,
                portrait = true,
                safe = safe,
                proposed = BoxDp(x = 4, y = 104, width = 200, height = 100),
                gridSizeDp = 24
            )
        )

        val newGeometry = OverlayGeometry(x = 1, y = 2, width = 300, height = 200)
        val afterWrite = GeometryStore.write(locked, portrait = true, geometry = newGeometry)
        assertSame(locked, afterWrite)

        assertFalse(GeometryStore.canEdit(locked))
        // read 不受 locked 影响：锁定的窗口仍然要画在原位
        assertEquals(locked.portrait, GeometryStore.read(locked, portrait = true))
    }

    /**
     * 用例 8：dp/px 往返。
     *
     * 密度 2.75（本机 560dpi 附近）下 80 / 48 / 12dp 换成 px 再换回来必须一模一样；
     * 再验一个矩形整体转换，防止只对单个数取整正确。
     */
    @Test
    fun dpPxRoundTrip() {
        val density = 2.75f

        assertEquals(220, OverlayGeometryHelper.dpToPx(80, density))
        assertEquals(132, OverlayGeometryHelper.dpToPx(48, density))
        assertEquals(33, OverlayGeometryHelper.dpToPx(12, density))

        assertEquals(80, OverlayGeometryHelper.pxToDp(220, density))
        assertEquals(48, OverlayGeometryHelper.pxToDp(132, density))
        assertEquals(12, OverlayGeometryHelper.pxToDp(33, density))

        // 反向往返也一样（550px 正好是 200dp，能被密度整除，不存在取整误差）
        assertEquals(550, OverlayGeometryHelper.dpToPx(OverlayGeometryHelper.pxToDp(550, density), density))

        val boxPx = OverlayGeometryHelper.toPx(
            BoxDp(x = 0, y = 100, width = 200, height = 100),
            density
        )
        assertEquals(0, boxPx.x)
        assertEquals(275, boxPx.y)
        assertEquals(550, boxPx.width)
        assertEquals(275, boxPx.height)
    }
}
