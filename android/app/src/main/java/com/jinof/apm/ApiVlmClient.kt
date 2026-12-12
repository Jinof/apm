package com.jinof.apm

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import android.util.Log
import android.util.Size
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal object VlmInferencePolicy {
    const val PRIMARY_MAX_EDGE = 1024
    const val RETRY_MAX_EDGE = 768
    const val JPEG_QUALITY = 82

    val maxEdgeAttempts = intArrayOf(PRIMARY_MAX_EDGE, RETRY_MAX_EDGE)

    fun isContextOverflow(message: String): Boolean = message.lowercase().let {
        "context" in it && ("exceed" in it || "too large" in it || "too long" in it)
    }

    fun shouldRetryContextOverflow(attemptIndex: Int, status: Int, overflow: Boolean) =
        attemptIndex == 0 && (status == 400 || status == 413) && overflow
}

internal data class EncodedVlmImage(
    val base64: String,
    val width: Int,
    val height: Int,
)

internal object VlmThumbnailEncoder {
    fun encode(source: Bitmap, maxEdge: Int): EncodedVlmImage {
        require(maxEdge > 0) { "推理缩略图边长必须为正数" }
        val sourceMaxEdge = maxOf(source.width, source.height)
        val bounded = if (sourceMaxEdge <= maxEdge) {
            source
        } else {
            val scale = maxEdge.toFloat() / sourceMaxEdge
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).roundToInt().coerceAtLeast(1),
                (source.height * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        }
        try {
            check(maxOf(bounded.width, bounded.height) <= maxEdge) {
                "推理缩略图超过 ${maxEdge}px 上限"
            }
            val output = ByteArrayOutputStream()
            if (!bounded.compress(Bitmap.CompressFormat.JPEG, VlmInferencePolicy.JPEG_QUALITY, output)) {
                throw IllegalStateException("无法生成只读推理缩略图")
            }
            return EncodedVlmImage(
                base64 = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP),
                width = bounded.width,
                height = bounded.height,
            )
        } finally {
            if (bounded !== source) bounded.recycle()
        }
    }
}

class ApiVlmClient(
    private val resolver: ContentResolver,
    candidateConfig: InferenceConfig,
) : java.io.Closeable {
    private val api = ExternalApiClient(candidateConfig)
    val config: InferenceConfig = api.config

    override fun close() = api.close()

    fun annotateGroup(uris: List<Uri>, onStage: (String) -> Unit = {}): List<PhotoAnnotation> {
        require(uris.size in 1..config.mergeCount)
        // A short final group still uses numbered slots when the profile requests collages.
        val collage = config.mergeCount > 1
        for ((attempt, edge) in VlmInferencePolicy.maxEdgeAttempts.withIndex()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val body = if (collage) {
                onStage(if (attempt == 0) "准备 ${uris.size} 张编号合图" else "缩小合图后重试")
                val image = NumberedCollage.encode(uris.size, edge) { index, size ->
                    NumberedCollage.loadPhoto(resolver, uris[index], size)
                }
                AnnotationRequestFactory.createBatch(config.modelName, image.base64, uris.size, config.protocol)
            } else {
                onStage(if (attempt == 0) "准备图片缩略图" else "缩小图片后重试")
                val image = resizedJpegBase64(uris.single(), edge)
                Log.i(VLM_LOG_TAG, "request attempt=${attempt + 1} thumbnail=${image.width}x${image.height}")
                AnnotationRequestFactory.create(config.modelName, image.base64, config.protocol)
            }
            onStage(if (collage) "请求模型，等待整组响应" else "请求模型，等待响应")
            val response = try {
                api.complete(body)
            } catch (error: ApiRequestException) {
                if (!VlmInferencePolicy.shouldRetryContextOverflow(attempt, error.status, error.contextOverflow)) throw error
                continue
            }
            onStage(if (collage) "校验整组编号与标注结构" else "校验标注结构")
            return try {
                if (collage) BatchAnnotationContract.parse(response, uris.size)
                else listOf(AnnotationContract.parseVlm(response))
            } catch (_: Exception) {
                error(if (collage) "合图标注缺失、编号重复或结构无效，本组原有数据已保留"
                    else "API 返回的照片标注不符合约定，原有数据已保留")
            }
        }
        error("未配置推理缩略图尺寸")
    }

    private fun resizedJpegBase64(uri: Uri, maxEdge: Int): EncodedVlmImage {
        val thumbnail: Bitmap = resolver.loadThumbnail(uri, Size(maxEdge, maxEdge), null)
        return try {
            VlmThumbnailEncoder.encode(thumbnail, maxEdge)
        } finally {
            thumbnail.recycle()
        }
    }
}

private const val VLM_LOG_TAG = "APM.VLM"

object AnnotationRequestFactory {
    fun create(modelName: String, imageBase64: String, protocol: ApiProtocol = ApiProtocol.CHAT): JSONObject =
        ProviderPayload.request(protocol, modelName, AnnotationContract.prompt(), "photo_annotation",
            AnnotationContract.schema(), imageBase64)

    fun createBatch(modelName: String, imageBase64: String, count: Int, protocol: ApiProtocol = ApiProtocol.CHAT): JSONObject =
        ProviderPayload.request(protocol, modelName, BatchAnnotationContract.prompt(count), "photo_annotation_batch",
            BatchAnnotationContract.schema(count), imageBase64, maxTokens = 1536 * count)
}
