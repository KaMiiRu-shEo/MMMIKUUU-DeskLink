package com.mmmikuuu.desklink.ui.clock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.mmmikuuu.desklink.R

/**
 * 性能读数的标签文案（任务 90JM）。
 *
 * ### 为什么单独一个文件
 * 1. `PerfLineLogic` 是**纯逻辑**（零 Android 依赖，才能在 JVM 单测里跑），
 *    所以它只认得 [PerfLabel] 这个枚举，不认中文；
 * 2. 文案必须进 `strings.xml`（铁律 16），而 `stringResource` 只能在组合上下文里调用；
 * 3. 时钟页有两个地方要显示性能读数（底部固定行、以及可选的 `perf` 模块），
 *    文案只在这里取一次，两处共用，不会出现「一处改了另一处没改」。
 *
 * 返回的是**普通函数**（不是 @Composable）：三条文案已经提前取进局部变量，
 * 调用方拿到之后可以随便在普通 lambda（例如 `joinToString` 的 mapper）里调用它 ——
 * 90JM 编译时踩过这个坑：直接在 lambda 里写 `stringResource` 会报
 * 「@Composable invocations can only happen from the context of a @Composable function」。
 */

/**
 * 取「标签档位 → 文案」的查表函数。
 *
 * - [PerfLabel.NONE] 返回空串：温度紧跟同名指标时不重复标签（任务卡样张口径）；
 * - 三条文案都来自 `strings.xml`，随语言环境变化；
 * - 用 `remember` 包住，避免每次重组都新建一个 lambda（1.5 秒一帧，重组很频繁）。
 */
@Composable
internal fun rememberPerfLabels(): (PerfLabel) -> String {
    val cpu = stringResource(R.string.clock_perf_cpu)
    val gpu = stringResource(R.string.clock_perf_gpu)
    val fan = stringResource(R.string.clock_perf_fan)
    return remember(cpu, gpu, fan) {
        { label ->
            when (label) {
                PerfLabel.CPU -> cpu
                PerfLabel.GPU -> gpu
                PerfLabel.FAN -> fan
                PerfLabel.NONE -> ""
            }
        }
    }
}
