package com.example.android_image_caption

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.android_image_caption.caption.CaptionError
import com.example.android_image_caption.caption.CaptionException
import com.example.android_image_caption.caption.CaptionLanguage
import com.example.android_image_caption.caption.CaptionRepository
import com.example.android_image_caption.caption.RemoteCaptionEngine
import com.example.android_image_caption.caption.CaptionSource
import com.example.android_image_caption.caption.offline.OfflineCaptionEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var texture: TextureView
    private lateinit var languageSwitch: SwitchCompat
    private lateinit var captureButton: Button
    private lateinit var offlineSwitch: SwitchCompat
    private lateinit var verifyOfflineButton: Button
    private lateinit var status: TextView
    private lateinit var captionText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var camera: Camera
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var resumed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var captureJob: Job? = null
    private val offlineEngine by lazy { OfflineCaptionEngine(applicationContext) }
    private val repository by lazy {
        CaptionRepository(RemoteCaptionEngine(BuildConfig.CAPTION_API_URL, BuildConfig.DEBUG), offlineEngine)
    }
    private val language get() = if (languageSwitch.isChecked)
        CaptionLanguage.VIETNAMESE else CaptionLanguage.ENGLISH
    private fun localized(en: String, vi: String) = if (language == CaptionLanguage.VIETNAMESE) vi else en

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) openCamera() else status.text = localized("Camera permission required.", "Cần quyền camera.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        texture = findViewById(R.id.textureView)
        languageSwitch = findViewById(R.id.languageSwitch)
        captureButton = findViewById(R.id.captureButton)
        offlineSwitch = findViewById(R.id.offlineSwitch)
        verifyOfflineButton = findViewById(R.id.verifyOfflineButton)
        offlineEngine.directory.mkdirs()
        offlineSwitch.isEnabled = false
        offlineSwitch.setOnCheckedChangeListener { _, _ -> updateStatus() }
        verifyOfflineButton.setOnClickListener { verifyOffline() }
        status = findViewById(R.id.statusText)
        captionText = findViewById(R.id.captionText)
        progress = findViewById(R.id.progressSpinner)
        val root = findViewById<View>(R.id.main)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        camera = Camera(this, texture) {
            status.text = localized("Camera unavailable.", "Camera không khả dụng.")
        }
        languageSwitch.isChecked = getPreferences(MODE_PRIVATE).getBoolean("vietnamese", false)
        languageSwitch.setOnCheckedChangeListener { _, checked ->
            getPreferences(MODE_PRIVATE).edit().putBoolean("vietnamese", checked).apply()
            updateStatus()
        }
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                camera.close()
                return true
            }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
        }
        captureButton.setOnClickListener { capture() }
        texture.setOnClickListener { capture() }
        tts = TextToSpeech(this) { result -> ttsReady = result == TextToSpeech.SUCCESS }
        updateStatus()
        if (!hasPermission()) permission.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        openCamera()
    }

    override fun onPause() {
        resumed = false
        captureJob?.cancel()
        camera.close()
        tts.stop()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        offlineEngine.close()
        camera.close()
        tts.shutdown()
        super.onDestroy()
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

    private fun openCamera() {
        if (resumed && hasPermission() && texture.isAvailable) camera.open()
    }

    private fun connected(): Boolean {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun updateStatus() {
        status.text = when {
            offlineSwitch.isChecked && repository.offlineAvailable ->
                localized("Offline · Images stay on this device.", "Offline · Ảnh chỉ ở trên thiết bị.")
            offlineSwitch.isChecked ->
                localized("Verify the offline package again.", "Hãy kiểm chứng lại model offline.")
            connected() && repository.remoteAvailable ->
                localized("Online · Images go to your configured server.", "Online · Ảnh gửi tới máy chủ đã cấu hình.")
            repository.offlineAvailable ->
                localized("Offline · Verified model is available.", "Offline · Model đã được kiểm chứng.")
            offlineEngine.installed ->
                localized("Verify the offline package to use it.", "Kiểm chứng model để dùng offline.")
            else -> localized("Configure the API or install the offline package.", "Cấu hình API hoặc cài model offline.")
        }
        captureButton.text = localized("Capture", "Chụp ảnh")
        offlineSwitch.text = localized("Offline only", "Chỉ offline")
        verifyOfflineButton.text = localized("Verify offline model", "Kiểm chứng model offline")
    }

    private fun verifyOffline() {
        if (captureJob?.isActive == true) return
        if (!offlineEngine.installed) {
            status.text = localized("Install the model package first.", "Hãy cài bộ model offline trước.")
            return
        }
        setBusy(true)
        status.text = localized("Verifying real model fixtures…", "Đang kiểm chứng model thực tế…")
        captureJob = scope.launch {
            try {
                val report = offlineEngine.verifyOnDevice()
                status.text = localized("Offline verified on this device", "Offline đã kiểm chứng trên thiết bị") +
                    " · ${report.images} · ${"%.1f".format(Locale.US, report.meanBilingualSeconds)} s"
            } catch (e: CancellationException) {
                throw e
            } catch (e: CaptionException) {
                status.text = if (e.error == CaptionError.OFFLINE_RESOURCE_LIMIT)
                    localized("Insufficient available device memory.", "Thiết bị không đủ RAM khả dụng.")
                else localized("Offline verification failed.", "Kiểm chứng offline thất bại.")
            } catch (e: Exception) {
                android.util.Log.w("BiCap", "Offline verification failed", e)
                status.text = localized("Offline verification failed. Check package.", "Kiểm chứng thất bại. Kiểm tra bộ model.")
            } finally {
                setBusy(false)
            }
        }
    }

    private fun capture() {
        if (captureJob?.isActive == true) return
        if (!hasPermission()) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        val frame = camera.capture()
        if (frame == null) {
            status.text = localized("Camera is not ready.", "Camera chưa sẵn sàng.")
            return
        }
        val selected = language
        val network = connected()
        val preferOffline = offlineSwitch.isChecked
        captionText.text = ""
        setBusy(true)
        captureJob = scope.launch {
            try {
                val jpeg = withContext(Dispatchers.IO) { encode(frame) }
                val result = repository.caption(jpeg, selected, network, preferOffline)
                captionText.text = result.text
                status.text = if (result.source == CaptionSource.OFFLINE)
                    localized("Offline caption ready.", "Đã tạo mô tả offline.")
                else localized("Online caption ready.", "Đã tạo mô tả online.")
                if (ttsReady) {
                    tts.language = if (selected == CaptionLanguage.VIETNAMESE) Locale("vi", "VN") else Locale.US
                    tts.speak(result.text, TextToSpeech.QUEUE_FLUSH, null, "caption")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CaptionException) {
                status.text = when (e.error) {
                    CaptionError.NOT_CONFIGURED -> localized("Configure the /caption API endpoint.", "Cấu hình endpoint /caption.")
                    CaptionError.OFFLINE_UNAVAILABLE -> localized("Install and verify the offline model.", "Cài và kiểm chứng model offline.")
                    CaptionError.OFFLINE_RESOURCE_LIMIT -> localized("Insufficient available device memory.", "Thiết bị không đủ RAM khả dụng.")
                    CaptionError.OFFLINE_FAILED -> localized("Offline failed. Verify the model again.", "Offline thất bại. Kiểm chứng lại model.")
                    CaptionError.INVALID_IMAGE -> localized("Invalid or oversized image.", "Ảnh lỗi hoặc quá lớn.")
                    CaptionError.NETWORK -> localized("Cannot reach the server.", "Không kết nối được máy chủ.")
                    CaptionError.SERVER -> localized("Server could not create a caption.", "Máy chủ không tạo được mô tả.")
                    CaptionError.INVALID_RESPONSE -> localized("Incompatible API response.", "API phản hồi không tương thích.")
                }
            } catch (e: Exception) {
                android.util.Log.w("BiCap", "Caption failed", e)
                status.text = localized("Caption failed. Try again.", "Không thể tạo mô tả. Hãy thử lại.")
            } finally {
                frame.recycle()
                setBusy(false)
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        captureButton.isEnabled = !busy
        texture.isEnabled = !busy
        languageSwitch.isEnabled = !busy
        offlineSwitch.isEnabled = !busy && (repository.offlineAvailable || offlineSwitch.isChecked)
        verifyOfflineButton.isEnabled = !busy
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) status.text = localized("Creating caption…", "Đang tạo mô tả…")
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val maxEdge = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxEdge > 1280) {
            val factor = 1280.0 / maxEdge
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt().coerceAtLeast(1),
                (bitmap.height * factor).toInt().coerceAtLeast(1), true)
        } else bitmap
        try {
            return ByteArrayOutputStream().use {
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 90, it)) {
                    throw CaptionException(CaptionError.INVALID_IMAGE)
                }
                it.toByteArray()
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
