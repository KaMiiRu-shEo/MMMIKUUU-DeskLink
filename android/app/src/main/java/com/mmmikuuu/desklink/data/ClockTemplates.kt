package com.mmmikuuu.desklink.data

/*
 * 「另存为模板」的**纯逻辑**（任务 90JL4A）。
 *
 * 一份模板就是一份 [ClockPreset]（id + 名字 + 完整布局），整体存在
 * [AppSettings.clockTemplates]（默认 `emptyList()`，老配置读出来就是空列表，
 * 所以 **不需要升 schemaVersion**，也没有任何迁移代码）。
 *
 * 三条口径（都写成纯函数，JVM 单测直接断言）：
 * 1. **增**：重名怎么办？—— 新的一份**覆盖同名的旧模板**，不出现两个「我的布局」；
 *    理由是用户看到的列表里有两条一模一样的名字时，根本分不清哪条是哪条。
 * 2. **删**：只删这个 id，其余顺序不变（列表顺序 = 用户创建的先后，删完不重排）。
 * 3. **id**：由名字派生（`custom:` + 名字），所以「同名 = 同一份」，往返稳定、幂等。
 *
 * 这个文件不碰 Compose、不碰磁盘：写盘仍然只走 [com.mmmikuuu.desklink.data.SettingsStore.submit]。
 */

/** 自定义模板 id 的前缀（与内置预设的 `classic` / `instrument` / `vertical` 区分开）。 */
const val CLOCK_TEMPLATE_ID_PREFIX: String = "custom:"

/** 模板名字的长度上限：超过就截断，避免一条记录把设置 JSON 撑大。 */
const val CLOCK_TEMPLATE_NAME_MAX: Int = 24

/** 模板集合的纯函数集合（无状态、无副作用）。 */
object ClockTemplates {

    /**
     * 把一份布局做成模板（名字会 trim、超长截断）。
     *
     * @param name 用户输入的名字；空白名字由调用方先挡掉（这里只兜底成「我的布局」）
     * @param layout 当前编辑态里的布局（会被 [ClockLayout.asPreset] 归一化一次）
     */
    fun create(name: String, layout: ClockLayout): ClockPreset {
        val safeName = sanitizeName(name)
        return layout.asPreset(id = idOf(safeName), name = safeName)
    }

    /** 名字归一：去首尾空白 + 截断。空白时用默认名。 */
    fun sanitizeName(raw: String): String {
        val trimmed = raw.trim().take(CLOCK_TEMPLATE_NAME_MAX)
        return trimmed.ifBlank { DEFAULT_TEMPLATE_NAME }
    }

    /** 名字 → 模板 id。同名即同一个 id，保证「再存一次是覆盖」。 */
    fun idOf(name: String): String = CLOCK_TEMPLATE_ID_PREFIX + sanitizeName(name)

    /**
     * 新增 / 覆盖一份模板。
     *
     * 覆盖时**保持原来的位置**（用户按着的顺序不会因为再存一次而跳到最后）；
     * 新增则追加到末尾。
     */
    fun upsert(templates: List<ClockPreset>, preset: ClockPreset): List<ClockPreset> {
        val index = templates.indexOfFirst { it.id == preset.id }
        return if (index >= 0) {
            templates.toMutableList().also { it[index] = preset }
        } else {
            templates + preset
        }
    }

    /** 按 id 删一份模板；没有这个 id 就原样返回（幂等、不抛异常）。 */
    fun remove(templates: List<ClockPreset>, id: String): List<ClockPreset> =
        templates.filterNot { it.id == id }

    /** 模板 + 内置预设拼在一起，供「预设」列表统一展示（内置在前、模板在后）。 */
    fun withBuiltIns(templates: List<ClockPreset>): List<ClockPreset> =
        ClockPresets.all + templates

    /** 名字为空时的默认名（不写死 Label 文案的地方，界面上的提示另有 strings.xml）。 */
    const val DEFAULT_TEMPLATE_NAME: String = "我的布局"
}
