package com.fadevt.kismetcompanion.export

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import okio.source
import java.io.File
import java.util.concurrent.TimeUnit

class WigleUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    data class Result(
        val success: Boolean,
        val httpCode: Int,
        val body: String,
    )

    /**
     * Upload a wiglecsv file to WiGLE via the public API.
     *
     * @param apiName WiGLE-assigned API Name (from wigle.net → Account → API Tokens).
     * @param apiToken paired secret for that name.
     * @param donate when true, tags the upload as donated-to-the-pool; when
     *   false it stays private to the account.
     * @param onProgress invoked with (bytesSent, totalBytes) during the upload
     *   body write. Called from the I/O thread.
     */
    suspend fun upload(
        apiName: String,
        apiToken: String,
        file: File,
        donate: Boolean,
        onProgress: (Long, Long) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val fileBody = ProgressRequestBody(
            file = file,
            contentType = "text/csv".toMediaType(),
            onProgress = onProgress,
        )
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("donate", if (donate) "on" else "off")
            .addFormDataPart("file", file.name, fileBody)
            .build()

        val request = Request.Builder()
            .url(UPLOAD_URL)
            .header("Authorization", Credentials.basic(apiName, apiToken))
            .header("Accept", "application/json")
            .post(multipart)
            .build()

        client.newCall(request).execute().use { response ->
            Result(
                success = response.isSuccessful,
                httpCode = response.code,
                body = response.body?.string() ?: "",
            )
        }
    }

    private class ProgressRequestBody(
        private val file: File,
        private val contentType: okhttp3.MediaType,
        private val onProgress: (Long, Long) -> Unit,
    ) : RequestBody() {
        override fun contentType(): okhttp3.MediaType = contentType
        override fun contentLength(): Long = file.length()

        override fun writeTo(sink: BufferedSink) {
            val total = file.length()
            var written = 0L
            val counting = object : ForwardingSink(sink) {
                override fun write(source: Buffer, byteCount: Long) {
                    super.write(source, byteCount)
                    written += byteCount
                    onProgress(written, total)
                }
            }
            val buffered = counting.buffer()
            file.inputStream().use { input ->
                buffered.writeAll(input.source())
            }
            buffered.flush()
        }
    }

    companion object {
        private const val UPLOAD_URL = "https://api.wigle.net/api/v2/file/upload"
    }
}
