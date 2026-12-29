package com.example.android_image_caption.caption

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.resume

class RemoteCaptionEngine(
    endpoint: String,
    allowHttp: Boolean = false,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) : CaptionEngine {
    private val url = endpoint.trim().let { raw ->
        val afterScheme = raw.substringAfter("://", missingDelimiterValue = "")
        val rawPath = if (afterScheme.contains('/')) "/" + afterScheme.substringAfter('/') else ""
        val rawSegments = rawPath.split('/')
        val rawClean = rawPath.startsWith("/") &&
            !rawPath.contains("//") &&
            !raw.contains('\\') &&
            rawSegments.drop(1).all { seg -> seg.isNotEmpty() && seg != "." && seg != ".." }
        if (!rawClean) null else raw.toHttpUrlOrNull()?.takeIf {
            val segments = it.encodedPathSegments
            (it.isHttps || allowHttp) &&
                segments.isNotEmpty() &&
                segments.last() == "caption" &&
                it.username.isEmpty() &&
                it.password.isEmpty() &&
                it.query == null &&
                it.fragment == null
        }
    }
    override val available: Boolean get() = url != null

    override suspend fun caption(image: ByteArray, language: CaptionLanguage): CaptionResult {
        val destination = url ?: throw CaptionException(CaptionError.NOT_CONFIGURED)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", "photo.jpg", image.toRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("language", language.code)
            .build()
        val request = Request.Builder().url(destination).post(body).build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(CaptionException(CaptionError.NETWORK, e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) {
                                throw CaptionException(
                                    if (it.code == 400 || it.code == 413) CaptionError.INVALID_IMAGE
                                    else CaptionError.SERVER
                                )
                            }
                            parse(it.body?.string().orEmpty(), language)
                        }
                    }
                    if (continuation.isActive) {
                        result.fold(
                            onSuccess = { continuation.resume(it) },
                            onFailure = {
                                continuation.resumeWithException(
                                    if (it is CaptionException) it
                                    else CaptionException(CaptionError.INVALID_RESPONSE, it)
                                )
                            }
                        )
                    }
                }
            })
        }
    }

    private fun parse(body: String, language: CaptionLanguage): CaptionResult {
        val json = JSONObject(body)
        if (json.opt("api_version") != "1") {
            throw CaptionException(CaptionError.INVALID_RESPONSE)
        }
        val captions = json.getJSONObject("captions")
        val text = captions.opt(language.code) as? String
        val seconds = json.getDouble("seconds")
        if (text.isNullOrBlank() || !seconds.isFinite() || seconds < 0) {
            throw CaptionException(CaptionError.INVALID_RESPONSE)
        }
        return CaptionResult(text, CaptionSource.REMOTE, seconds)
    }
}
