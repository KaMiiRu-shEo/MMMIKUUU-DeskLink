package com.mmmikuuu.desklink.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.NavMode
import com.mmmikuuu.desklink.core.NavModeController
import com.mmmikuuu.desklink.core.PetOverlayController
import com.mmmikuuu.desklink.core.PetTargetState
import com.mmmikuuu.desklink.core.petTargetState
import com.mmmikuuu.desklink.debug.OrientationAnchorProbe
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.AppearanceConfig
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SaveState
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.service.KeepAlive
import com.mmmikuuu.desklink.ui.qr.ConnectPayload
import com.mmmikuuu.desklink.ui.qr.QrImageDecoder
import com.mmmikuuu.desklink.ui.qr.QrScanDialog
import com.mmmikuuu.desklink.ui.settings.SettingsPage
import com.mmmikuuu.desklink.ui.settings.SettingsSummary
import com.mmmikuuu.desklink.ui.icons.BackIcon
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.SystemBarIconsEffect
import com.mmmikuuu.desklink.ui.theme.TitleTextStyle
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.ui.theme.applyDeskLinkSystemBars
import com.mmmikuuu.desklink.ui.theme.pageBottomInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 设置页（任务书 §12 / §11.1，任务 12；任务 23 增加「外观」分组并接入主题）。
 *
 * 这一页只做四件事：
 * 1. 把 §12 的 20 行设置与任务 23 新增的「外观」6 行按 9 组摆出来
 *    （连接 / 唤醒 / 桌搭 / 联动 / 悬浮窗几何 / 日志 / 预留 / Debug / 外观）；
 *    外观放在最底部，是使用者在任务 23 收尾问题里拍板的；
 * 2. 每次改动都经 SettingsForm 校验，合法才交给 SettingsStore.submit（应用级 500ms 防抖落盘）；
 * 3. 校验失败只显示行内红字，不弹 Toast（硬性要求 5）；
 * 4. 底部版本号连点 7 次解锁「Debug 模式」分组（§11.1），解锁前整组不显示。
 *
 * 两条容易写错的规矩：
 * - 两项预留设置永远不落盘：perf 推送间隔、性能悬浮窗列表 在 AppSettings 里没有字段
 *   （FEASIBILITY.md F-17），界面只显示固定值 + 「预留，暂不生效」；
 * - Debug 子项必须在总开关打开后才可见（§12 最后一句），并且总开关默认关闭。
 */
class SettingsActivity : ComponentActivity() {

    /** 进程内唯一的配置入口；界面只通过它读写，绝不自己碰 DataStore。 */
    private lateinit var store: SettingsStore

    /**
     * 从系统页面（电池优化 / 自启动 / 权限编辑页）返回时刷新"保活状态"用的计数器（任务 15）。
     *
     * 为什么用计数器：Compose 读不到 onResume 事件，但读得到 State 的变化。
     * onResume 里 +1，保活分组里的 LaunchedEffect(tick) 就会重新读一次真实状态，
     * 所以"用户去系统里加完白名单回来，状态立刻从「未加入」变「已加入」"。
     */
    private val keepAliveTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore.get(this)
        // 任务 90JJ：进页面第一件事 —— 开边到边 + 两根系统栏设成透明 + 图标明暗按主题定。
        // 必须早于 setContent：晚一步就会先闪一帧系统默认的白底导航栏。
        // 这里读到的主题可能是盘上的旧值（还没 load 完），不要紧：Compose 里的
        // SystemBarIconsEffect 会在配置到位后把图标明暗纠回正确值。
        applyDeskLinkSystemBars(themeModeOf(store.settings.value.appearance.themeMode))
        setContent {
            // 任务 23：整页跟随 appearance.themeMode；主题切换只重排这一层，SettingsForm 不丢
            SettingsScreen()
        }
    }

    /**
     * 每次回到本页都让保活状态重新读一次（任务 15）。
     *
     * 放在 onResume 而不是 onStart：从系统设置返回时 onResume 一定会走，
     * 而且这时系统那边的开关已经落定，读到的就是最终状态。
     */
    override fun onResume() {
        super.onResume()
        // 自增一下即可触发重组；不需要保存值，也不需要落盘
        keepAliveTick.intValue = keepAliveTick.intValue + 1
    }

    /**
     * 页面骨架：先读盘 → 等上一次保存收尾 → 建表单，之后所有改动都写进表单。
     *
     * 为什么先等 saveState 不再 Saving：转屏 / 从应用选择器返回时，可能还有一次
     * 500ms 防抖没落盘；这时直接读 SettingsStore.settings 会拿到旧值，接着再改别的字段
     * 就会把刚改的值覆盖回去。
     */
    @Composable
    private fun SettingsScreen() {
        var form by remember { mutableStateOf<SettingsForm?>(null) }

        LaunchedEffect(Unit) {
            if (!store.hasLoadedFromDisk) {
                store.load()
            }
            withTimeoutOrNull(2_000L) {
                store.saveState.first { it !is SaveState.Saving }
            }
            form = SettingsForm(store.settings.value) { newSettings -> store.submit(newSettings) }
        }

        val saveState by store.saveState.collectAsState()
        val stored by store.settings.collectAsState()

        // 任务 90JI：当前在哪一页。null = 一级页（5 个入口），否则是某个二级页。
        // 存的是枚举名（字符串）而不是枚举本身：rememberSaveable 能直接存 String，
        // 转屏 / 被系统回收后再回来仍停在原来那一页，不会退回一级页。
        var pageName by rememberSaveable { mutableStateOf<String?>(null) }
        val page = SettingsPage.fromName(pageName)

        // 系统返回键：在二级页里先回到一级页，只有在一级页才真的退出设置。
        // 这样「返回箭头」与「系统返回」是同一套行为（任务 90JI 验收目标 ③）。
        BackHandler(enabled = page != null) { pageName = null }

        // 表单里的主题值优先：它一改就立刻重排，不必等 500ms 防抖落盘
        val themedSettings = form?.settings ?: stored
        val themeMode = themeModeOf(themedSettings.appearance.themeMode)
        DeskLinkTheme(mode = themeMode) {
            // 任务 90JJ：主题运行中切换（含「系统导航方式」页里来回切深浅）时，
            // 系统栏图标要立刻跟着换明暗，否则浅色主题下白图标压白底等于消失。
            SystemBarIconsEffect(themeMode)
            val t = LocalTokens.current
            Surface(modifier = Modifier.fillMaxSize(), color = t.page) {
                // 底色 Surface 铺满整屏（含状态栏 / 导航栏底下），内容列只让开底部导航栏；
                // 顶部由 ListTopBar 自己让（它的面色要一直铺到状态栏下面，才不会有断层）
                Column(modifier = Modifier.fillMaxSize().pageBottomInset()) {
                    ListTopBar(
                        // 二级页的标题就是页名；一级页仍是「设置」
                        title = if (page == null) {
                            stringResource(R.string.settings_title)
                        } else {
                            stringResource(page.titleRes)
                        },
                        // 两个位置共用一条返回逻辑：能退页就退页，否则退出设置
                        onBack = { if (page == null) finish() else pageName = null }
                    )
                    val current = form
                    if (current == null) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.settings_loading),
                                style = ListBodyStyle,
                                color = t.inkSecondary
                            )
                        }
                    } else {
                        // tick 每变一次（onResume 自增），保活分组就会重新读一次系统状态
                        SettingsContent(
                            form = current,
                            saveState = saveState,
                            keepAliveTick = keepAliveTick.intValue,
                            page = page,
                            onOpenPage = { target -> pageName = target.name }
                        )
                    }
                }
            }
        }
    }

    /**
     * 设置页的全部内容：一级页（5 个入口）与五个二级页共用这一层。
     *
     * 为什么把两种页面放在同一个可组合里：
     * 1. 所有的 launcher（应用选择器、相册、背景图、扫码）与 Debug 解锁状态只声明一次，
     *    进二级页再返回不会重建 —— 行为与改造前完全一致（任务 90JI 硬性要求 1）；
     * 2. 每个页面各自记住自己的滚动位置，一级页的滚动位置在进二级页时不会丢（验收目标 ③）。
     *
     * 滚动容器只有这一层：用 verticalScroll 而不是 LazyColumn，
     * 避免输入框在复用行里被回收、焦点乱跳。
     */
    @Composable
    private fun SettingsContent(
        form: SettingsForm,
        saveState: SaveState,
        keepAliveTick: Int,
        page: SettingsPage?,
        onOpenPage: (SettingsPage) -> Unit
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val t = LocalTokens.current

        // 任务 33：扫码界面是否打开 / 相机权限是否被拒 / 顶部一次性提示
        var scanning by remember { mutableStateOf(false) }
        var cameraDenied by remember { mutableStateOf(false) }
        var importNotice by remember { mutableStateOf<ImportNotice?>(null) }
        // 用户拍板增加的「从相册选图识别」：识别中禁用再次拉起，失败原因常驻一行
        var galleryBusy by remember { mutableStateOf(false) }
        var galleryError by remember { mutableStateOf<String?>(null) }

        // 只有用户点「扫码导入」且当前没授权时才申请；被拒只记状态 + 提示，绝不锁住手动输入
        val cameraPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                cameraDenied = false
                scanning = true
            } else {
                cameraDenied = true
                Toast.makeText(
                    context,
                    R.string.settings_scan_camera_denied,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        // 顶部提示 4 秒后自动收起；importNotice 每次都是新对象，扫同一台电脑也会重新计 4 秒
        LaunchedEffect(importNotice) {
            if (importNotice != null) {
                delay(4_000L)
                importNotice = null
            }
        }

        // Debug 分组是否可见：内存标记，进程结束就回到隐藏（见 DevOptions 注释）
        var unlocked by remember { mutableStateOf(DevOptions.unlocked) }
        var tapHint by remember { mutableStateOf<String?>(null) }
        val tapCounter = remember { VersionTapCounter() }

        // 任务 90JI：Debug 卡默认收起（用户拍板）；转屏后保持用户选过的展开 / 收起状态
        var debugExpanded by rememberSaveable { mutableStateOf(false) }

        // 任务 90JI：每一页各记一个滚动位置。
        // 一级页的 ScrollState 存在这张表里，进二级页时它不参与布局但对象还在，
        // 所以返回一级页时正好停在离开时的位置（验收目标 ③）。
        val pageScrolls = remember { mutableMapOf<String, ScrollState>() }
        val scroll = pageScrolls.getOrPut(page?.name ?: SCROLL_KEY_INDEX) { ScrollState(0) }

        // 从应用选择器返回：等保存收尾后把表单刷新成最新配置
        val pickerLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) {
            scope.launch {
                withTimeoutOrNull(2_000L) {
                    store.saveState.first { it !is SaveState.Saving }
                }
                form.reloadFrom(store.settings.value)
            }
        }

        // 任务 23：三处背景图共用这一个 launcher。
        // 用 StartActivityForResult 而不是 GetContent —— 只有 ACTION_OPEN_DOCUMENT 能长期授权，
        // GET_CONTENT 返回的 URI 重启后就失效（FEASIBILITY.md C-9 / F-21）。
        // pendingImageSlot 记住「这次是在给哪一处选图」，回调里据此写对应字段。
        // 转屏会把 Activity 重建：槽位用 rememberSaveable 存名字，回来还知道是给哪一处选的图
        var pendingImageSlotName by rememberSaveable { mutableStateOf<String?>(null) }
        val imagePickerLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val slot = pendingImageSlotName?.let { name ->
                AppearanceImageSlot.entries.firstOrNull { it.name == name }
            }
            pendingImageSlotName = null
            if (slot == null) {
                Log.w(TAG, "收到图片选择结果，但不知道是哪一处背景图；已忽略")
            } else {
                when (val picked = ImagePicker.handleResult(context, result.resultCode, result.data)) {
                    is ImagePickResult.Picked -> {
                        val current = form.settings
                        val nextAppearance = current.appearance.withImage(slot, picked.uri)
                        // 过渡页旧字段继续镜像一份：任务 24 之前 TransitionOverlay 仍读 transition.imageUri
                        val nextTransition = if (slot == AppearanceImageSlot.TRANSITION) {
                            current.transition.copy(imageUri = picked.uri)
                        } else {
                            current.transition
                        }
                        form.commit(
                            current.copy(
                                appearance = nextAppearance,
                                transition = nextTransition
                            )
                        )
                        Log.i(TAG, "已保存背景图（$slot）：$picked")
                    }

                    is ImagePickResult.Failed -> ImagePicker.notifyFailure(context, picked.message)

                    ImagePickResult.Cancelled -> Log.i(TAG, "用户取消了背景图选择，配置不变")
                }
            }
        }

        /** 点「选择图片」：记住槽位后再拉起系统相册；拉不起来就把槽位清掉。 */
        fun pickImage(slot: AppearanceImageSlot) {
            pendingImageSlotName = slot.name
            if (!ImagePicker.launch(context, imagePickerLauncher)) {
                pendingImageSlotName = null
            }
        }

        /**
         * 扫码成功后的**唯一写入口**（任务 33 硬性要求 2：先校验再写）。
         *
         * 进到这里时 [ConnectPayload] 已经由 QrPayload.parse 校验过；解析失败的二维码
         * 在扫码界面就被拦下，根本不会调用本方法，所以设置文件一个字都不会变。
         *
         * 走 [SettingsStore.submit] 而不是直接 save：submit 用应用级协程 + 500ms 防抖，
         * 即使扫码后立刻退出设置页，写盘也不会被取消；同时它会作废扫码前还没落盘的旧请求，
         * 避免旧快照后到、把刚导入的 IP / token 又覆盖回去。
         *
         * 成功与否以「内存配置里真的出现了这三项新值」为准（settings 只在落盘成功后更新）。
         * 日志只写 host:port，token 一律用「已隐藏」代替（硬性要求 4）。
         */
        fun importPayload(payload: ConnectPayload) {
            scope.launch {
                val updated = form.settings.copy(
                    pcHost = payload.host,
                    pcWsPort = payload.port,
                    authToken = payload.token
                )
                store.submit(updated)
                // 最多等 3 秒：500ms 防抖 + IO 写盘通常几十毫秒，超时按失败处理
                val applied = withTimeoutOrNull(3_000L) {
                    store.settings.first {
                        it.pcHost == payload.host &&
                            it.pcWsPort == payload.port &&
                            it.authToken == payload.token
                    }
                }
                if (applied == null) {
                    // 失败原因已由 SettingsStore 写进日志页；这里只提示「没写入」
                    Toast.makeText(
                        context,
                        R.string.settings_scan_save_failed,
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                // 用落盘后的真实配置刷新表单：输入的 host / port / token 三行立即变成新值
                form.reloadFrom(applied)
                importNotice = ImportNotice(
                    text = context.getString(
                        R.string.settings_scan_imported,
                        payload.host,
                        payload.port
                    )
                )
                Log.i(TAG, "扫码导入成功：${payload.host}:${payload.port}（凭据已隐藏）")
                // 配置变化会经 CoreService 的 settings 订阅触发重连；这里再点一次「立即重连」，
                // 保证即使扫到与当前完全相同的配置，也会真的重新握手一次。
                PcStateProvider.connectNow()
            }
        }

        // 用户拍板（2026-11-17）：支持从相册选图识别，作为相机扫码之外的第二条路径。
        // GetContent 不需要存储权限，也不要求长期授权；图片只读一次，不落地、不缓存。
        val galleryLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.GetContent()
        ) { uri ->
            if (uri == null) {
                Log.i(TAG, "用户取消了相册选图，配置不变")
            } else {
                galleryError = null
                galleryBusy = true
                scope.launch {
                    try {
                        val result = QrImageDecoder.decode(context, uri)
                        result.onSuccess { payload ->
                            importPayload(payload)
                        }.onFailure { failure ->
                            val reason = failure.message
                                ?: context.getString(R.string.settings_gallery_no_qr)
                            galleryError = reason
                            Toast.makeText(
                                context,
                                context.getString(R.string.settings_gallery_failed, reason),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } finally {
                        // 无论成功、失败还是协程被取消，都恢复可点状态
                        galleryBusy = false
                    }
                }
            }
        }

        // 大屏/横屏上限宽 760dp 并居中：否则一行说明会被拉到 3000px，读起来很累，
        // 小屏（360dp）不受影响，仍然铺满可用宽度。
        // 任务 90JI：滚动状态按页分开保存（见上面的 pageScrolls），返回时各页各停原位。
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .padding(
                        horizontal = Tokens.Space.xl,
                        vertical = Tokens.Space.lg
                    ),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.lg)
            ) {
                // ---------------- 一级页：5 个入口卡 ----------------
                // 只有一级页显示入口卡；每张卡下面一行摘要取当前关键值（任务 90JI 第 3 条）
                if (page == null) {
                    SettingsEntryCards(
                        form = form,
                        unlocked = unlocked,
                        onOpenPage = onOpenPage
                    )
                }
                // 任务 33：扫码导入成功后的顶部一次性提示（只出现 host:port，绝不带 token）
                // 任务 90JI：这条提示属于「连接」页（导入动作发生在那页）
                if (page == SettingsPage.CONNECTION) {
                    importNotice?.let { notice ->
                        ListInlineBanner(
                            text = notice.text,
                            color = t.success,
                            background = t.successSoft
                        )
                    }
                }
                // 任务 90JF：入口方式 = 边缘滑动时，提示「需要三键导航」并允许手动切换。
                // 「入口方式」二选一由 90JG 提供；在那之前（传 null）唯一入口就是边缘滑动，
                // 所以本组先显示。90JG 落地后把真实选择传给 shouldShowSection 即可，
                // 选「悬浮球」时本组会自动消失，判断逻辑不用改。
                // 任务 90JI：这一组是「常用」页第一张卡。
                if (page == SettingsPage.COMMON &&
                    NavModeController.shouldShowSection(edgeSwipeEntry = null)
                ) {
                    NavModeSection()
                }
                if (page == SettingsPage.CONNECTION) {
                    ConnectionSection(
                        form = form,
                        cameraDenied = cameraDenied,
                        galleryBusy = galleryBusy,
                        galleryError = galleryError,
                        onPickGallery = {
                            if (!galleryBusy) {
                                galleryError = null
                                galleryLauncher.launch("image/*")
                            }
                        },
                        onScanRequest = {
                            // 已授权直接进扫码；没授权先申请，拒绝后仍保留本页所有手动输入
                            if (context.checkSelfPermission(Manifest.permission.CAMERA) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                cameraDenied = false
                                scanning = true
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    )
                }
                // ---------------- 桌搭页：联动四个开关 + WOL 参数 ----------------
                if (page == SettingsPage.DESK) {
                    LinkSection(form)
                    WakeSection(form)
                }
                // ---------------- 常用页：桌宠 + 过渡动画 ----------------
                // 任务 90JO：前台 / 后台应用整组隐藏，同一位置改放桌宠（选应用 + 状态提示）。
                // 任务 90JI：桌宠与过渡动画从原「桌搭」组拆出来，成为「常用」页的两张卡。
                if (page == SettingsPage.COMMON) {
                    PetSection(
                        form = form,
                        onPickPet = {
                            pickerLauncher.launch(
                                AppPickerActivity.intent(context, AppPickerActivity.MODE_PET)
                            )
                        }
                    )
                    TransitionSection(form)
                }
                // ---------------- 高级页：日志 → 诊断 → Debug（折叠）----------------
                if (page == SettingsPage.ADVANCED) {
                    LogSection(
                        form = form,
                        onOpenLog = {
                            // 这个 lambda 的接收者是 ColumnScope，不是 Activity，所以要写明 this@SettingsActivity
                            startActivity(Intent(this@SettingsActivity, LogActivity::class.java))
                        }
                    )
                    // 任务 15：保活四道门。这里是「高级」页的诊断部分。
                    KeepAliveSection(tick = keepAliveTick)
                    // 任务 90JI：Debug 收进「高级」页并默认折叠；解锁门仍是「版本号 7 连点」，
                    // 连点入口在一级页底部，所以折叠不影响解锁（硬性要求 4）。
                    if (unlocked) {
                        DebugSection(
                            form = form,
                            expanded = debugExpanded,
                            onToggle = { debugExpanded = !debugExpanded }
                        )
                    }
                    // 任务 90JD2：实验入口。只有 debug 包才会显示（release 空壳的 isAvailable() 恒为 false），
                    // 并且和 Debug 分组共用「连点版本号 7 次」这道门，普通使用者的设置页看不到它。
                    if (unlocked && OrientationAnchorProbe.isAvailable()) {
                        OrientationProbeSection()
                    }
                }
                // ---------------- 外观页：主题 / 动效 / 背景图 / 蒙层 / 网格 ----------------
                if (page == SettingsPage.APPEARANCE) {
                    AppearanceSection(form = form, onPickImage = { slot -> pickImage(slot) })
                }
                // ---------------- 一级页底部：保存状态 + 版本号 ----------------
                if (page == null) {
                    SaveStateRow(saveState = saveState)
                    VersionFooter(
                        tapHint = tapHint,
                        unlocked = unlocked,
                        onTap = {
                            val tapped = tapCounter.onTap(SystemClock.elapsedRealtime())
                            // 排查用：连点计数在 logcat 里可见（adb logcat -s SettingsActivity）
                            Log.i(TAG, "版本号点击：" + tapped)
                            when (val result = tapped) {
                                is TapResult.Reached -> {
                                    // 只有第一次解锁才弹提示：之后再点 7 下不打扰
                                    val firstTime = DevOptions.unlock()
                                    unlocked = true
                                    tapHint = null
                                    if (firstTime) {
                                        Toast.makeText(
                                            context,
                                            R.string.settings_unlock_success,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }

                                is TapResult.Counting -> {
                                    tapHint = if (result.remaining <= DevOptions.HINT_FROM_REMAINING) {
                                        context.getString(R.string.settings_unlock_hint, result.remaining)
                                    } else {
                                        null
                                    }
                                }
                            }
                        }
                    )
                }
                // 底部留白：让最后一个输入框不贴着导航栏，软键盘弹出时也能滚到
                Spacer(modifier = Modifier.height(Tokens.Space.xl))
            }
        }

        // 全屏扫码界面：扫描成功 / 关闭都走这里；Dialog 销毁时 QrScanner 会释放相机
        if (scanning) {
            QrScanDialog(
                onDismiss = { scanning = false },
                onScanned = { payload ->
                    scanning = false
                    importPayload(payload)
                }
            )
        }
    }

    // ------------------------------------------------------------------
    // 一级页：5 个分类入口（任务 90JI）
    // ------------------------------------------------------------------

    /**
     * 一级页的 5 张入口卡。每张卡 = 页名（卡头）+ 一行摘要 + 「进入 ›」。
     *
     * 摘要取当前关键值，让人不进去也知道里面是什么状态：
     * 常用 = 桌宠 + 过渡动效；连接 = IP:端口；桌搭 = 两个自动开关；外观 = 主题；高级 = 日志条数 + Debug 状态。
     *
     * 顺序固定为 [SettingsPage.entries]（常用 → 连接 → 桌搭 → 外观 → 高级），
     * 与二级页内部的排序一起由 `SettingsItem` 的 order 常量锁住（单测会校验）。
     */
    @Composable
    private fun SettingsEntryCards(
        form: SettingsForm,
        unlocked: Boolean,
        onOpenPage: (SettingsPage) -> Unit
    ) {
        val context = LocalContext.current
        val settings = form.settings
        val appearance = settings.appearance

        // 桌宠应用名要问 PackageManager（可能碰磁盘），放到 IO 线程查；主线程只拿结果
        val petPkg = settings.petPackage.trim()
        var petLabel by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(petPkg) {
            petLabel = if (petPkg.isBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) { appLabel(context, petPkg) }
            }
        }

        val separator = stringResource(R.string.settings_summary_separator)
        val summaries = mapOf(
            SettingsPage.COMMON to SettingsSummary.common(
                petLabel = petLabel,
                effectLabel = TransitionEffect.fromValue(settings.transition.effect).label,
                unset = stringResource(R.string.settings_summary_pet_none),
                separator = separator
            ),
            SettingsPage.CONNECTION to SettingsSummary.connection(
                host = settings.pcHost,
                port = settings.pcWsPort,
                unset = stringResource(R.string.settings_summary_unset)
            ),
            SettingsPage.DESK to SettingsSummary.desk(
                autoEnter = settings.autoEnterDeskOnBoot,
                autoExit = settings.autoExitDeskOnShutdown,
                enterLabel = stringResource(R.string.settings_summary_auto_enter),
                exitLabel = stringResource(R.string.settings_summary_auto_exit),
                on = stringResource(R.string.settings_summary_on),
                off = stringResource(R.string.settings_summary_off),
                separator = separator
            ),
            SettingsPage.APPEARANCE to SettingsSummary.appearance(
                themeLabel = stringResource(
                    AppearanceThemeOption.fromValue(appearance.themeMode).labelRes
                ),
                reduceMotion = appearance.reduceMotion,
                reduceTag = stringResource(R.string.settings_summary_reduce_motion),
                separator = separator
            ),
            SettingsPage.ADVANCED to SettingsSummary.advanced(
                logBufferSize = settings.logBufferSize,
                debugUnlocked = unlocked,
                logPrefix = stringResource(R.string.settings_summary_log_prefix),
                unit = stringResource(R.string.settings_summary_log_unit),
                debugOn = stringResource(R.string.settings_summary_debug_on),
                debugOff = stringResource(R.string.settings_summary_debug_locked),
                separator = separator
            )
        )

        for (page in SettingsPage.entries) {
            ListEntryCard(
                title = stringResource(page.titleRes),
                summary = summaries.getValue(page),
                actionText = stringResource(R.string.settings_page_enter),
                onClick = { onOpenPage(page) }
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：边缘滑动入口（任务 90JF）
    // ------------------------------------------------------------------

    /**
     * 边缘滑动入口：三键导航提示 + 手动切换系统导航方式。
     *
     * 三条设计约束（与任务卡逐条对应）：
     * 1. **纯手动**：只有用户点「切换」才会写系统设置；进页面只读值，不做任何自动切换，
     *    也不在启动 / 开机 / 进出桌搭时改导航方式（硬性要求 1）；
     * 2. **以系统为准**：显示值只有一个来源 —— `settings get secure navigation_mode`。
     *    进页面读一次、每次切换后再读一次，本地不缓存导航方式，所以杀进程重开也不会漂；
     * 3. **失败不静默**：命令超时 / 非 0 退出 → Toast 中文原因 + 重新读系统值后回滚显示。
     *
     * 没有 root 时整行置灰并给中文原因（硬性要求 3），不允许「点了没反应」。
     */
    @Composable
    private fun NavModeSection() {
        val context = LocalContext.current
        val t = LocalTokens.current
        val scope = rememberCoroutineScope()

        // 显示值：只用系统读数。null 表示「还没读到 / 读不到」
        var mode by remember { mutableStateOf<Int?>(null) }
        // true = 能改；false = 没有 root；null = 还在探测
        var rootAvailable by remember { mutableStateOf<Boolean?>(null) }
        var busy by remember { mutableStateOf(false) }
        // 行下方的额外提示（字符串资源 id）；null = 不显示
        var hintRes by remember { mutableStateOf<Int?>(null) }

        // 进页面 / 转屏重建都重新探测一次：界面不保存导航方式，重开必然与系统一致。
        // 探测走 RootShell（内部 IO 线程），这里只是挂起等待，主线程不执行任何命令。
        LaunchedEffect(Unit) {
            val snapshot = NavModeController.probe()
            rootAvailable = NavModeController.isSupported(snapshot.rootAvailable)
            // 读值失败时保留上一次显示（afterRead 的既定行为），不把界面清成空白
            mode = NavModeController.afterRead(mode, snapshot.mode)
            hintRes = when {
                !snapshot.rootAvailable -> R.string.settings_nav_mode_root_required
                snapshot.mode == null -> R.string.settings_nav_mode_read_failed
                else -> null
            }
            Log.i(
                TAG,
                "导航方式探测：root=" + snapshot.rootAvailable + "，系统值=" + snapshot.mode
            )
        }

        /** 点一下「切换」：写系统值 → 立刻回读 → 以回读结果刷新显示。 */
        fun toggle() {
            // 没有 root、或上一次切换还没结束时，点了也不做事（按钮本身也是置灰的）
            if (busy || rootAvailable != true) return
            val target = NavModeController.toggleTarget(mode)
            busy = true
            hintRes = null
            scope.launch {
                val result = NavModeController.setMode(target)
                // 切换后一律重新读一次系统值（验收目标 ②）：失败时也读，
                // 这样「行显示回原值」靠的是系统真实值，而不是本地猜的。
                val fresh = NavModeController.readMode()
                    ?: run {
                        // MIUI 偶尔要等 SystemUI 反应一下，再试一次；仍失败就保留旧显示
                        delay(400L)
                        NavModeController.readMode()
                    }
                mode = NavModeController.afterRead(mode, fresh)

                val reason = result.exceptionOrNull()?.message
                hintRes = when {
                    reason != null -> {
                        // 失败必须有中文原因（硬性要求 4）：Toast 带完整原因，行下留一句常驻结论
                        Toast.makeText(
                            context,
                            context.getString(R.string.settings_nav_mode_switch_failed, reason),
                            Toast.LENGTH_LONG
                        ).show()
                        R.string.settings_nav_mode_switch_failed_note
                    }

                    fresh == null -> R.string.settings_nav_mode_read_after_switch_failed
                    fresh != target -> R.string.settings_nav_mode_not_applied
                    else -> null
                }
                Log.i(
                    TAG,
                    "导航方式切换：目标=" + target + "，系统回读=" + fresh +
                        "，失败原因=" + (reason ?: "无")
                )
                busy = false
            }
        }

        // 已知值统一加「当前：」前缀：右侧只有「切换」一个按钮，值本身不是按钮
        val modeLabel = when (mode) {
            NavMode.THREE_BUTTON.value -> stringResource(R.string.settings_nav_mode_three_button)
            NavMode.GESTURE.value -> stringResource(R.string.settings_nav_mode_gesture)
            else -> null
        }
        val valueText = when {
            modeLabel != null -> stringResource(R.string.settings_nav_mode_current, modeLabel)
            rootAvailable == null -> stringResource(R.string.settings_nav_mode_reading)
            else -> stringResource(R.string.settings_nav_mode_unknown)
        }

        ListSectionCard(title = stringResource(R.string.settings_group_edge_entry)) {
            // ① 提示行：为什么边缘滑动要三键
            ListNote(text = stringResource(R.string.settings_nav_mode_hint))
            ListRowDivider()
            // ② 切换行：点一下立即切换，右侧显示系统当前值
            NavModeRow(
                title = stringResource(R.string.settings_nav_mode_title),
                value = valueText,
                actionText = if (busy) {
                    stringResource(R.string.settings_nav_mode_switching)
                } else {
                    stringResource(R.string.settings_nav_mode_action)
                },
                enabled = rootAvailable == true && !busy,
                highlighted = rootAvailable == true,
                onClick = ::toggle
            )
            // ③ 没 root / 读值失败 / 切换失败：一句中文原因，绝不静默
            hintRes?.let { res ->
                ListNote(text = stringResource(res), color = t.warning)
            }
            ListRowDivider()
            // ④ 小字提醒（12sp，DESIGN 的说明档）：不做任何自动恢复
            Text(
                text = stringResource(R.string.settings_nav_mode_reminder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Tokens.Space.xs),
                style = ListCaptionStyle,
                color = t.inkSecondary
            )
        }
    }

    /**
     * 一行「系统导航方式　当前：手势　[切换]」。
     *
     * 为什么不复用 [ListNavRow]：那个右侧固定是「选择 ›」，表达的是「点进去挑一个」，
     * 而这里是**点一下就地切换**；而且它没有禁用态，没 root 时压不住点击。
     * 视觉上仍复用同一套字号与间距（16sp 标题 / 14sp 值 / 16dp 卡片内边距）。
     *
     * **只有「切换」是可点区域**（使用者反馈「为什么有两个可以切换的按钮」）：
     * 早先整行也可点，加上当前值用了强调色，看起来像并排两个按钮；
     * 现在值改成正文色 + 「当前：」前缀，行本身不再绑定点击 —— 全行只有一个按钮。
     */
    @Composable
    private fun NavModeRow(
        title: String,
        value: String,
        actionText: String,
        enabled: Boolean,
        highlighted: Boolean,
        onClick: () -> Unit
    ) {
        val t = LocalTokens.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = Tokens.Space.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = ListRowTitleStyle,
                color = if (enabled) t.ink else t.disabled
            )
            Spacer(modifier = Modifier.width(Tokens.Space.md))
            Text(
                text = value,
                style = ListBodyStyle,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                // 值是「当前是什么」，不是按钮：用正文色而不是强调色，
                // 否则它会和右边的「切换」长得一模一样（实测被当成两个按钮）。
                color = when {
                    enabled -> t.ink
                    highlighted -> t.inkSecondary  // 正在切换：值仍可读，只是暂时不能点
                    else -> t.disabled             // 没有 root：整行置灰
                }
            )
            Spacer(modifier = Modifier.width(Tokens.Space.sm))
            ListTextButton(
                text = actionText,
                onClick = onClick,
                enabled = enabled
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：连接
    // ------------------------------------------------------------------

    /**
     * 连接：PC 地址 / WS 端口 / token（§12 第 1 行）+ 扫码导入 + 相册导入。
     *
     * 任务 90JI：行序按使用频率重排 —— 手填地址 / 端口 / token 最常改，放最上面；
     * 扫码与相册导入是「换电脑时才用一次」的入口，压到页底。
     * 控件本身（校验、权限申请、导入回调）一个字没改，只换了先后顺序。
     */
    @Composable
    private fun ConnectionSection(
        form: SettingsForm,
        cameraDenied: Boolean,
        galleryBusy: Boolean,
        galleryError: String?,
        onPickGallery: () -> Unit,
        onScanRequest: () -> Unit
    ) {
        val t = LocalTokens.current
        // 任务 90JI：卡头不再写「连接」—— 二级页的标题栏已经写了，卡头重复一遍只是噪音
        ListSectionCard(title = null) {
            ListTextField(
                label = stringResource(R.string.settings_label_pc_host),
                value = form.text(TextFieldId.PC_HOST),
                onValueChange = { form.onTextChange(TextFieldId.PC_HOST, it) },
                error = form.error(TextFieldId.PC_HOST),
                hint = stringResource(R.string.settings_hint_pc_host),
                keyboardType = KeyboardType.Uri
            )
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_ws_port),
                value = form.text(TextFieldId.WS_PORT),
                onValueChange = { form.onTextChange(TextFieldId.WS_PORT, it) },
                error = form.error(TextFieldId.WS_PORT),
                hint = stringResource(R.string.settings_hint_port),
                keyboardType = KeyboardType.Number
            )
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_token),
                value = form.text(TextFieldId.AUTH_TOKEN),
                onValueChange = { form.onTextChange(TextFieldId.AUTH_TOKEN, it) },
                error = form.error(TextFieldId.AUTH_TOKEN),
                hint = stringResource(R.string.settings_hint_token)
            )
            ListRowDivider()
            ListNavRow(
                title = stringResource(R.string.settings_scan_title),
                value = stringResource(R.string.settings_scan_value),
                subtitle = stringResource(R.string.settings_scan_note),
                onClick = onScanRequest,
                actionText = stringResource(R.string.settings_scan_action)
            )
            if (cameraDenied) {
                ListNote(
                    text = stringResource(R.string.settings_scan_camera_denied),
                    color = t.warning
                )
            }
            ListRowDivider()
            // 用户拍板增加的相册路径：不需要相机权限，相机被拒时也能用
            ListNavRow(
                title = stringResource(R.string.settings_gallery_title),
                value = if (galleryBusy) {
                    stringResource(R.string.settings_gallery_decoding)
                } else {
                    stringResource(R.string.settings_gallery_value)
                },
                subtitle = stringResource(R.string.settings_gallery_note),
                onClick = onPickGallery,
                valueHighlighted = !galleryBusy,
                actionText = stringResource(R.string.settings_gallery_action)
            )
            if (galleryError != null) {
                ListNote(
                    text = stringResource(R.string.settings_gallery_failed, galleryError),
                    color = t.danger
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 分组：外观（任务 23）
    // ------------------------------------------------------------------

    /**
     * 外观：主题 / 减少动效 / 三处背景图 / 蒙层强度。
     *
     * 主题一改就通过表单里的 settings 重排 DeskLinkTheme，不依赖 500ms 防抖落盘；
     * 三处背景图只把 SAF 持久化 URI 写进 AppearanceConfig，读图渲染分别由主面板组和悬浮组负责。
     */
    @Composable
    private fun AppearanceSection(
        form: SettingsForm,
        onPickImage: (AppearanceImageSlot) -> Unit
    ) {
        val t = LocalTokens.current
        val appearance = form.settings.appearance
        val transitionUri = appearance.transitionBackgroundUri
            ?: form.settings.transition.imageUri

        // 任务 90JI：卡头不再写「外观」—— 二级页的标题栏已经写了，避免标题重复
        ListSectionCard(title = null) {
            Text(
                text = stringResource(R.string.settings_theme_title),
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = stringResource(R.string.settings_theme_note),
                style = ListBodyStyle,
                color = t.inkSecondary
            )
            ListChipRow(
                options = AppearanceThemeOption.entries.map {
                    it.value to stringResource(it.labelRes)
                },
                selectedValue = AppearanceThemeOption.fromValue(appearance.themeMode).value,
                onSelect = { value ->
                    if (value != null) {
                        form.commit(
                            form.settings.copy(
                                appearance = form.settings.appearance.copy(themeMode = value)
                            )
                        )
                    }
                }
            )
            ListRowDivider()
            ListSwitchRow(
                title = stringResource(R.string.settings_reduce_motion_title),
                subtitle = stringResource(R.string.settings_reduce_motion_note),
                checked = appearance.reduceMotion,
                onCheckedChange = { reduce ->
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(reduceMotion = reduce)
                        )
                    )
                }
            )
            ListRowDivider()
            // 任务 90JL3：时钟页底纹开关。放在外观区（它属于观感，不属于表盘布局数据）。
            ListSwitchRow(
                title = stringResource(R.string.settings_clock_backdrop_title),
                subtitle = stringResource(R.string.settings_clock_backdrop_note),
                checked = appearance.clockBackdrop,
                onCheckedChange = { show ->
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(clockBackdrop = show)
                        )
                    )
                }
            )
            ListRowDivider()
            ListImageRow(
                title = stringResource(R.string.settings_background_title_main),
                selected = !appearance.mainBackgroundUri.isNullOrBlank(),
                subtitle = stringResource(R.string.settings_background_note),
                onPick = { onPickImage(AppearanceImageSlot.MAIN) },
                onClear = {
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(mainBackgroundUri = null)
                        )
                    )
                }
            )
            ListRowDivider()
            ListImageRow(
                title = stringResource(R.string.settings_background_title_panel),
                selected = !appearance.panelBackgroundUri.isNullOrBlank(),
                subtitle = stringResource(R.string.settings_background_note),
                onPick = { onPickImage(AppearanceImageSlot.PANEL) },
                onClear = {
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(panelBackgroundUri = null)
                        )
                    )
                }
            )
            ListRowDivider()
            ListImageRow(
                title = stringResource(R.string.settings_background_title_transition),
                selected = !transitionUri.isNullOrBlank(),
                subtitle = stringResource(R.string.settings_background_note),
                onPick = { onPickImage(AppearanceImageSlot.TRANSITION) },
                onClear = {
                    // 新字段与任务 13 的旧字段一起清，避免旧过渡页仍显示上一张图
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(
                                transitionBackgroundUri = null
                            ),
                            transition = form.settings.transition.copy(imageUri = null)
                        )
                    )
                }
            )
            ListRowDivider()
            ListScrimRow(
                value = appearance.scrimPercent,
                onValueChange = { percent ->
                    form.commit(
                        form.settings.copy(
                            appearance = form.settings.appearance.copy(scrimPercent = percent)
                        )
                    )
                }
            )
            // 任务 90JI：悬浮窗网格从原「悬浮窗几何」组搬进「外观」页最后一行。
            // 取值 4–48、校验、写盘（gridSizeDp）一个字没改，只是换了位置。
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_grid),
                value = form.text(TextFieldId.GRID_SIZE),
                onValueChange = { form.onTextChange(TextFieldId.GRID_SIZE, it) },
                error = form.error(TextFieldId.GRID_SIZE),
                hint = stringResource(R.string.settings_hint_grid),
                keyboardType = KeyboardType.Number
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：唤醒
    // ------------------------------------------------------------------

    /**
     * 唤醒参数：就绪端口 / 唤醒 MAC / 广播地址（§12 第 2、3 行）。
     *
     * 任务 90JI：这三项都不常改，所以放在「桌搭」页的下半部分；
     * 行序按「改到的概率」排 —— 先就绪端口（换电脑可能要改），再 MAC，最后广播地址。
     * 控件与校验（含 MAC 失焦归一）保持原样。
     */
    @Composable
    private fun WakeSection(form: SettingsForm) {
        ListSectionCard(title = stringResource(R.string.settings_group_wake)) {
            ListTextField(
                label = stringResource(R.string.settings_label_ready_port),
                value = form.text(TextFieldId.READY_PORT),
                onValueChange = { form.onTextChange(TextFieldId.READY_PORT, it) },
                error = form.error(TextFieldId.READY_PORT),
                hint = stringResource(R.string.settings_hint_ready_port),
                keyboardType = KeyboardType.Number
            )
            ListRowDivider()
            val macRaw = form.text(TextFieldId.WOL_MAC)
            val normalized = (normalizeMac(macRaw) as? ParseResult.Ok)?.value
            ListTextField(
                label = stringResource(R.string.settings_label_wol_mac),
                value = macRaw,
                onValueChange = { form.onTextChange(TextFieldId.WOL_MAC, it) },
                error = form.error(TextFieldId.WOL_MAC),
                hint = if (normalized != null && normalized != macRaw && macRaw.isNotBlank()) {
                    stringResource(R.string.settings_hint_mac_saved, normalized)
                } else {
                    stringResource(R.string.settings_hint_mac)
                },
                // 失焦时把输入框也换成统一的冒号格式，避免「存的」和「看的」不一致
                onFocusLost = { form.normalize(TextFieldId.WOL_MAC) }
            )
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_wol_broadcast),
                value = form.text(TextFieldId.WOL_BROADCAST),
                onValueChange = { form.onTextChange(TextFieldId.WOL_BROADCAST, it) },
                error = form.error(TextFieldId.WOL_BROADCAST),
                hint = stringResource(R.string.settings_hint_broadcast),
                keyboardType = KeyboardType.Uri
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：桌搭
    // ------------------------------------------------------------------

    /**
     * 桌宠卡（任务 90JI 从原「桌搭」组拆出来，放进「常用」页第一张卡之后）。
     *
     * 任务 90JO：原先的「前台应用 / 后台应用」两行已**整组不渲染**（不是置灰），
     * 同一位置改放桌宠（一行选应用 + 状态提示）。
     * 这里只多包一层 [ListSectionCard]，卡片里的内容一行未改。
     */
    @Composable
    private fun PetSection(form: SettingsForm, onPickPet: () -> Unit) {
        // 任务 90JI：卡头留空 —— 卡里第一行就是「桌宠应用」，再写一遍卡头等于重复
        ListSectionCard(title = null) {
            PetControl(form = form, onPickPet = onPickPet)
        }
    }

    /**
     * 过渡动画卡（任务 90JI 从原「桌搭」组拆出来，是「常用」页最后一张卡）。
     *
     * 标题 / 副标题 / 动效 / 时长四行，取值、校验、写盘逻辑原样不动。
     */
    @Composable
    private fun TransitionSection(form: SettingsForm) {
        val t = LocalTokens.current

        ListSectionCard(title = stringResource(R.string.settings_label_transition)) {
            ListTextField(
                label = stringResource(R.string.settings_label_transition_title),
                value = form.text(TextFieldId.TRANSITION_TITLE),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_TITLE, it) },
                error = form.error(TextFieldId.TRANSITION_TITLE),
                hint = null
            )
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_transition_subtitle),
                value = form.text(TextFieldId.TRANSITION_SUBTITLE),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_SUBTITLE, it) },
                error = form.error(TextFieldId.TRANSITION_SUBTITLE),
                hint = null
            )
            ListRowDivider()
            Text(
                text = stringResource(R.string.settings_label_transition_effect),
                modifier = Modifier.padding(top = Tokens.Space.md),
                style = ListBodyStyle,
                color = t.inkSecondary
            )
            ListChipRow(
                options = TransitionEffect.entries.map { it.value to it.label },
                selectedValue = TransitionEffect.fromValue(form.settings.transition.effect).value,
                onSelect = { value ->
                    if (value != null) {
                        form.commit(
                            form.settings.copy(
                                transition = form.settings.transition.copy(effect = value)
                            )
                        )
                    }
                }
            )
            ListRowDivider()
            ListTextField(
                label = stringResource(R.string.settings_label_transition_duration),
                value = form.text(TextFieldId.TRANSITION_DURATION_MS),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_DURATION_MS, it) },
                error = form.error(TextFieldId.TRANSITION_DURATION_MS),
                hint = stringResource(R.string.settings_hint_transition_duration),
                keyboardType = KeyboardType.Number
            )
        }
    }

    /**
     * 桌宠：只有一行「桌宠应用」（任务 90JO 第二轮）。
     *
     * 使用者 2026-11-29 拍板：**桌宠跟随桌搭模式，不再有手动开关**。
     * 所以这里只负责「选哪个应用」+ 状态提示；显示 / 隐藏由状态机在进 / 出桌搭时
     * 自动调用 `PetModeActions`（见 `ModeController.syncPet`）：
     * - 进桌搭：未运行先启动，已运行只切权限；
     * - 离开桌搭：只收悬浮窗权限，不杀进程。
     *
     * 这里仍然提前读出「应用名 / 是否安装 / 有没有 root」，只是为了把问题**提前告诉用户**，
     * 不再提供任何点击动作；所有 root 命令都在 PetOverlayController 内部切到 IO。
     */
    @Composable
    private fun PetControl(form: SettingsForm, onPickPet: () -> Unit) {
        val context = LocalContext.current
        val t = LocalTokens.current
        val controller = remember { PetOverlayController(context) }
        val pkg = form.settings.petPackage.trim()

        var status by remember { mutableStateOf<PetStatus?>(null) }

        // 包名一变（首次进页 / 从选择器返回）就重新读：应用名、是否安装、root
        LaunchedEffect(pkg) {
            status = withContext(Dispatchers.IO) {
                val installed = controller.isInstalled(pkg)
                PetStatus(
                    label = if (pkg.isBlank()) "" else controller.appLabel(pkg),
                    installed = installed,
                    root = controller.isRootAvailable()
                )
            }
        }

        val current = status
        val state = petTargetState(pkg, current?.installed == true)
        val reason: String? = when {
            state == PetTargetState.NOT_SELECTED -> stringResource(R.string.settings_pet_not_selected)
            // 先判「还没读到」：这时 installed 还是 false，不能误显示成「未安装」
            current == null -> stringResource(R.string.settings_pet_loading)
            state == PetTargetState.NOT_INSTALLED ->
                stringResource(R.string.settings_pet_not_installed, pkg)
            current.root == false -> stringResource(R.string.settings_pet_no_root)
            else -> null
        }

        ListNavRow(
            title = stringResource(R.string.settings_label_pet),
            value = when {
                pkg.isBlank() -> NONE_VALUE
                current == null -> stringResource(R.string.settings_pet_loading)
                else -> current.label + "（" + pkg + "）"
            },
            subtitle = stringResource(R.string.settings_hint_pet),
            onClick = onPickPet,
            valueHighlighted = pkg.isNotBlank()
        )
        ListNote(
            text = reason ?: stringResource(R.string.settings_pet_follow_note),
            color = if (reason != null) t.warning else t.inkSecondary
        )
    }
    // ------------------------------------------------------------------
    // 分组：联动
    // ------------------------------------------------------------------

    /** 联动：四个开关（§12 第 6–9 行）。 */
    @Composable
    private fun LinkSection(form: SettingsForm) {
        ListSectionCard(title = stringResource(R.string.settings_group_link)) {
            val settings = form.settings
            ListSwitchRow(
                title = stringResource(R.string.settings_switch_auto_enter),
                subtitle = stringResource(R.string.settings_switch_auto_enter_note),
                checked = settings.autoEnterDeskOnBoot,
                onCheckedChange = { form.commit(settings.copy(autoEnterDeskOnBoot = it)) }
            )
            ListRowDivider()
            ListSwitchRow(
                title = stringResource(R.string.settings_switch_auto_exit),
                subtitle = stringResource(R.string.settings_switch_auto_exit_note),
                checked = settings.autoExitDeskOnShutdown,
                onCheckedChange = { form.commit(settings.copy(autoExitDeskOnShutdown = it)) }
            )
            ListRowDivider()
            ListSwitchRow(
                title = stringResource(R.string.settings_switch_manual_wake),
                subtitle = stringResource(R.string.settings_switch_manual_wake_note),
                checked = settings.enterDeskAfterManualWake,
                onCheckedChange = { form.commit(settings.copy(enterDeskAfterManualWake = it)) }
            )
            ListRowDivider()
            ListSwitchRow(
                title = stringResource(R.string.settings_switch_screen_on),
                subtitle = stringResource(R.string.settings_switch_screen_on_note),
                checked = settings.autoShowPanelOnScreenOn,
                onCheckedChange = { form.commit(settings.copy(autoShowPanelOnScreenOn = it)) }
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：日志
    // ------------------------------------------------------------------

    /** 日志：缓冲条数（§12 第 11 行）+ 进入日志页。 */
    @Composable
    private fun LogSection(form: SettingsForm, onOpenLog: () -> Unit) {
        ListSectionCard(title = stringResource(R.string.settings_group_log)) {
            ListTextField(
                label = stringResource(R.string.settings_label_log_buffer),
                value = form.text(TextFieldId.LOG_BUFFER_SIZE),
                onValueChange = { form.onTextChange(TextFieldId.LOG_BUFFER_SIZE, it) },
                error = form.error(TextFieldId.LOG_BUFFER_SIZE),
                hint = stringResource(R.string.settings_hint_log_buffer),
                keyboardType = KeyboardType.Number
            )
            ListRowDivider()
            ListNavRow(
                title = stringResource(R.string.settings_open_log_page),
                value = stringResource(R.string.settings_open_log_page_value),
                subtitle = stringResource(R.string.settings_open_log_page_note),
                onClick = onOpenLog
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：保活（任务 15）
    // ------------------------------------------------------------------

    /**
     * 保活四道门（任务 15 第 1 条）。
     *
     * 五块内容：
     * 1. 电池优化白名单：能读到真实状态（PowerManager），已加入显示「已加入」；未加入才给按钮，
     *    且只在用户点击时才拉系统对话框（硬性要求：不许反复弹）；
     * 2. 自启动管理：先探厂商页（小米 / 华为 / OPPO / vivo …），探不到就把中文路径常驻显示；
     * 3. 后台弹出界面（HyperOS 特有）：给说明 + 权限编辑页入口；
     * 4. 省电策略 = 无限制：同上；
     * 5. 前台服务复查：dataSync / START_STICKY / 重建路径，三项代码里能自证，直接显示结论。
     *
     * 状态刷新：父级把 onResume 的计数器传进来，tick 一变就重新读一次（withContext(IO)）。
     */
    @Composable
    private fun KeepAliveSection(tick: Int) {
        val context = LocalContext.current
        val t = LocalTokens.current
        var status by remember { mutableStateOf<KeepAlive.Status?>(null) }

        LaunchedEffect(tick) {
            // PackageManager 查询与 PowerManager 调用都放 IO：设置页首帧不会因此掉帧
            status = withContext(Dispatchers.IO) { KeepAlive.snapshot(context) }
        }
        val current = status

        ListSectionCard(title = "保活（四道门）", subtitle = current?.romLabel) {
            // ① 电池优化白名单：状态是官方读得到的，照实显示
            KeepAliveDoorRow(
                title = "电池优化白名单",
                status = when (current?.batteryWhitelisted) {
                    true -> KeepAlive.TEXT_BATTERY_DONE
                    false -> KeepAlive.TEXT_BATTERY_MISSING
                    null -> "读取中…"
                },
                statusColor = when (current?.batteryWhitelisted) {
                    true -> t.accent
                    false -> t.warning
                    null -> t.inkSecondary
                },
                subtitle = KeepAlive.TEXT_BATTERY_WHY,
                actionText = if (current != null && !current.batteryWhitelisted) {
                    KeepAlive.TEXT_BATTERY_ACTION
                } else {
                    null
                },
                onAction = { KeepAlive.requestBatteryWhitelist(context) }
            )
            ListRowDivider()

            // ② 自启动管理：探到厂商页就显示"可跳转：小米 / HyperOS"，探不到就显示手动说明
            val autoStartStatus = when {
                current == null -> "读取中…"
                current.autoStartLabel != null -> KeepAlive.TEXT_AUTOSTART_FOUND + current.autoStartLabel
                else -> KeepAlive.TEXT_AUTOSTART_NOT_FOUND
            }
            KeepAliveDoorRow(
                title = "自启动管理",
                status = autoStartStatus,
                statusColor = if (current?.autoStartLabel != null) t.accent else t.warning,
                subtitle = null,
                actionText = KeepAlive.TEXT_AUTOSTART_ACTION,
                onAction = { KeepAlive.openAutoStartSettings(context) }
            )
            if (current != null && current.autoStartLabel == null) {
                // 跳不过去时把路径常驻显示：一闪而过的 Toast 记不住四家 ROM 的路径
                ListNote(text = KeepAlive.TEXT_AUTOSTART_MANUAL, color = t.inkSecondary)
            }
            ListRowDivider()

            // ③ 后台弹出界面（HyperOS 特有）
            KeepAliveDoorRow(
                title = KeepAlive.TEXT_BG_POPUP_TITLE,
                status = "需手动确认",
                statusColor = t.warning,
                subtitle = KeepAlive.TEXT_BG_POPUP_DESC + "\n" + KeepAlive.TEXT_BG_POPUP_PATH,
                actionText = KeepAlive.TEXT_EDITOR_ACTION,
                onAction = { KeepAlive.openPermissionEditor(context) }
            )
            ListRowDivider()

            // ④ 省电策略 = 无限制
            KeepAliveDoorRow(
                title = KeepAlive.TEXT_POWER_TITLE,
                status = "需手动确认",
                statusColor = t.warning,
                subtitle = KeepAlive.TEXT_POWER_DESC + "\n" + KeepAlive.TEXT_POWER_PATH,
                actionText = "打开应用信息页",
                onAction = { KeepAlive.openAppDetails(context) }
            )
            ListRowDivider()

            // ⑤ 前台服务复查：这三条是代码事实（Manifest + onStartCommand），不需要用户操作
            ListReadOnlyRow(title = "前台服务类型", value = "dataSync", tag = "已确认")
            ListReadOnlyRow(title = "被杀后重建", value = "START_STICKY", tag = "已确认")
            ListNote(text = KeepAlive.TEXT_SERVICE_CHECK)
        }
    }

    /**
     * 一行「门」：标题 + 右侧状态 + 说明 + 可选按钮。
     *
     * 为什么不用 SettingNavRow：那个右侧固定是「选择 ›」，而这里四道门的按钮文案各不相同，
     * 状态还要按颜色区分（已加入=蓝、未加入 / 需手动=琥珀）。
     */
    @Composable
    private fun KeepAliveDoorRow(
        title: String,
        status: String,
        statusColor: Color,
        subtitle: String?,
        actionText: String?,
        onAction: () -> Unit
    ) {
        val t = LocalTokens.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Tokens.Space.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = ListRowTitleStyle,
                    color = t.ink
                )
                Text(
                    text = status,
                    style = ListBodyStyle,
                    color = statusColor
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = ListBodyStyle,
                    color = t.inkSecondary
                )
            }
            if (actionText != null) {
                ListTextButton(text = actionText, onClick = onAction)
            }
        }
    }

    // ------------------------------------------------------------------
    // 分组：Debug
    // ------------------------------------------------------------------

    /**
     * Debug 分组（§12 第 14–20 行 / §17.3），任务 90JI 收进「高级」页并**默认折叠**。
     *
     * 三重门一层不少：
     * 1. 整组只在版本号 7 连点解锁后才出现（[DevOptions.unlocked]）；
     * 2. 出现后默认是收起状态，点折叠头右侧的「展开」才看到内容（用户拍板）；
     * 3. 总开关默认关闭，关闭时 6 个子项一律不显示。
     *
     * 6 个子项都写进已存在的 DebugConfig 字段，不新增任何数据模型字段。
     */
    @Composable
    private fun DebugSection(form: SettingsForm, expanded: Boolean, onToggle: () -> Unit) {
        ListSectionCard(
            title = stringResource(R.string.settings_group_debug),
            subtitle = stringResource(R.string.settings_debug_unlocked_badge)
        ) {
            val t = LocalTokens.current
            val debug = form.settings.debug
            // 折叠头：整行可点，右侧按钮文字跟着展开状态换；值用次要色（它是状态，不是按钮）
            ListNavRow(
                title = stringResource(R.string.settings_debug_fold_title),
                value = stringResource(
                    if (expanded) {
                        R.string.settings_debug_fold_value_expanded
                    } else {
                        R.string.settings_debug_fold_value_collapsed
                    }
                ),
                subtitle = stringResource(R.string.settings_debug_fold_note),
                onClick = onToggle,
                valueHighlighted = false,
                actionText = stringResource(
                    if (expanded) {
                        R.string.settings_debug_fold_collapse
                    } else {
                        R.string.settings_debug_fold_expand
                    }
                )
            )
            if (!expanded) {
                return@ListSectionCard
            }
            ListRowDivider()
            ListSwitchRow(
                title = stringResource(R.string.settings_debug_master),
                subtitle = stringResource(R.string.settings_debug_master_note),
                checked = debug.enabled,
                onCheckedChange = { enabled ->
                    form.commit(form.settings.copy(debug = debug.copy(enabled = enabled)))
                }
            )
            // 任务 14 的最小破例：Debug 只读页入口。总开关关闭时按钮置灰并显示原因。
            ListRowDivider()
            Text(
                text = "打开 Debug 面板",
                modifier = Modifier.padding(top = Tokens.Space.md),
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = if (debug.enabled) {
                    "查看当前状态与事件流（只读）"
                } else {
                    "Debug 模式未开启"
                },
                style = ListBodyStyle,
                color = if (debug.enabled) t.inkSecondary else t.disabled
            )
            ListTextButton(
                text = "打开",
                enabled = debug.enabled,
                trailingChevron = true,
                onClick = {
                    startActivity(Intent(this@SettingsActivity, DebugActivity::class.java))
                },
                modifier = Modifier.align(Alignment.End)
            )
            if (!debug.enabled) {
                ListNote(text = stringResource(R.string.settings_debug_children_hidden))
            } else {
                ListRowDivider()
                ListSwitchRow(
                    title = stringResource(R.string.settings_debug_verbose),
                    subtitle = stringResource(R.string.settings_debug_verbose_note),
                    checked = debug.verboseLog,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(verboseLog = it)))
                    }
                )
                ListRowDivider()
                ListSwitchRow(
                    title = stringResource(R.string.settings_debug_overlay),
                    subtitle = stringResource(R.string.settings_debug_overlay_note),
                    checked = debug.showDebugOverlay,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(showDebugOverlay = it)))
                    }
                )
                ListRowDivider()
                ListSwitchRow(
                    title = stringResource(R.string.settings_debug_mock_perf),
                    subtitle = stringResource(R.string.settings_debug_mock_perf_note),
                    checked = debug.mockPerfData,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(mockPerfData = it)))
                    }
                )
                ListRowDivider()
                Text(
                    text = stringResource(R.string.settings_debug_mock_state),
                    modifier = Modifier.padding(top = Tokens.Space.md),
                    style = ListRowTitleStyle,
                    color = t.ink
                )
                Text(
                    text = stringResource(R.string.settings_debug_mock_state_note),
                    style = ListBodyStyle,
                    color = t.inkSecondary
                )
                ListChipRow(
                    options = MockPcState.entries.map { it.value to it.label },
                    selectedValue = debug.mockPcState,
                    onSelect = { value ->
                        form.commit(form.settings.copy(debug = debug.copy(mockPcState = value)))
                    }
                )
                ListRowDivider()
                ListSwitchRow(
                    title = stringResource(R.string.settings_debug_skip_wol),
                    subtitle = stringResource(R.string.settings_debug_skip_wol_note),
                    checked = debug.skipWolProbe,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(skipWolProbe = it)))
                    }
                )
                ListRowDivider()
                ListSwitchRow(
                    title = stringResource(R.string.settings_debug_ws_raw),
                    subtitle = stringResource(R.string.settings_debug_ws_raw_note),
                    checked = debug.logWsMessages,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(logWsMessages = it)))
                    }
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 分组：90JD2 方向锚点实验（只验证，不实现）
    // ------------------------------------------------------------------

    /**
     * 任务 90JD2：0×0 方向锚点窗口实验入口。
     *
     * 三条约束写死在这里，避免以后有人「顺手」把它变成正式功能：
     * 1. **只在 debug 包出现**：调用点前面有 `OrientationAnchorProbe.isAvailable()`，
     *    release 变体里那是空壳对象，恒返回 false；
     * 2. **一次性**：点一下跑一轮（约 46 秒），跑完自动摘掉全部实验窗口，没有常驻开关；
     * 3. **不碰系统设置**：只加两个悬浮窗（0×0 锚点 + 顶部横幅），结束 removeView 即复原。
     *
     * 结果不显示在界面上（界面只显示一句「看 logcat」），因为要的是**原始记录**：
     * 用 `adb logcat -s OrientationAnchorProbe` 抓全量，贴进报告，不做二次加工。
     */
    @Composable
    private fun OrientationProbeSection() {
        val t = LocalTokens.current
        val context = LocalContext.current
        // 按钮状态以探针自己的真实状态为准，每 500ms 轮询一次。
        // 为什么不用「点一下置 true」这种本地状态：一轮跑完、或者页面因转屏被重建之后，
        // 本地状态不会自己复位，按钮就会一直停在禁用态（真机踩到过，点不动）。
        var running by remember { mutableStateOf(OrientationAnchorProbe.isRunning()) }
        LaunchedEffect(Unit) {
            while (true) {
                running = OrientationAnchorProbe.isRunning()
                delay(500L)
            }
        }

        // 这里**故意不写**「离开页面就 stop()」。
        // 原因（真机踩过）：实验本身会让屏幕转向，而 SettingsActivity 没有声明 configChanges，
        // 转屏会把 Activity 销毁重建 —— 一旦 onDispose 里去 stop()，实验就会在第一次转屏时被自己取消，
        // 永远测不出「转过去之后还稳不稳」。探针自己带 46 秒上限，到点必摘窗口，不会长期残留。

        ListSectionCard(
            title = stringResource(R.string.settings_probe_group_title),
            subtitle = stringResource(R.string.settings_probe_group_badge)
        ) {
            ListNote(text = stringResource(R.string.settings_probe_hint))
            ListRowDivider()
            Text(
                text = stringResource(R.string.settings_probe_title),
                modifier = Modifier.padding(top = Tokens.Space.md),
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = if (running) {
                    stringResource(R.string.settings_probe_running)
                } else {
                    stringResource(R.string.settings_probe_subtitle)
                },
                style = ListBodyStyle,
                color = t.inkSecondary
            )
            ListTextButton(
                text = stringResource(R.string.settings_probe_action),
                enabled = !running,
                onClick = {
                    // 悬浮窗要求调用方在前台：这里就是设置页（前台 Activity），符合 OverlayHost 的约定
                    if (OrientationAnchorProbe.start(context)) {
                        // 立刻同步一次，避免这会儿还显示可点
                        running = true
                    } else {
                        Toast.makeText(
                            context,
                            R.string.settings_probe_busy,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                modifier = Modifier.align(Alignment.End)
            )
            ListNote(text = stringResource(R.string.settings_probe_logcat))
        }
    }

    // ------------------------------------------------------------------
    // 底部：保存状态 + 版本号
    // ------------------------------------------------------------------

    /** 保存状态行：正在保存 / 已保存 HH:mm:ss / 保存失败（红字）。 */
    @Composable
    private fun SaveStateRow(saveState: SaveState) {
        val t = LocalTokens.current
        when (saveState) {
            is SaveState.Idle -> Unit
            is SaveState.Saving -> Text(
                text = stringResource(R.string.settings_save_saving),
                style = ListBodyStyle,
                color = t.inkSecondary
            )

            // 14sp 粗体 = DESIGN 的「大字」档（≥14sp 且粗体），浅色下 success 也过 3:1
            is SaveState.Saved -> Text(
                text = stringResource(R.string.settings_save_saved, formatClock(saveState.at)),
                style = ListBodyStyle,
                fontWeight = FontWeight.Bold,
                color = t.success
            )

            is SaveState.Failed -> Text(
                text = saveState.reason,
                style = ListBodyStyle,
                color = t.danger
            )
        }
    }

    /**
     * 底部版本号：连点 7 次解锁开发者选项。
     *
     * 与主面板版本号的 5 连点没有冲突：那个手势在主面板上、且只在 debug 构建里跑悬浮窗自检；
     * 本页的 7 连点是解锁入口，两处不在同一个控件上，点 7 下也只会触发这里。
     */
    @Composable
    private fun VersionFooter(tapHint: String?, unlocked: Boolean, onTap: () -> Unit) {
        val t = LocalTokens.current
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 用 TextButton 而不是给 Text 加 clickable：
            // 1. 命中区域由按钮保证（整个宽度、40dp 高），不会因为行高浮动点不中；
            // 2. 无障碍服务也能把它识别成可点击控件。
            TextButton(
                onClick = onTap,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.settings_version_footer, BuildConfig.VERSION_NAME),
                    style = ListCaptionStyle,
                    color = t.inkSecondary,
                    textAlign = TextAlign.Center
                )
            }
            if (unlocked) {
                Text(
                    text = stringResource(R.string.settings_unlocked_tag),
                    style = ListCaptionStyle,
                    color = t.accent,
                    textAlign = TextAlign.Center
                )
            } else if (tapHint != null) {
                Text(
                    text = tapHint,
                    style = ListCaptionStyle,
                    color = t.warning,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    companion object {

        /** 日志 tag：adb logcat -s SettingsActivity。 */
        const val TAG: String = "SettingsActivity"

        /**
         * 一级页在「每页一个滚动位置」那张表里的键（任务 90JI）。
         *
         * 二级页用枚举名当键，一级页没有枚举，所以单独给一个不会与枚举名撞车的字符串。
         */
        const val SCROLL_KEY_INDEX: String = "SettingsIndex"

        /** 「已保存 18:45:05」里的时间部分。 */
        private fun formatClock(at: Long): String {
            val format = SimpleDateFormat("HH:mm:ss", Locale.CHINA)
            return format.format(Date(at))
        }

        /**
         * 取应用名；取不到就返回包名（绝不因为查不到而崩）。
         *
         * 必须在 IO 线程调用：getApplicationInfo 会走 PackageManager，读资源可能碰磁盘。
         */
        internal fun appLabel(context: android.content.Context, pkg: String): String = try {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (e: Exception) {
            pkg
        }
    }
}

/**
 * 设置表单：界面上「正在编辑的那一份配置」。
 *
 * 三条规则：
 * 1. 文本输入框的原始文本单独存在 texts 里，哪怕校验不通过也不回退 —— 否则用户
 *    输入 192.168.1. 的瞬间内容会被吞掉；
 * 2. 只有 applyTextField 判定合法时，才把新配置放进 settings 并调 onCommit；
 * 3. normalize 在输入框失焦时把内容换成规范化后的值（主要给 MAC 用）。
 */
private class SettingsForm(
    initial: AppSettings,
    private val onCommit: (AppSettings) -> Unit
) {

    /** 当前已提交（或即将提交）的配置。界面读取它显示开关、候选项。 */
    var settings by mutableStateOf(initial)
        private set

    private val texts = mutableStateMapOf<TextFieldId, String>()

    private val errors = mutableStateMapOf<TextFieldId, String?>()

    /**
     * 每个输入框「开始编辑之前」的那一份配置。
     *
     * 为什么需要它：输入 99999 的过程中会经过 9 / 99 / 999 / 9999 这些**合法**的中间值，
     * 它们会被 500ms 防抖写进磁盘；等到第 5 位变成非法值时，磁盘上已经留下一个用户并不想要的 9999。
     * 所以一旦变非法，就把这个字段回滚到聚焦前的值，保证「非法输入 = 不保存」。
     */
    private val baselines = mutableStateMapOf<TextFieldId, AppSettings>()


    /** 输入框应该显示的文本：用户改过就用改过的，否则用已保存的值。 */
    fun text(id: TextFieldId): String = texts[id] ?: id.readFrom(settings)

    /** 这个字段当前的行内错误（null 表示没有错误）。 */
    fun error(id: TextFieldId): String? = errors[id]

    /** 输入框内容变化：先记住原文，再校验；合法才提交。 */
    fun onTextChange(id: TextFieldId, raw: String) {
        texts[id] = raw
        // 这一轮编辑的第一次击键：此刻 settings 还是编辑前的值，正好当回滚基线
        if (!baselines.containsKey(id)) baselines[id] = settings
        when (val update = applyTextField(id, raw, settings)) {
            is FieldUpdate.Ok -> {
                errors.remove(id)
                settings = update.settings
                onCommit(update.settings)
            }

            is FieldUpdate.Invalid -> {
                errors[id] = update.error
                // 非法输入绝不落盘：把这一项回滚到聚焦前的值（输入框里仍保留用户敲的内容 + 红字）
                val baseline = baselines[id]
                if (baseline != null) {
                    val restored = copyFieldValue(id, baseline, settings)
                    if (restored != settings) {
                        settings = restored
                        onCommit(restored)
                    }
                    // 回滚后这一轮编辑就结束了：下次再改要重新取基线，
                    // 否则会一直回滚到很久以前那次编辑前的值
                    baselines.remove(id)
                }
            }
        }
    }

    /** 失焦时把输入框内容换成规范化值（MAC 的 AA-BB-… → AA:BB:…）。 */
    fun normalize(id: TextFieldId) {
        // 这一次编辑结束，下次聚焦要重新取基线
        baselines.remove(id)
        // 还带着错误就别动：用户正在改，替换成旧值会让他没法继续输入
        if (errors[id] != null) return
        texts[id] = id.readFrom(settings)
    }

    /** 非文本控件（开关、候选项）的提交入口。 */
    fun commit(newSettings: AppSettings) {
        if (newSettings == settings) return
        settings = newSettings
        onCommit(newSettings)
    }

    /** 从外部（应用选择器返回后）刷新整份表单：清掉所有文本覆盖与错误。 */
    fun reloadFrom(newSettings: AppSettings) {
        texts.clear()
        errors.clear()
        baselines.clear()
        settings = newSettings
    }
}

/**
 * 桌宠分组的只读快照（任务 90JO）。
 *
 * label = 应用名；installed = 是否已安装；root = root 是否可用。
 * 全部在 IO 线程读好后一次性交给界面，避免 Compose 每帧都去查 PackageManager。
 */
private data class PetStatus(
    val label: String,
    val installed: Boolean,
    val root: Boolean
)

// ---------------------------------------------------------------------------
// 任务 23：四个列表页共用的新视觉
//
// 为什么放在本文件而不是 CommonUi.kt：CommonUi.kt 是 22/24 两组共用的只读边界，
// 本任务不许改；它内部的颜色固定取 Tokens.Light，套上深色主题会出现半页发白。
// 所以这里放一套跟随 LocalTokens 的等价组件，只给设置 / 应用选择 / 日志 / Debug 四页用。
// 旧 CommonUi 组件在本组四页里已不再调用，其他文件仍可继续使用，互不影响。
// ---------------------------------------------------------------------------

/** 分组标题：16sp 粗体；按 DESIGN 的字阶规则，16sp 及以下一律系统字体。 */
internal val ListGroupTitleStyle = TextStyle(
    fontSize = Tokens.Font.bodyLarge,
    lineHeight = Tokens.Font.bodyLarge * Tokens.Font.lineHeightNormal,
    fontWeight = FontWeight.Bold
)

/** 行标题：16sp；按钮与主要说明同档。 */
internal val ListRowTitleStyle = TextStyle(
    fontSize = Tokens.Font.bodyLarge,
    lineHeight = Tokens.Font.bodyLarge * Tokens.Font.lineHeightNormal,
    fontWeight = FontWeight.Medium
)

/** 正文：14sp、行高 ×1.6。 */
internal val ListBodyStyle = TextStyle(
    fontSize = Tokens.Font.body,
    lineHeight = Tokens.Font.body * Tokens.Font.lineHeightNormal
)

/** 说明 / 脚注：12sp、行高 ×1.8（长说明优先可读性）。 */
internal val ListCaptionStyle = TextStyle(
    fontSize = Tokens.Font.caption,
    lineHeight = Tokens.Font.caption * Tokens.Font.lineHeightRelaxed
)

/**
 * 顶部返回栏：与旧 ScreenTopBar 的结构一致，但颜色全部跟随 LocalTokens。
 * 标题用 20sp 标题档（霞鹜文楷）。
 *
 * 返回按钮在任务 25 从「← 返回」文本换成任务 22 的 [BackIcon]：
 * 四个列表页与主面板、悬浮面板现在共用同一套 Canvas 图标，不再出现
 * 「有的地方是画出来的箭头、有的地方是字符箭头」的两套视觉。
 * 触摸框仍是 44dp（DESIGN.md §六），左槽位仍占 88dp 保证标题居中。
 */
@Composable
internal fun ListTopBar(title: String, onBack: () -> Unit) {
    val t = LocalTokens.current
    Surface(color = t.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // 任务 90JJ：Surface 从屏幕最顶上开始画，所以顶栏的面色会一直铺到状态栏底下；
                // 这里再让开状态栏与刘海的内缝。两个内缝在同一条链上，重叠部分只算一次。
                .statusBarsPadding()
                .displayCutoutPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = Tokens.Space.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.width(88.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(Tokens.Radius.sm))
                            .clickable(role = Role.Button, onClick = onBack)
                            .semantics { contentDescription = "返回" },
                        contentAlignment = Alignment.Center
                    ) {
                        // 图标自身是装饰：按钮已经有「返回」描述，避免读屏念两遍
                        BackIcon(color = t.accent, contentDescription = null)
                    }
                }
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = TitleTextStyle,
                    color = t.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // 右侧占位与左侧按钮同宽，标题才会落在屏幕正中
                Spacer(modifier = Modifier.width(88.dp))
            }
            HorizontalDivider(thickness = 1.dp, color = t.line)
        }
    }
}

/**
 * 一个设置分组：组标题在卡片外，卡片 16dp 圆角 + 1dp 描边。
 * 组内行由调用方用 [ListRowDivider] 分隔。
 */
@Composable
internal fun ListSectionCard(
    title: String? = null,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val t = LocalTokens.current
    Column(modifier = Modifier.fillMaxWidth()) {
        if (title != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = ListGroupTitleStyle,
                    color = t.ink
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.width(Tokens.Space.sm))
                    Surface(
                        color = t.warningSoft,
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    ) {
                        Text(
                            text = subtitle,
                            modifier = Modifier.padding(
                                horizontal = Tokens.Space.sm,
                                vertical = Tokens.Space.xs
                            ),
                            style = ListCaptionStyle,
                            color = t.warning
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(Tokens.Space.sm))
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(Tokens.Radius.lg),
            color = t.surface,
            border = BorderStroke(1.dp, t.line)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = Tokens.Space.lg,
                        vertical = Tokens.Space.xs
                    ),
                content = content
            )
        }
    }
}

/** 组内两行之间的 1dp 分隔线。 */
@Composable
internal fun ListRowDivider() {
    HorizontalDivider(thickness = 1.dp, color = LocalTokens.current.line)
}

/**
 * 一行文本输入：OutlinedTextField，圆角 8dp，聚焦色用 accent。
 *
 * 参数与旧 SettingTextField 完全一致，业务侧只换了名字与配色。
 */
@Composable
internal fun ListTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    onFocusLost: (() -> Unit)? = null
) {
    val t = LocalTokens.current
    // 自己记「上一帧有没有焦点」：onFocusChanged 只给当前状态，判断「刚失焦」要靠前一帧
    var hadFocus by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Tokens.Space.xs)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(text = label, style = ListCaptionStyle) },
            singleLine = true,
            isError = error != null,
            textStyle = ListBodyStyle,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            shape = RoundedCornerShape(Tokens.Radius.md),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = t.ink,
                unfocusedTextColor = t.ink,
                errorTextColor = t.ink,
                focusedContainerColor = t.surfaceAlt,
                unfocusedContainerColor = t.surfaceAlt,
                errorContainerColor = t.surfaceAlt,
                cursorColor = t.accent,
                errorCursorColor = t.danger,
                focusedBorderColor = t.accent,
                unfocusedBorderColor = t.lineStrong,
                errorBorderColor = t.danger,
                focusedLabelColor = t.accent,
                unfocusedLabelColor = t.inkSecondary,
                errorLabelColor = t.danger,
                focusedSupportingTextColor = t.inkSecondary,
                unfocusedSupportingTextColor = t.inkSecondary,
                errorSupportingTextColor = t.danger
            ),
            supportingText = {
                when {
                    error != null -> Text(
                        text = error,
                        style = ListCaptionStyle,
                        color = t.danger
                    )

                    hint != null -> Text(
                        text = hint,
                        style = ListCaptionStyle,
                        color = t.inkSecondary
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    if (hadFocus && !focusState.isFocused) {
                        onFocusLost?.invoke()
                    }
                    hadFocus = focusState.isFocused
                }
        )
    }
}

/** 一行开关：标题 + 说明 + 右侧 Switch，整行至少 48dp 高。 */
@Composable
internal fun ListSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = Tokens.Space.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = ListRowTitleStyle,
                color = if (enabled) t.ink else t.disabled
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = ListBodyStyle,
                    color = if (enabled) t.inkSecondary else t.disabled
                )
            }
        }
        Spacer(modifier = Modifier.width(Tokens.Space.md))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = t.onAccent,
                checkedTrackColor = t.accentFill,
                checkedBorderColor = t.accentFill,
                uncheckedThumbColor = t.inkTertiary,
                uncheckedTrackColor = t.surfaceAlt,
                uncheckedBorderColor = t.lineStrong,
                disabledCheckedThumbColor = t.disabled,
                disabledCheckedTrackColor = t.surfaceAlt,
                disabledUncheckedThumbColor = t.disabled,
                disabledUncheckedTrackColor = t.surfaceAlt
            )
        )
    }
}

/** 一行「点进去选」的入口；右侧固定「选择 ›」。 */
@Composable
internal fun ListNavRow(
    title: String,
    value: String,
    subtitle: String?,
    onClick: () -> Unit,
    valueHighlighted: Boolean = true,
    // 右侧按钮文字：默认「选择」；扫码导入这类动作用自己的动词（任务 33）
    actionText: String = "选择"
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = Tokens.Space.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = value,
                style = ListBodyStyle,
                color = if (valueHighlighted) t.accent else t.inkSecondary
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = ListCaptionStyle,
                    color = t.inkSecondary
                )
            }
        }
        // 右侧「选择 + 右箭头」：箭头复用任务 22 的 BackIcon 旋转 180°，
        // 与主面板三点抽屉每一行的「›」是同一份绘制代码。
        ListTextButton(
            text = actionText,
            onClick = onClick,
            trailingChevron = true
        )
    }
}

/**
 * 一级页的一张入口卡（任务 90JI）：卡头是页名，卡里一行摘要 + 右侧「进入 ›」。
 *
 * 为什么单独写一个而不是直接复用 [ListNavRow]：那个组件的标题是 16sp 行标题、
 * 值在标题下面，而入口卡要的是「页名当卡头、摘要当唯一一行」，两者层级不同。
 * 内部仍然只用现有样式常量（ListBodyStyle / Tokens.Space / ListTextButton），
 * 不引入任何新字号、新颜色、新圆角。
 */
@Composable
internal fun ListEntryCard(
    title: String,
    summary: String,
    actionText: String,
    onClick: () -> Unit
) {
    val t = LocalTokens.current
    ListSectionCard(title = title) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .heightIn(min = 48.dp)
                .padding(vertical = Tokens.Space.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = summary,
                modifier = Modifier.weight(1f),
                style = ListBodyStyle,
                color = t.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(Tokens.Space.md))
            // 点这一整行与点按钮走同一个回调；按钮只是让「这里可以进」看得见
            ListTextButton(
                text = actionText,
                onClick = onClick,
                trailingChevron = true
            )
        }
    }
}

/** 一行「只看不改」的信息（预留项、Debug 状态）。 */
@Composable
internal fun ListReadOnlyRow(
    title: String,
    value: String,
    tag: String? = null,
    subtitle: String? = null,
    valueColor: Color? = null
) {
    val t = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Tokens.Space.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = ListRowTitleStyle,
                color = t.ink
            )
            if (tag != null) {
                Text(
                    text = tag,
                    style = ListCaptionStyle,
                    color = t.warning
                )
                Spacer(modifier = Modifier.width(Tokens.Space.sm))
            }
            Text(
                text = value,
                style = ListBodyStyle,
                color = valueColor ?: t.inkSecondary
            )
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = ListBodyStyle,
                color = t.inkSecondary
            )
        }
    }
}

/** 一段说明文字（分组底部、页面底部用）。 */
@Composable
internal fun ListNote(text: String, color: Color? = null) {
    val t = LocalTokens.current
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Tokens.Space.xs),
        style = ListBodyStyle,
        color = color ?: t.inkSecondary
    )
}

/** 一行可点的小标签组；窄屏横向可滚，不把第三个选项裁掉。 */
@Composable
internal fun ListChipRow(
    options: List<Pair<String?, String>>,
    selectedValue: String?,
    onSelect: (String?) -> Unit
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = Tokens.Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
    ) {
        for ((value, label) in options) {
            FilterChip(
                selected = value == selectedValue,
                onClick = { onSelect(value) },
                label = { Text(text = label, style = ListBodyStyle) },
                shape = RoundedCornerShape(Tokens.Radius.sm),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = t.surfaceAlt,
                    labelColor = t.inkSecondary,
                    selectedContainerColor = t.accentFill,
                    selectedLabelColor = t.onAccent
                )
            )
        }
    }
}

/**
 * 文字按钮：链接式动作统一用 accent；禁用 / 危险动作各用对应令牌。
 *
 * @param trailingChevron true = 文字右侧再画一个「›」。它不是字符，而是把
 *   [BackIcon] 旋转 180° 复用（同主面板抽屉每一行），这样箭头粗细、端点、
 *   深浅主题取色都只有一份实现。
 */
@Composable
internal fun ListTextButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
    trailingChevron: Boolean = false,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val contentColor = when {
        !enabled -> t.disabled
        danger -> t.danger
        else -> t.accent
    }
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = text,
                style = ListBodyStyle,
                color = contentColor
            )
            if (trailingChevron) {
                Spacer(modifier = Modifier.width(Tokens.Space.xs))
                // 纯装饰：右侧箭头不承担信息，读屏时跳过
                BackIcon(
                    color = contentColor,
                    contentDescription = null,
                    modifier = Modifier.rotate(180f),
                    visualSize = 16.dp
                )
            }
        }
    }
}

/** 主按钮：始终用 accentFill + onAccent 这一对令牌，浅色深色都过对比度。 */
@Composable
internal fun ListPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val t = LocalTokens.current
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(Tokens.Radius.md),
        colors = ButtonDefaults.buttonColors(
            containerColor = t.accentFill,
            contentColor = t.onAccent,
            disabledContainerColor = t.surfaceAlt,
            disabledContentColor = t.disabled
        )
    ) {
        Text(text = text, style = ListBodyStyle, fontWeight = FontWeight.Bold)
    }
}

/** 次按钮：1dp 强描边 + 主文色，不另发明一套灰。 */
@Composable
internal fun ListOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val t = LocalTokens.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(Tokens.Radius.md),
        border = BorderStroke(1.dp, if (enabled) t.lineStrong else t.line),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (enabled) t.ink else t.disabled,
            disabledContentColor = t.disabled
        )
    ) {
        Text(text = text, style = ListBodyStyle)
    }
}

/** 整页级提示横幅（保存失败、Debug 未开启这类）。 */
@Composable
internal fun ListInlineBanner(text: String, color: Color, background: Color) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Tokens.Radius.md),
        color = background,
        border = BorderStroke(1.dp, color)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(
                horizontal = Tokens.Space.md,
                vertical = Tokens.Space.sm
            ),
            style = ListBodyStyle,
            color = color
        )
    }
}

/** Debug 状态区的「标签 + 值」一行；长包名自动省略。 */
@Composable
internal fun ListValueRow(label: String, value: String, valueColor: Color? = null) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = Tokens.Space.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.width(118.dp),
            style = ListBodyStyle,
            color = t.inkSecondary
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = ListBodyStyle,
            fontWeight = FontWeight.Medium,
            color = valueColor ?: t.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 一行背景图：标题 + 当前状态 + 「选择图片 / 清除」。 */
@Composable
internal fun ListImageRow(
    title: String,
    selected: Boolean,
    subtitle: String,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    val t = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Tokens.Space.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = stringResource(
                    if (selected) {
                        R.string.settings_background_selected
                    } else {
                        R.string.settings_background_none
                    }
                ),
                style = ListBodyStyle,
                color = if (selected) t.accent else t.inkSecondary
            )
        }
        Text(
            text = subtitle,
            style = ListCaptionStyle,
            color = t.inkSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ListTextButton(
                text = stringResource(R.string.settings_background_pick),
                onClick = onPick
            )
            ListTextButton(
                text = stringResource(R.string.settings_background_clear),
                onClick = onClear,
                enabled = selected,
                danger = true
            )
        }
    }
}

/**
 * 蒙层强度：0–80、步进 5，右侧实时显示百分比。
 *
 * 拖动过程中只改本地状态，松手才提交一次；提交前再按 AppearanceConfig 的常量钳一次，
 * 保证写进配置的值永远不会越界（与任务 21 的读/写盘钳位一致）。
 */
@Composable
internal fun ListScrimRow(value: Int, onValueChange: (Int) -> Unit) {
    val t = LocalTokens.current
    var local by remember(value) { mutableIntStateOf(clampScrimPercent(value)) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Tokens.Space.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.settings_scrim_title),
                modifier = Modifier.weight(1f),
                style = ListRowTitleStyle,
                color = t.ink
            )
            Text(
                text = stringResource(R.string.settings_scrim_value, local),
                style = ListBodyStyle,
                fontWeight = FontWeight.Bold,
                color = t.accent
            )
        }
        Text(
            text = stringResource(R.string.settings_scrim_note),
            style = ListCaptionStyle,
            color = t.inkSecondary
        )
        Slider(
            value = local.toFloat(),
            onValueChange = { local = clampScrimPercent(it.roundToInt()) },
            onValueChangeFinished = { onValueChange(local) },
            valueRange = AppearanceConfig.SCRIM_PERCENT_MIN.toFloat()..
                AppearanceConfig.SCRIM_PERCENT_MAX.toFloat(),
            // 0–80、步进 5 → 两个端点之间有 15 个离散档
            steps = (AppearanceConfig.SCRIM_PERCENT_MAX - AppearanceConfig.SCRIM_PERCENT_MIN) / 5 - 1,
            colors = SliderDefaults.colors(
                thumbColor = t.accentFill,
                activeTrackColor = t.accentFill,
                inactiveTrackColor = t.line
            )
        )
        // 用户拍板（2026-11-15）：滑杆下方给一块实时预览，拖动时能直接看到压暗程度
        Spacer(modifier = Modifier.height(Tokens.Space.sm))
        Text(
            text = stringResource(R.string.settings_scrim_preview),
            style = ListCaptionStyle,
            color = t.inkSecondary
        )
        Spacer(modifier = Modifier.height(Tokens.Space.xs))
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(Tokens.Space.xxl * 4),
            shape = RoundedCornerShape(Tokens.Radius.md),
            color = t.surfaceAlt,
            border = BorderStroke(1.dp, t.line)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 预览内容：故意放标题 + 说明 + 两个小色块，蒙层压上去后能看出层次
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(Tokens.Space.md)
                ) {
                    Text(
                        text = stringResource(R.string.settings_scrim_preview_title),
                        style = ListRowTitleStyle,
                        color = t.ink
                    )
                    Text(
                        text = stringResource(R.string.settings_scrim_preview_body),
                        style = ListCaptionStyle,
                        color = t.inkSecondary
                    )
                    Spacer(modifier = Modifier.height(Tokens.Space.sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)) {
                        Surface(color = t.accent, shape = RoundedCornerShape(Tokens.Radius.sm)) {
                            Box(
                                modifier = Modifier
                                    .width(Tokens.Space.xxl)
                                    .height(Tokens.Space.sm)
                            )
                        }
                        Surface(color = t.accentSecondary, shape = RoundedCornerShape(Tokens.Radius.sm)) {
                            Box(
                                modifier = Modifier
                                    .width(Tokens.Space.xxl)
                                    .height(Tokens.Space.sm)
                            )
                        }
                    }
                }
                // 蒙层本身：底色取 Panel.opaqueBackground（深色令牌）。
                // 透明度换算走全 App 唯一的 scrimAlpha（任务 25 合并），
                // 保证「预览看到的压暗程度」与实际主面板 / 悬浮面板一致。
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Tokens.Panel.opaqueBackground.copy(alpha = scrimAlpha(local))
                        )
                )
            }
        }
    }
}

/**
 * 列表项进场：其他页面可选用。
 *
 * reduceMotion=true 时动画时长为 0（直接到终态），不会出现「关了动效还在滑」。
 */
@Composable
internal fun ListEntrance(reduceMotion: Boolean, content: @Composable () -> Unit) {
    // reduceMotion 初始就为 true 时直接从终态开始，避免「关掉动效反而闪一下」
    var appeared by remember { mutableStateOf(reduceMotion) }
    val duration = Tokens.Motion.resolve(Tokens.Motion.fast, reduceMotion)
    val alphaValue by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = duration),
        label = "list-item-entrance"
    )
    LaunchedEffect(Unit) { appeared = true }
    Box(modifier = Modifier.alpha(alphaValue)) {
        content()
    }
}

/** 主题模式的三个候选：值必须与 AppearanceConfig.themeMode 的约定一致。 */
internal enum class AppearanceThemeOption(val value: String, val labelRes: Int) {
    SYSTEM("system", R.string.settings_theme_system),
    LIGHT("light", R.string.settings_theme_light),
    DARK("dark", R.string.settings_theme_dark);

    companion object {
        /**
         * 认不出来按默认深色处理（DESIGN 的选中方向），不崩也不闪白。
         *
         * 与 [themeModeOf] 一样先 trim + 小写：手改配置或旧版本写入的值带空格时，
         * 主题芯片的选中态与实际生效的主题必须是同一个结果。
         */
        fun fromValue(value: String?): AppearanceThemeOption {
            val normalized = value?.trim()?.lowercase()
            return entries.firstOrNull { it.value == normalized } ?: DARK
        }
    }
}

// 配置字符串 → ThemeMode 的唯一实现在 ThemeModeLogic.kt（任务 25 合并了
// 本文件原来的 themeModeOf 与主面板组的 panelThemeModeOf）。五个页面都调那一个。

/**
 * 把「当前这一槽位的 URI」写进外观配置。
 *
 * 只在这里做字段分发，三处 UI 共用一段回调，避免三份 when 写歪。
 */
private fun AppearanceConfig.withImage(
    slot: AppearanceImageSlot,
    uri: String
): AppearanceConfig = when (slot) {
    AppearanceImageSlot.MAIN -> copy(mainBackgroundUri = uri)
    AppearanceImageSlot.PANEL -> copy(panelBackgroundUri = uri)
    AppearanceImageSlot.TRANSITION -> copy(transitionBackgroundUri = uri)
}

/**
 * 蒙层百分比的唯一钳位函数：先按 5 的步进取整，再钳进 0–80。
 *
 * 与 AppearanceConfig.normalized() 的上下限共用同一对常量；滑杆和单测将来都走这里。
 */
internal fun clampScrimPercent(value: Int): Int {
    val stepped = ((value + 2) / 5) * 5
    return stepped.coerceIn(
        AppearanceConfig.SCRIM_PERCENT_MIN,
        AppearanceConfig.SCRIM_PERCENT_MAX
    )
}

/**
 * 扫码导入成功后顶部那条一次性提示（任务 33）。
 *
 * 为什么不用 String：用户连续扫同一台电脑时文字完全一样，State 不会变化、
 * LaunchedEffect 也不会重启，提示就不会再出现。带上 [at] 让每次导入都是新对象。
 */
private data class ImportNotice(
    val text: String,
    val at: Long = SystemClock.elapsedRealtime()
)


