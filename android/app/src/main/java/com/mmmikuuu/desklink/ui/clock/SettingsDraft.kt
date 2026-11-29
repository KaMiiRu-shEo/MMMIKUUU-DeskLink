package com.mmmikuuu.desklink.ui.clock

import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockPreset

/*
 * 表盘编辑页的「配置草稿」纯逻辑（2026-11-29 修复「存读功能无法正常生效」）。
 *
 * ## 原来为什么存不上
 *
 * `SettingsStore.submit()` 是 500ms 防抖的：它内部给每次提交发一个递增序号，
 * 500ms 后如果序号已经不是最新，**这一次提交直接被丢弃**（`SUPERSEDED`），一个字都不写盘。
 * 这个设计对"输入框连续敲字"是正确的（只写最后一次），但表盘页有**两个独立入口**：
 *
 * 1. 编辑完点「保存」→ `submit(settings.copy(clockLayout = 新布局))`
 * 2. 预设面板里「另存为」→ `submit(settings.copy(clockTemplates = 新列表))`
 *
 * 两件事如果发生在 500ms 之内（先保存再立刻另存，或反过来），
 * 后一次提交会把前一次**整份冲掉**，而它自己带的又是同一份旧快照里的另一个字段 ——
 * 于是「布局存了、模板没了」或者反过来。用户看到的就是「存读功能不生效」。
 *
 * 另外还有一个更隐蔽的：`settings` 是 `collectAsState()` 抓到的值，而
 * `submit()` **落盘成功后**才更新内存值。所以在防抖窗口内再次提交，
 * 拿到的是**还没更新的旧值**，即使没被取消，写进去的也是旧布局。
 *
 * ## 现在怎么修
 *
 * 不在设置层加新口子（那是全 App 共用的，改动面太大），而是在表盘页维护一份
 * **同步更新的草稿**：每次改动都基于「草稿（有就草稿，没有就用最新配置）」合并出新的一份，
 * 再整份提交。于是：
 *
 * - 每一次提交都携带着**到这一刻为止的全部改动**，即使前一次被防抖丢弃也不丢信息；
 * - 不再依赖"提交后内存值什么时候更新"，防抖窗口内连续操作也不会拿旧值。
 *
 * 本文件只放纯函数，所以「合并有没有丢字段」可以在 JVM 上直接断言。
 */

/**
 * 表盘页的配置草稿合并器。
 *
 * 用法（界面里）：
 * ```
 * val base = draft ?: latestSettings          // 有草稿用草稿，否则用最新配置
 * val next = SettingsDraft.withLayout(base, saved)
 * draft = next; store.submit(next)
 * ```
 *
 * 为什么不做成"可变对象 + apply"：纯函数返回新值，才能让界面用 `mutableStateOf` 直接持有，
 * 也才能让单测在不启动任何东西的前提下断言结果。
 */
internal object SettingsDraft {

    /**
     * 把一份新布局合进配置：**只替换 [AppSettings.clockLayout]**，其余字段逐个保留。
     *
     * 为什么不直接 `settings.copy(clockLayout = x)`：那样写要求调用方手上的 settings 是最新的。
     * 这里的入参是「已经合并好的基准」，语义上等价，但调用方可以用草稿当基准，
     * 于是防抖窗口内的多次操作不会互相覆盖。
     */
    fun withLayout(base: AppSettings, layout: ClockLayout): AppSettings =
        base.copy(clockLayout = layout)

    /**
     * 把一份模板列表合进配置：**只替换 [AppSettings.clockTemplates]**。
     *
     * 注意这里**不动 clockLayout** —— 这正是原来出问题的地方：
     * 旧实现用同一份快照 copy 两个字段，后写的那次把前者覆盖回旧值。
     */
    fun withTemplates(base: AppSettings, templates: List<ClockPreset>): AppSettings =
        base.copy(clockTemplates = templates)

    /**
     * 草稿与磁盘值同步时用：两份对得上就丢掉草稿，对不上就留着。
     *
     * 为什么要"对得上才丢"：落盘回来后 `settings` 会变，若草稿里还压着更新的改动，
     * 此时丢掉草稿会让下一次提交又退回旧值。
     *
     * @return 应该保留的草稿；null = 草稿已经和磁盘一致，可以丢掉
     */
    fun retain(draft: AppSettings?, persisted: AppSettings): AppSettings? =
        if (draft == null || draft == persisted) null else draft
}
