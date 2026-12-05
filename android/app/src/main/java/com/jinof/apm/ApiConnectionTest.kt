package com.jinof.apm

import android.graphics.Bitmap
import android.graphics.Color

/** Uses a generated image and the production contract, never the photo library or database. */
internal object ApiConnectionTest {
    fun run(candidate: InferenceConfig): String {
        val api = ExternalApiClient(candidate, readTimeoutMillis = 60_000)
        val started = System.nanoTime()
        val response = api.use {
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val encoded = try {
                image.eraseColor(Color.rgb(50, 110, 210))
                VlmThumbnailEncoder.encode(image, 64).base64
            } finally { image.recycle() }
            api.complete(AnnotationRequestFactory.create(api.config.modelName, encoded, api.config.protocol))
        }
        try {
            AnnotationContract.parseVlm(response)
        } catch (_: Exception) {
            throw IllegalStateException("模型返回的标注不符合要求，请选择支持图片和结构化输出的模型")
        }
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        return "连接成功：${api.config.modelName} 已通过 1 张图片与结构化输出测试（${elapsedMillis} ms）"
    }
}
