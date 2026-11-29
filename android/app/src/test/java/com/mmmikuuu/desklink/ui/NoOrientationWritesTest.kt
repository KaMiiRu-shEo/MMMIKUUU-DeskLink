package com.mmmikuuu.desklink.ui

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 任务 90JD3 的「方向写入为 0」守护测试。
 *
 * 为什么用读源码的方式：这是一条**结构性禁令**，不是某个函数的运行时行为。
 * 只要有人以后又把方向设置写回去（哪怕藏在新文件里），这条测试就会变红，
 * 比代码评审更可靠。只扫 `src/main`，调试探针 / 单测不算。
 */
class NoOrientationWritesTest {

    /** 绝对不许再出现在生产代码里的片段（字符串与注释都算）。 */
    private val forbidden = listOf(
        "user_rotation",
        "accelerometer_rotation",
        "fixed-to-user-rotation",
        "GravityRotation",
        "RotationStabilitySampler",
        "ModeTransitionOriented",
        "compensationDegrees"
    )

    @Test
    fun srcMain_containsNoOrientationWrites() {
        val root = locateMainSourceRoot()
        val offenders = mutableListOf<String>()

        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = try {
                    file.readText()
                } catch (e: Exception) {
                    fail("读取源码失败：${file.path}（${e.message}）")
                    return@forEach
                }
                forbidden.forEach { token ->
                    if (text.contains(token)) {
                        offenders += "${file.relativeTo(root).path} 含有「$token」"
                    }
                }
            }

        assertTrue(
            "生产代码里不许再出现任何方向设置或方向补偿，命中：\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    /** Gradle 单测的工作目录通常是模块目录；两种形态都兜住，避免在 IDE 里跑不起来。 */
    private fun locateMainSourceRoot(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("找不到 src/main/java（当前目录=${File(".").absolutePath}）")
    }
}
