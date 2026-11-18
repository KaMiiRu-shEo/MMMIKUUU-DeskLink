package com.mmmikuuu.desklink.overlay

import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.OverlayInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 侧边小条几何 / 位置存取的 JVM 单测。
 *
 * 这部分是纯整数运算，不依赖 Android，所以能在 JVM 上直接跑：
 * `cd android; .\gradlew.bat test`。重点覆盖验收里最容易翻车的三条：
 * 越界钳制、旋转后回合法范围、横竖屏各存一份互不覆盖。
 */
class SidebarGeometryTest {

    /** 安全区顶部 100、底部 1900、小条高 300 → 最大 y = 1600。 */
    @Test
    fun clampY_keepsValueInsideSafeArea() {
        val minY = 100
        val maxY = 1600

        assertEquals(800, SidebarGeometry.clampY(800, minY, maxY))
        // 顶到状态栏里 → 压回安全区顶部
        assertEquals(minY, SidebarGeometry.clampY(-500, minY, maxY))
        // 压到导航栏里 → 压回最大 y
        assertEquals(maxY, SidebarGeometry.clampY(99999, minY, maxY))
        // 正好在边界上，原样保留
        assertEquals(minY, SidebarGeometry.clampY(minY, minY, maxY))
        assertEquals(maxY, SidebarGeometry.clampY(maxY, minY, maxY))
    }

    /** 安全区比小条还矮（横屏 + 分屏的极端情况）时，不允许抛异常，也不许越界。 */
    @Test
    fun clampY_whenSafeAreaShorterThanStrip_returnsTop() {
        val minY = 100
        val maxY = 40

        assertEquals(minY, SidebarGeometry.clampY(500, minY, maxY))
        assertEquals(minY, SidebarGeometry.maxY(100, 140, 300))
    }

    /** 最大 y = 安全区底部 - 小条高度；安全区装不下时退回顶部。 */
    @Test
    fun maxY_isBottomMinusStripHeight() {
        // 1900 - 300 = 1600
        assertEquals(1600, SidebarGeometry.maxY(100, 1900, 300))
        // 1800 - 300 = 1500（安全区够高，按底部算）
        assertEquals(1500, SidebarGeometry.maxY(100, 1800, 300))
        // 安全区只有 40px 高、小条 300px：装不下，退回顶部
        assertEquals(100, SidebarGeometry.maxY(100, 140, 300))
    }

    /** 第一次显示时垂直居中。 */
    @Test
    fun centeredY_isMiddleOfSafeArea() {
        assertEquals(100 + 700, SidebarGeometry.centeredY(100, 1500))
        // 最大值比顶部还小 → 返回顶部，不出现负数
        assertEquals(100, SidebarGeometry.centeredY(100, 40))
    }

    /** 贴右边缘：x = 安全区右边 - 小条宽度。 */
    @Test
    fun rightEdgeX_sticksToRightEdge() {
        assertEquals(1440 - 42, SidebarGeometry.rightEdgeX(1440, 42))
        // 极窄屏幕也不返回负数
        assertEquals(0, SidebarGeometry.rightEdgeX(10, 42))
    }

    /** 从没保存过位置 → null（调用方据此使用居中值）。 */
    @Test
    fun readStoredYDp_returnsNullWhenNotSaved() {
        assertNull(SidebarGeometry.readStoredYDp(AppSettings(), portrait = true))
        assertNull(SidebarGeometry.readStoredYDp(AppSettings(), portrait = false))
    }

    /** 写了竖屏的 y，不会动横屏的 y；反过来也一样。 */
    @Test
    fun withStoredYDp_keepsTwoOrientationsSeparate() {
        val afterPortrait = SidebarGeometry.withStoredYDp(AppSettings(), portrait = true, yDp = 321)
        assertEquals(321, SidebarGeometry.readStoredYDp(afterPortrait, portrait = true))
        // 横屏还没写过 → 仍是默认值 0，按「没保存过」处理（null），不会被竖屏的 321 污染
        assertNull(SidebarGeometry.readStoredYDp(afterPortrait, portrait = false))

        val afterLandscape = SidebarGeometry.withStoredYDp(afterPortrait, portrait = false, yDp = 732)
        assertEquals(321, SidebarGeometry.readStoredYDp(afterLandscape, portrait = true))
        assertEquals(732, SidebarGeometry.readStoredYDp(afterLandscape, portrait = false))
    }

    /** y=0 视为「没保存过」：真机上安全区顶部一定大于 0，0 只可能是 §6 的默认值。 */
    @Test
    fun readStoredYDp_treatsZeroAsUnset() {
        val withZero = SidebarGeometry.withStoredYDp(AppSettings(), portrait = true, yDp = 0)
        assertNull(SidebarGeometry.readStoredYDp(withZero, portrait = true))
        // 实例本身仍然在（保存动作没被丢弃），只是这个方向的值当作没设置
        assertEquals(1, withZero.overlays.size)
    }

    /** 新建的实例 id 固定为 sidebar，并且只追加一个实例。 */
    @Test
    fun withStoredYDp_createsSidebarInstanceOnce() {
        val first = SidebarGeometry.withStoredYDp(AppSettings(), portrait = true, yDp = 10)
        assertEquals(1, first.overlays.size)
        assertEquals(SidebarGeometry.INSTANCE_ID, first.overlays[0].id)

        val second = SidebarGeometry.withStoredYDp(first, portrait = true, yDp = 20)
        assertEquals(1, second.overlays.size)
        assertEquals(20, second.overlays[0].portrait.y)
    }

    /** 写位置不能碰别的悬浮窗实例，也不能丢别的配置。 */
    @Test
    fun withStoredYDp_preservesOtherInstancesAndSettings() {
        val other = OverlayInstance(id = "perf", portrait = com.mmmikuuu.desklink.data.OverlayGeometry(y = 66))
        val base = AppSettings(pcHost = "192.168.1.9", overlays = listOf(other))

        val updated = SidebarGeometry.withStoredYDp(base, portrait = true, yDp = 88)

        assertEquals(2, updated.overlays.size)
        assertEquals("192.168.1.9", updated.pcHost)
        // 原来的实例原样保留（顺序也不变）
        assertEquals(other, updated.overlays[0])
        assertEquals(SidebarGeometry.INSTANCE_ID, updated.overlays[1].id)
        assertEquals(88, updated.overlays[1].portrait.y)
        // 原对象没有被就地修改
        assertEquals(1, base.overlays.size)
        assertTrue(base.overlays.none { it.id == SidebarGeometry.INSTANCE_ID })
    }

    /**
     * 任务 90B 验收 ①：横竖屏切换后，y 用各自方向的槽位解算，结果都落在自己的安全区内。
     *
     * 用的是任务 09 / 90B 的真机实测值：竖屏安全区 138..3144、横屏 138..1384、小条 336px。
     */
    @Test
    fun resolveY_eachOrientationStaysInsideItsOwnSafeArea() {
        val stripHeight = 336
        val portraitTop = 138
        val portraitBottom = 3144
        val landscapeTop = 138
        val landscapeBottom = 1384

        // 竖屏拖过 y=624dp（2184px）；横屏拖过 y=49dp（172px）
        val portraitY = SidebarGeometry.resolveY(2184, portraitTop, portraitBottom, stripHeight)
        val landscapeY = SidebarGeometry.resolveY(172, landscapeTop, landscapeBottom, stripHeight)

        assertEquals(2184, portraitY)
        assertEquals(172, landscapeY)
        assertTrue(portraitY in portraitTop..(portraitBottom - stripHeight))
        assertTrue(landscapeY in landscapeTop..(landscapeBottom - stripHeight))
    }

    /**
     * 任务 90B 验收 ②：把竖屏的保存值错拿到横屏用（旧代码的典型错误）时必须钳回横屏边界，
     * 不能原样保留 2184（那样小条会跑到屏幕中间或屏幕外）。
     */
    @Test
    fun resolveY_clampsStoredValueFromWrongOrientation() {
        // 横屏最大 y = 1384 - 336 = 1048
        assertEquals(1048, SidebarGeometry.resolveY(2184, 138, 1384, 336))
        // 反向：横屏的 172 落在竖屏区间内，原样保留
        assertEquals(172, SidebarGeometry.resolveY(172, 138, 3144, 336))
    }

    /** 任务 90B 验收 ②：超界值（负数 / 超大）一律钳回当前方向的安全区边界。 */
    @Test
    fun resolveY_clampsOutOfRangeValues() {
        assertEquals(138, SidebarGeometry.resolveY(-9999, 138, 1384, 336))
        assertEquals(1048, SidebarGeometry.resolveY(99999, 138, 1384, 336))
    }

    /** 任务 90B 验收 ③：y=0 在读取阶段视为未保存，解算时必须居中，而不是贴到屏幕最上面。 */
    @Test
    fun resolveY_treatsZeroAsUnsetAndCenters() {
        val settingsWithZero = SidebarGeometry.withStoredYDp(AppSettings(), portrait = true, yDp = 0)
        assertNull(SidebarGeometry.readStoredYDp(settingsWithZero, portrait = true))

        val safeTop = 138
        val safeBottom = 3144
        val stripHeight = 336
        val expected = SidebarGeometry.centeredY(
            safeTop,
            SidebarGeometry.maxY(safeTop, safeBottom, stripHeight)
        )
        assertEquals(expected, SidebarGeometry.resolveY(null, safeTop, safeBottom, stripHeight))
    }

    /** 写回只发生在「本来有值且被钳制改变」时；没拖过 / 没越界都不写盘。 */
    @Test
    fun writeBackYDp_onlyWhenClamped() {
        assertNull(SidebarGeometry.writeBackYDp(null, 555))
        assertNull(SidebarGeometry.writeBackYDp(624, 624))
        assertEquals(1048, SidebarGeometry.writeBackYDp(2184, 1048))
    }

    /** 已有实例时原地替换（不追加第二个），x/width/height 等字段必须原样保留。 */
    @Test
    fun withStoredYDp_updatesInPlaceAndKeepsOtherGeometryFields() {
        val existing = OverlayInstance(
            id = SidebarGeometry.INSTANCE_ID,
            portrait = com.mmmikuuu.desklink.data.OverlayGeometry(x = 7, y = 1, width = 12, height = 96)
        )
        val base = AppSettings(overlays = listOf(existing))

        val updated = SidebarGeometry.withStoredYDp(base, portrait = true, yDp = 555)

        assertEquals(1, updated.overlays.size)
        val geometry = updated.overlays[0].portrait
        assertEquals(555, geometry.y)
        assertEquals(7, geometry.x)
        assertEquals(12, geometry.width)
        assertEquals(96, geometry.height)
    }
}
