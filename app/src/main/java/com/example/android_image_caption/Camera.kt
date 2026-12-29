package com.example.android_image_caption

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView

/** Camera2 preview owned by the Activity lifecycle; all callbacks run on the main looper. */
class Camera(
    context: Context,
    private val view: TextureView,
    private val onError: () -> Unit
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val handler = Handler(Looper.getMainLooper())
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var opening = false
    private var generation = 0

    @SuppressLint("MissingPermission")
    fun open() {
        if (opening || device != null || !view.isAvailable) return
        val texture = view.surfaceTexture ?: return
        val key = ++generation
        opening = true
        try {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
            if (id == null) {
                close()
                onError()
                return
            }
            val sizes = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java)
                .orEmpty()
            val size = sizes
                .filter { it.width <= 1920 && it.height <= 1080 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: sizes.firstOrNull()
            if (size != null) {
                texture.setDefaultBufferSize(size.width, size.height)
            }
            manager.openCamera(
                id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (key != generation) {
                            camera.close()
                            return
                        }
                        opening = false
                        device = camera
                        startPreview(camera, texture, key)
                    }

                    override fun onDisconnected(camera: CameraDevice) = failed(camera, key)

                    override fun onError(camera: CameraDevice, error: Int) = failed(camera, key)
                },
                handler
            )
        } catch (e: CameraAccessException) {
            Log.w("BiCapCamera", "Failed to open camera", e)
            close()
            onError()
        } catch (e: SecurityException) {
            Log.w("BiCapCamera", "Camera permission denied", e)
            close()
            onError()
        } catch (e: IllegalArgumentException) {
            Log.w("BiCapCamera", "Invalid camera configuration", e)
            close()
            onError()
        }
    }

    private fun failed(camera: CameraDevice, key: Int) {
        camera.close()
        if (key == generation) {
            close()
            onError()
        }
    }

    @Suppress("DEPRECATION")
    private fun startPreview(camera: CameraDevice, texture: SurfaceTexture, key: Int) {
        val target = Surface(texture)
        surface = target
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(target)
            }.build()
            camera.createCaptureSession(
                listOf(target),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(value: CameraCaptureSession) {
                        if (key != generation) {
                            value.close()
                            return
                        }
                        try {
                            value.setRepeatingRequest(request, null, handler)
                            session = value
                        } catch (e: CameraAccessException) {
                            Log.w("BiCapCamera", "Preview request failed", e)
                            value.close()
                            close()
                            onError()
                        } catch (e: IllegalStateException) {
                            Log.w("BiCapCamera", "Session closed before preview started", e)
                            value.close()
                            close()
                            onError()
                        }
                    }

                    override fun onConfigureFailed(value: CameraCaptureSession) {
                        value.close()
                        if (key == generation) {
                            close()
                            onError()
                        }
                    }
                },
                handler
            )
        } catch (e: CameraAccessException) {
            Log.w("BiCapCamera", "Failed to create capture session", e)
            close()
            onError()
        } catch (e: IllegalStateException) {
            Log.w("BiCapCamera", "Camera closed while creating session", e)
            close()
            onError()
        } catch (e: IllegalArgumentException) {
            Log.w("BiCapCamera", "Invalid preview surface", e)
            close()
            onError()
        }
    }

    fun capture(): Bitmap? = if (session != null && view.isAvailable) view.bitmap else null

    fun close() {
        generation++
        opening = false
        session?.close()
        session = null
        device?.close()
        device = null
        surface?.release()
        surface = null
    }
}
