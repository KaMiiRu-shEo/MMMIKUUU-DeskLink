package com.mmmikuuu.desklink.ui.qr

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 扫码失败（相机打不开 / 预览没起来 / 已关闭）时给用户看的中文原因。
 *
 * 与 [QrPayloadException] 分开：一个是「二维码内容不对」，一个是「相机这一侧出了问题」，
 * 界面都直接把 message 显示出来即可。
 */
class QrScanException(message: String) : IllegalStateException(message)

/**
 * Camera2 + TextureView 的一次性二维码扫描器（任务 33 第 3 条）。
 *
 * 为什么不用 CameraX：本任务只被授权新增 `com.google.zxing:core` 一个依赖，
 * CameraX 会带进 camera-core / camera-lifecycle / camera-view 一整套，越界。
 * 所以这里直接用系统 `CameraManager` + `TextureView`，解码只用 zxing：
 * `MultiFormatReader` + `RGBLuminanceSource` + `HybridBinarizer`。
 *
 * 生命周期约定（硬性要求 5）：
 * - [scanOnce] 识别到二维码（无论解析成功还是失败）就 [CameraCaptureSession.stopRepeating]、
 *   `CameraDevice.close()`，然后才把结果交给调用方；所以「重试」时相机已经放开；
 * - [release] 是最终出口：退扫码界面时必须调用，它会取消正在进行的扫描、关闭相机、
 *   停止相机线程与解码线程。重复调用安全；
 * - 相机的打开/关闭/预览全部跑在专属 HandlerThread 上，主线程不会碰相机。
 *
 * 安全约定（硬性要求 4）：本文件**不打印二维码原文、不打印 token**；
 * 日志里最多出现「解码一帧失败」与异常类名，出错原因是字段级的中文，不带值。
 */
class QrScanner(context: Context) {

    /** 用 applicationContext，避免扫码界面退出后 Scanner 持有 Activity。 */
    private val appContext: Context = context.applicationContext

    /** 相机专用线程：Camera2 的 open / createSession / close 都要求一个 Looper。 */
    private val cameraThread: HandlerThread = HandlerThread("desklink-qr-camera").apply { start() }
    private val cameraHandler: Handler = Handler(cameraThread.looper)

    /** 主线程：只用来等 TextureView 的 Surface，以及把结果 resume 回协程。 */
    private val mainHandler: Handler = Handler(Looper.getMainLooper())

    /** 解码线程：一帧可能几十毫秒，绝不能堵住相机回调线程。 */
    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "desklink-qr-decode").apply { isDaemon = true }
    }

    /** zxing 解码器；只在 decodeExecutor 单线程里使用，不需要额外加锁。 */
    private val decoder = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                // 手机屏幕上的二维码常常占画面比例很小，加 TRY_HARDER 提高识别率
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
        )
    }

    /** 保护「当前协程 / 是否正在扫 / 是否已关闭」这几个跨线程状态。 */
    private val lock = Any()

    /** 一次扫描只允许结束一次：成功、失败、取消三者竞争时由它挡住重复收尾。 */
    private val finishing = AtomicBoolean(false)

    /** 同一时刻只解码一帧：相机帧率远高于解码速度，不挡住会堆一串 Image。 */
    private val decoding = AtomicBoolean(false)

    @Volatile
    private var closed: Boolean = false

    /** 扫码界面里的预览控件；由 Compose 在 AndroidView 创建时 [attach]。 */
    private var previewView: TextureView? = null

    /** 当前这次 [scanOnce] 的协程回调；同一时刻最多一个。 */
    private var continuation: CancellableContinuation<Result<ConnectPayload>>? = null

    /** 是否有一个扫描正在进行（从 scanOnce 开始到相机释放完成）。 */
    private var scanRunning: Boolean = false

    // 以下字段只在 cameraHandler 线程读写
    private var characteristics: CameraCharacteristics? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize: Size? = null

    /** 上一帧开始解码的时刻，用于限速；0 表示还没解过。 */
    private var lastDecodeAt: Long = 0L

    /**
     * 绑定预览控件。必须在 [scanOnce] 之前调用；重复调用以最后一次为准。
     *
     * 只保存引用，不在这里开相机 —— 开相机要等 [scanOnce] 且 TextureView 有 Surface。
     */
    fun attach(view: TextureView) {
        synchronized(lock) {
            if (closed) return
            previewView = view
        }
    }

    /**
     * 扫一次。
     *
     * 返回时**相机已经释放**（成功、识别到非 DeskLink 二维码、相机错误都一样），
     * 所以界面可以直接用同一个 Scanner 再调用一次做「重试」，不会撞 camera in use。
     *
     * @return 成功 = 二维码内容通过 [QrPayload.parse]；失败 = 中文原因（相机或内容）
     */
    suspend fun scanOnce(): Result<ConnectPayload> {
        val view = synchronized(lock) {
            if (closed) null else previewView
        } ?: return Result.failure(QrScanException("扫码界面已关闭，请重新打开"))

        val accepted = synchronized(lock) {
            if (closed || scanRunning) {
                false
            } else {
                scanRunning = true
                true
            }
        }
        if (!accepted) {
            return Result.failure(QrScanException("上一次扫码还没结束，请稍候"))
        }
        finishing.set(false)

        return suspendCancellableCoroutine { cont ->
            val closedNow = synchronized(lock) {
                if (closed) {
                    scanRunning = false
                    true
                } else {
                    continuation = cont
                    false
                }
            }
            if (closedNow) {
                cont.resume(Result.failure(QrScanException("扫码界面已关闭，请重新打开")))
                return@suspendCancellableCoroutine
            }

            // 界面退出 / 协程取消：立刻放开相机，但不 resume（协程已经取消）
            cont.invokeOnCancellation {
                synchronized(lock) { if (continuation === cont) continuation = null }
                cameraHandler.post {
                    closeCameraInternal()
                    synchronized(lock) { scanRunning = false }
                }
            }

            // 等 Surface 与权限检查都必须在主线程做
            mainHandler.post { startScanOnMain(view, cont) }
        }
    }

    /**
     * 彻底释放：退出扫码界面时调用。
     *
     * 做四件事：标记关闭 → 取消等待的协程 → 关闭相机会话与设备 → 停掉两个后台线程。
     * 连续进两次扫码界面时，第一次的相机已经在这里关掉，第二次不会拿到 CAMERA_IN_USE。
     */
    fun release() {
        val alreadyClosed = synchronized(lock) {
            if (closed) {
                true
            } else {
                closed = true
                false
            }
        }
        if (alreadyClosed) return

        val pending = synchronized(lock) {
            val value = continuation
            continuation = null
            scanRunning = false
            value
        }
        pending?.cancel()

        val view = synchronized(lock) {
            val value = previewView
            previewView = null
            value
        }
        mainHandler.post { view?.surfaceTextureListener = null }

        // closeCameraInternal 必须在它自己的 HandlerThread 上执行（Camera2 的约定）
        cameraHandler.post {
            closeCameraInternal()
            cameraThread.quitSafely()
        }
        decodeExecutor.shutdownNow()
    }

    // ------------------------------------------------------------------
    // 在相机线程上跑的准备与开相机
    // ------------------------------------------------------------------

    /**
     * 主线程入口：检查权限、等 TextureView 的 Surface，然后把开相机交给相机线程。
     */
    private fun startScanOnMain(
        view: TextureView,
        cont: CancellableContinuation<Result<ConnectPayload>>
    ) {
        if (isClosedOrStale(cont)) return

        if (appContext.checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            failScan(cont, "相机未授权，可到系统设置里开启，或继续手动填写")
            return
        }

        if (view.isAvailable && view.surfaceTexture != null) {
            cameraHandler.post { openCameraInternal(view, cont, attempt = 0) }
            return
        }

        // TextureView 还没量好：挂一个监听，等 Surface 可用来再开相机
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(
                surface: SurfaceTexture,
                width: Int,
                height: Int
            ) {
                view.surfaceTextureListener = null
                cameraHandler.post { openCameraInternal(view, cont, attempt = 0) }
            }

            override fun onSurfaceTextureSizeChanged(
                surface: SurfaceTexture,
                width: Int,
                height: Int
            ) = Unit

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                view.surfaceTextureListener = null
                failScan(cont, "相机预览没有准备好，请退回重试")
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        view.surfaceTextureListener = listener

        // 兜底：2 秒还拿不到 Surface 就结束这次扫描，界面不会永远停在「正在识别…」
        mainHandler.postDelayed({
            if (!view.isAvailable && !isClosedOrStale(cont)) {
                view.surfaceTextureListener = null
                failScan(cont, "相机预览没有准备好，请退回重试")
            }
        }, SURFACE_TIMEOUT_MS)
    }

    /**
     * 在相机线程上打开相机。
     *
     * [attempt] 用于「上一次扫码刚退出、相机还在 close」的竞争：Android 这时可能抛
     * CAMERA_IN_USE，隔 200ms 重试同一套配置即可，最多 [MAX_OPEN_RETRY] 次。
     * 这就是「连续两次进出扫码界面不报 camera in use」的兜底。
     */
    @SuppressLint("MissingPermission")
    private fun openCameraInternal(
        view: TextureView,
        cont: CancellableContinuation<Result<ConnectPayload>>,
        attempt: Int
    ) {
        if (isClosedOrStale(cont)) return

        val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            failScan(cont, "这台设备没有可用的相机")
            return
        }

        try {
            val ids = manager.cameraIdList
            if (ids.isEmpty()) {
                failScan(cont, "这台设备没有可用的相机")
                return
            }
            val cameraId = chooseCameraId(manager, ids)
            val chars = manager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)

            val imageSize = chooseImageSize(map)
            val chosenPreview = choosePreviewSize(
                map = map,
                viewWidth = max(view.width, 1),
                viewHeight = max(view.height, 1)
            )

            // ImageReader 只建一次：重试打开相机时复用，避免漏掉 reader 造成内存泄漏
            val reader = imageReader ?: ImageReader.newInstance(
                imageSize.width,
                imageSize.height,
                ImageFormat.YUV_420_888,
                2
            ).also { created ->
                created.setOnImageAvailableListener({ r -> onImageAvailable(r) }, cameraHandler)
                imageReader = created
            }

            characteristics = chars
            previewSize = chosenPreview

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (isClosedOrStale(cont)) {
                        // 界面已经退出了：刚打开的相机立刻关掉，不许泄漏
                        device.close()
                        return
                    }
                    cameraDevice = device
                    createPreviewSession(view, cont, device, reader)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (cameraDevice === device) cameraDevice = null
                    failScan(cont, "相机被其他应用占用，请退出后重试")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (cameraDevice === device) cameraDevice = null
                    if (attempt < MAX_OPEN_RETRY) {
                        cameraHandler.postDelayed({
                            openCameraInternal(view, cont, attempt + 1)
                        }, OPEN_RETRY_DELAY_MS)
                    } else {
                        failScan(cont, "相机打开失败，请退出后重试")
                    }
                }
            }, cameraHandler)
        } catch (e: CameraAccessException) {
            if (attempt < MAX_OPEN_RETRY) {
                cameraHandler.postDelayed({
                    openCameraInternal(view, cont, attempt + 1)
                }, OPEN_RETRY_DELAY_MS)
            } else {
                failScan(cont, "相机被占用或打不开，请退出后重试")
            }
        } catch (e: SecurityException) {
            failScan(cont, "相机未授权，可到系统设置里开启，或继续手动填写")
        } catch (e: Exception) {
            // 只记异常类名：异常消息里可能带厂商参数，但绝不会带 token
            Log.w(TAG, "打开相机失败：${e.javaClass.simpleName}")
            failScan(cont, "相机打开失败，请退出后重试")
        }
    }

    /** 建预览会话：TextureView + ImageReader 两个 target，持续出帧。 */
    private fun createPreviewSession(
        view: TextureView,
        cont: CancellableContinuation<Result<ConnectPayload>>,
        device: CameraDevice,
        reader: ImageReader
    ) {
        val texture = view.surfaceTexture
        val chosenPreview = previewSize
        if (texture == null || chosenPreview == null) {
            failScan(cont, "相机预览没有准备好，请退回重试")
            return
        }

        try {
            texture.setDefaultBufferSize(chosenPreview.width, chosenPreview.height)
            val surface = Surface(texture)
            previewSurface = surface

            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                // 只有设备支持时才设连续对焦，避免个别机型在 setRepeatingRequest 时抛异常
                val afModes = characteristics?.get(
                    CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
                )
                if (afModes?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) {
                    set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    )
                }
            }.build()

            device.createCaptureSession(
                listOf(surface, reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (isClosedOrStale(cont)) {
                            session.close()
                            return
                        }
                        captureSession = session
                        try {
                            session.setRepeatingRequest(request, null, cameraHandler)
                            // setTransform 必须在主线程操作 View
                            mainHandler.post { configureTransform(view, chosenPreview) }
                        } catch (e: Exception) {
                            Log.w(TAG, "启动预览失败：${e.javaClass.simpleName}")
                            failScan(cont, "相机预览打开失败，请退出后重试")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        failScan(cont, "相机预览打开失败，请退出后重试")
                    }
                },
                cameraHandler
            )
        } catch (e: Exception) {
            Log.w(TAG, "创建相机会话失败：${e.javaClass.simpleName}")
            failScan(cont, "相机预览打开失败，请退出后重试")
        }
    }

    // ------------------------------------------------------------------
    // 解码
    // ------------------------------------------------------------------

    /** ImageReader 回调（相机线程）：限速取最新一帧，交给解码线程。 */
    private fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null
        } ?: return

        // 已经识别到并开始收尾：剩下排队的帧直接丢，避免再解一次
        if (finishing.get()) {
            image.close()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastDecodeAt < DECODE_INTERVAL_MS || !decoding.compareAndSet(false, true)) {
            image.close()
            return
        }
        lastDecodeAt = now

        try {
            decodeExecutor.execute {
                var text: String? = null
                try {
                    text = decodeImage(image)
                } catch (e: Exception) {
                    Log.w(TAG, "解码一帧失败：${e.javaClass.simpleName}")
                } finally {
                    image.close()
                    decoding.set(false)
                }
                if (text != null) {
                    // 识别到了就结束：解析失败也立刻停相机，把中文原因交给界面重试
                    finishScan(QrPayload.parse(text))
                }
            }
        } catch (e: RejectedExecutionException) {
            // 扫码界面正在退出、解码线程已关闭：这一帧直接丢掉
            image.close()
            decoding.set(false)
        }
    }

    /**
     * 把 YUV_420_888 的 Y 通道转成 zxing 的 [RGBLuminanceSource]。
     *
     * 只取 Y（亮度）就够二维码用；U/V 完全不碰，省一次色度上采样。
     * 注意 rowStride 可能大于 width（行末有 padding），必须按 rowStride 逐行读，
     * 否则图像会斜着错位、永远扫不出来。
     */
    private fun decodeImage(image: Image): String? {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val yPlane = image.planes[0]
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        if (rowStride <= 0 || pixelStride <= 0) return null

        val pixels = IntArray(width * height)
        val row = ByteArray(rowStride)
        buffer.rewind()

        var index = 0
        for (y in 0 until height) {
            val rowStart = y * rowStride
            if (rowStart >= buffer.limit()) break
            buffer.position(rowStart)
            val count = min(rowStride, buffer.remaining())
            buffer.get(row, 0, count)

            var x = 0
            var offset = 0
            while (x < width && offset < count) {
                val gray = row[offset].toInt() and 0xFF
                // RGBLuminanceSource 期望 ARGB；灰度的 R=G=B=Y，亮度仍是 Y
                pixels[index++] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                x++
                offset += pixelStride
            }
        }

        val source = RGBLuminanceSource(width, height, pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return try {
            decoder.decode(bitmap).text
        } catch (e: NotFoundException) {
            // 这一帧没有二维码：正常情况，继续等下一帧
            null
        } catch (e: Exception) {
            Log.w(TAG, "二维码解码异常：${e.javaClass.simpleName}")
            null
        } finally {
            // MultiFormatReader 带内部状态，每帧结束都要 reset，否则下一帧可能沿用旧 hints
            decoder.reset()
        }
    }

    // ------------------------------------------------------------------
    // 收尾
    // ------------------------------------------------------------------

    /** 成功 / 内容解析失败：关相机，然后把结果 resume 给协程。 */
    private fun finishScan(result: Result<ConnectPayload>) {
        if (!finishing.compareAndSet(false, true)) return
        cameraHandler.post {
            closeCameraInternal()
            val pending = synchronized(lock) {
                val value = continuation
                continuation = null
                scanRunning = false
                value
            }
            if (pending != null && pending.isActive) {
                mainHandler.post {
                    if (pending.isActive) pending.resume(result)
                }
            }
        }
    }

    /** 相机侧失败：同样先关相机再 resume，保证「重试」时相机已放开。 */
    private fun failScan(
        cont: CancellableContinuation<Result<ConnectPayload>>,
        message: String
    ) {
        if (!finishing.compareAndSet(false, true)) return
        cameraHandler.post {
            closeCameraInternal()
            synchronized(lock) {
                if (continuation === cont) continuation = null
                scanRunning = false
            }
            mainHandler.post {
                if (cont.isActive) cont.resume(Result.failure(QrScanException(message)))
            }
        }
    }

    /**
     * 关闭预览与相机（只能在相机线程调用）。
     *
     * 顺序：先 stopRepeating 停预览，再 close 会话，最后 close 相机设备；
     * 然后释放 ImageReader 与 Surface。每一步单独 try，任何一步失败都不能挡住后面的释放。
     */
    private fun closeCameraInternal() {
        try {
            captureSession?.stopRepeating()
        } catch (e: Exception) {
            Log.w(TAG, "停止预览失败：${e.javaClass.simpleName}")
        }
        try {
            captureSession?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭相机会话失败：${e.javaClass.simpleName}")
        }
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭相机设备失败：${e.javaClass.simpleName}")
        }
        cameraDevice = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
        } catch (e: Exception) {
            // 忽略：reader 已关闭时清监听会抛 IllegalStateException
        }
        try {
            imageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭 ImageReader 失败：${e.javaClass.simpleName}")
        }
        imageReader = null

        try {
            previewSurface?.release()
        } catch (e: Exception) {
            Log.w(TAG, "释放预览 Surface 失败：${e.javaClass.simpleName}")
        }
        previewSurface = null
        previewSize = null
        characteristics = null
    }

    /** 只看「是否已关闭 / 这次扫描是否已被取消」，避免旧回调改到新一轮状态。 */
    private fun isClosedOrStale(cont: CancellableContinuation<*>): Boolean =
        synchronized(lock) { closed || continuation !== cont }

    // ------------------------------------------------------------------
    // 相机与预览参数选择
    // ------------------------------------------------------------------

    /** 优先后置相机（扫电脑屏幕）；没有后置就用第一个。 */
    private fun chooseCameraId(manager: CameraManager, ids: Array<String>): String {
        for (id in ids) {
            val facing = try {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            } catch (e: Exception) {
                null
            }
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return ids.first()
    }

    /**
     * 选解码用的 YUV 尺寸：优先最接近 1280×720 的档位。
     *
     * 太小（640×480）离屏幕远一点就糊，太大（4000×3000）每帧转换要几十毫秒、
     * 还会频繁 GC。这里取「面积 ≥ 目标值里最小的那一档」。
     */
    private fun chooseImageSize(map: StreamConfigurationMap?): Size {
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
            ?: map?.getOutputSizes(ImageReader::class.java)
        if (sizes.isNullOrEmpty()) return DEFAULT_IMAGE_SIZE

        val usable = sizes
            .filter { it.width <= 1920 && it.height <= 1920 }
            .sortedBy { it.width.toLong() * it.height }
            .ifEmpty { sizes.sortedBy { it.width.toLong() * it.height } }
        return usable.firstOrNull { it.width.toLong() * it.height >= TARGET_IMAGE_PIXELS }
            ?: usable.lastOrNull()
            ?: DEFAULT_IMAGE_SIZE
    }

    /**
     * 选预览尺寸：在 1920×1080 以内挑与屏幕比例最接近的一档。
     *
     * 比例接近时，[configureTransform] 需要裁切的幅度最小，取景框里的画面才不会变形。
     */
    private fun choosePreviewSize(map: StreamConfigurationMap?, viewWidth: Int, viewHeight: Int): Size {
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)
        if (sizes.isNullOrEmpty()) return DEFAULT_PREVIEW_SIZE

        val viewRatio = max(viewWidth, viewHeight).toDouble() / min(viewWidth, viewHeight)
        val candidates = sizes
            .filter {
                val area = it.width.toLong() * it.height
                area in MIN_PREVIEW_PIXELS..MAX_PREVIEW_PIXELS
            }
            .ifEmpty { sizes.toList() }
        return candidates.minByOrNull {
            abs(it.width.toDouble() / it.height - viewRatio)
        } ?: DEFAULT_PREVIEW_SIZE
    }

    /**
     * 把相机缓冲的坐标变换到 TextureView 的坐标（Camera2 官方示例的同一套算法）。
     *
     * 不这么做的话，竖屏下预览会横着铺满、被拉扁；取景框与画面就不重合了。
     */
    private fun configureTransform(view: TextureView, chosenPreview: Size) {
        val viewWidth = view.width
        val viewHeight = view.height
        val rotation = view.display?.rotation ?: Surface.ROTATION_0
        if (viewWidth == 0 || viewHeight == 0 || chosenPreview.height == 0) return

        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val bufferRect = RectF(
            0f,
            0f,
            chosenPreview.height.toFloat(),
            chosenPreview.width.toFloat()
        )
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(
                viewHeight.toFloat() / chosenPreview.height,
                viewWidth.toFloat() / chosenPreview.width
            )
            matrix.postScale(scale, scale, centerX, centerY)
            matrix.postRotate((90 * (rotation - 2)).toFloat(), centerX, centerY)
        } else if (rotation == Surface.ROTATION_180) {
            matrix.postRotate(180f, centerX, centerY)
        }
        view.setTransform(matrix)
    }

    companion object {
        /** 日志 tag：adb logcat -s QrScanner。只记字段级原因，不记二维码原文与 token。 */
        const val TAG: String = "QrScanner"

        /** 默认解码尺寸（设备不支持 YUV_420_888 查询时兜底）。 */
        private val DEFAULT_IMAGE_SIZE = Size(1280, 720)

        /** 默认预览尺寸。 */
        private val DEFAULT_PREVIEW_SIZE = Size(1280, 720)

        /** 解码目标面积：1280×720。 */
        private const val TARGET_IMAGE_PIXELS: Long = 1280L * 720L

        /** 预览候选的最小面积与最大面积（640×480 ～ 1920×1080）。 */
        private const val MIN_PREVIEW_PIXELS: Long = 640L * 480L
        private const val MAX_PREVIEW_PIXELS: Long = 1920L * 1080L

        /** 两帧之间至少间隔 200ms 再解码，避免把 CPU 打满。 */
        private const val DECODE_INTERVAL_MS: Long = 200L

        /** TextureView 的 Surface 最多等 2 秒。 */
        private const val SURFACE_TIMEOUT_MS: Long = 2_000L

        /** 相机被占用时最多重试 6 次，每次隔 200ms。 */
        private const val MAX_OPEN_RETRY: Int = 6
        private const val OPEN_RETRY_DELAY_MS: Long = 200L
    }
}
