package com.mmmikuuu.desklink.core

import com.mmmikuuu.desklink.data.PACKAGE_LIVE2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌宠开关的纯逻辑单测（任务 90JO 第 8 条）。
 *
 * 覆盖四类：
 * 1. 未运行 / 已运行两条分支的选择；
 * 2. `appops get` 输出的解析；
 * 3. 空包名 / 未安装的降级；
 * 4. 默认桌宠应用就是 Live2D（老配置里的后台应用）。
 *
 * 这些用例不碰 Android API、不跑 root 命令，所以能在 JVM 上直接跑。
 */
class PetOverlayLogicTest {

    /** ① 应用已经在运行 → 只切权限；没运行 / 查不出来 → 先启动再放权。 */
    @Test
    fun planPetEnable_picksBranchByRunningState() {
        assertEquals(
            "已在运行必须只切权限，绝不能重启",
            PetEnablePlan.ALLOW_ONLY,
            planPetEnable(true)
        )
        assertEquals(
            "未运行必须先进启动分支",
            PetEnablePlan.LAUNCH_THEN_ALLOW,
            planPetEnable(false)
        )
        assertEquals(
            "查不出来按未运行处理（宁可多启动一次，也不能开关开了桌宠却没出现）",
            PetEnablePlan.LAUNCH_THEN_ALLOW,
            planPetEnable(null)
        )
    }

    /** ② appops 输出解析：真实输出里带 `time=…` 尾巴，也要能取到模式名。 */
    @Test
    fun parseAppOpsMode_readsRealOutputs() {
        assertEquals("allow", parseAppOpsMode("SYSTEM_ALERT_WINDOW: allow\n"))
        assertEquals(
            "ignore",
            parseAppOpsMode("SYSTEM_ALERT_WINDOW: ignore; time=+1m2s ago")
        )
        assertEquals("default", parseAppOpsMode("SYSTEM_ALERT_WINDOW: default"))
        assertEquals("deny", parseAppOpsMode("SYSTEM_ALERT_WINDOW: deny; time=+3d"))
    }

    /** ② 解析不到时返回 null：没设置过、空输出、乱七八糟的输出都不许误判成 allow。 */
    @Test
    fun parseAppOpsMode_returnsNullWhenUnknown() {
        assertNull("No operations. 表示从没设置过", parseAppOpsMode("No operations."))
        assertNull("空输出", parseAppOpsMode(""))
        assertNull("只看得到操作名，没有值", parseAppOpsMode("SYSTEM_ALERT_WINDOW:"))
        assertNull("别的操作不关本任务的事", parseAppOpsMode("CAMERA: allow"))
    }

    /** 只有 allow / foreground 才算已放开；default / ignore / null 都按未放开。 */
    @Test
    fun isOverlayAllowed_onlyAllowOrForeground() {
        assertTrue(isOverlayAllowed("allow"))
        assertTrue(isOverlayAllowed("foreground"))
        assertFalse(isOverlayAllowed("default"))
        assertFalse(isOverlayAllowed("ignore"))
        assertFalse(isOverlayAllowed("deny"))
        assertFalse(isOverlayAllowed(null))
    }

    /** ③ 空包名 / 未安装的降级：界面据此置灰并显示中文原因。 */
    @Test
    fun petTargetState_degradesWhenMissingOrNotInstalled() {
        assertEquals(
            "空字符串 = 用户还没选",
            PetTargetState.NOT_SELECTED,
            petTargetState("", installed = true)
        )
        assertEquals(
            "只有空白字符也按未选处理",
            PetTargetState.NOT_SELECTED,
            petTargetState("   ", installed = true)
        )
        assertEquals(
            "选了但没装 = 降级成未安装",
            PetTargetState.NOT_INSTALLED,
            petTargetState("com.test.pet", installed = false)
        )
        assertEquals(
            "装了就能开关",
            PetTargetState.READY,
            petTargetState("com.test.pet", installed = true)
        )
    }

    /** ④ 默认值必须是 Live2D 悬浮版：老配置缺字段时读到的是用户熟悉的那只桌宠。 */
    @Test
    fun defaultPetPackageIsLive2d() {
        assertEquals(PACKAGE_LIVE2D, PET_DEFAULT_PACKAGE)
    }
}
