package com.example.android_image_caption

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * Uploads captured images to the configured captioning API endpoint.
 * Configure `CAPTION_API_URL` in `local.properties` or the build environment.
 */
class OnlineModel(
    private val listener: IModel,
    private val serverUrl: String = BuildConfig.CAPTION_API_URL.trim()
) {

    private val client = OkHttpClient()

    internal fun uploadImageToServer(imageBytes: ByteArray) {
        listener.coroutineScope.launch(Dispatchers.IO) {
            if (serverUrl.isBlank()) {
                withContext(Dispatchers.Main) {
                    val configMsg = if (listener.selectedLanguage == "vi") {
                        "Chưa cấu hình CAPTION_API_URL trong local.properties. Hãy cấu hình endpoint hoặc chuyển sang chế độ offline."
                    } else {
                        "CAPTION_API_URL is not configured in local.properties. Set the API endpoint or switch to offline mode."
                    }
                    listener.speakText(configMsg, false)
                }
                return@launch
            }

            try {
                val requestBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file", "image.jpg",
                        imageBytes.toRequestBody("image/jpeg".toMediaTypeOrNull())
                    )
                    .addFormDataPart("lang", listener.selectedLanguage)
                    .build()

                val request = Request.Builder()
                    .url(serverUrl)
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Unexpected response: ${response.code}")

                    val jsonObject = JSONObject(response.body?.string() ?: "{}")
                    val caption = jsonObject.optString("caption", "No caption found")

                    withContext(Dispatchers.Main) {
                        listener.showToast("Caption: $caption")
                        listener.speakText(caption, false)
                    }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    val errorMessage = if (listener.selectedLanguage == "vi") {
                        "Server bị lỗi, hãy thử lại hoặc tắt mạng để chuyển sang chế độ offline. Vui lòng nhấp lại màn hình để chụp ảnh!"
                    } else {
                        "Server error, please try again or turn off the network to go offline. Please click the screen again to take a photo!"
                    }
                    listener.speakText(errorMessage, false)
                }
            }
        }
    }
}
