package com.smartcast.mobile.server

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.smartcast.protocol.MediaType
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CompiledSlide
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

data class RegisteredMedia(
    val id: String,
    val uri: Uri,
    val mimeType: String,
    val type: MediaType,
    val fileSizeBytes: Long,
    val localFile: File? = null,
    val pendingReady: Deferred<File?>? = null
)

/**
 * Embedded Ktor 3.6.x CIO HTTP server streaming local `content://` URIs directly with
 * strict RFC 9110 `206 Partial Content` Range support (zero full-file copying).
 */
class MediaHttpServer(
    private val context: Context,
    private val mediaRegistry: ConcurrentHashMap<String, RegisteredMedia>,
    private val sessionTokenProvider: () -> String,
    private val slideProvider: (Int) -> CompiledSlide? = { null },
    private val configProvider: () -> SlideshowConfig = { SlideshowConfig() }
) {
    private val downscaler = PhotoDownscaler(context)
    val collageRenderer = CollageBitmapRenderer(context)
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var boundPort: Int = 0

    suspend fun start(): Int {
        server?.let { if (boundPort > 0) return boundPort }

        val created = embeddedServer(CIO, host = "0.0.0.0", port = 0) {
            routing {
                head("${ProtocolConstants.MEDIA_STREAM_PREFIX}/{itemId}") {
                    if (!isAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@head
                    }
                    handleMediaHead(call)
                }

                get("${ProtocolConstants.MEDIA_STREAM_PREFIX}/{itemId}") {
                    if (!isAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    handleMediaGet(call)
                }

                get("${ProtocolConstants.PHOTO_THUMB_PREFIX}/{itemId}") {
                    if (!isAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    handlePhotoGet(call)
                }

                get("${ProtocolConstants.BENCHMARK_PATH_PREFIX}/{bytes}") {
                    if (!isAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    handleBenchmarkGet(call)
                }

                // --- Universal DLNA / UPnP endpoints (URL-path token auth; no custom headers required) ---
                head("/s/{token}/media/{itemId}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@head
                    }
                    applyDlnaHeaders(call, isVideo = true)
                    handleMediaHead(call)
                }

                get("/s/{token}/media/{itemId}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    applyDlnaHeaders(call, isVideo = true)
                    handleMediaGet(call)
                }

                head("/s/{token}/photo/{itemId}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@head
                    }
                    applyDlnaHeaders(call, isVideo = false)
                    call.response.header(HttpHeaders.ContentType, "image/jpeg")
                    call.respond(HttpStatusCode.OK)
                }

                get("/s/{token}/photo/{itemId}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    applyDlnaHeaders(call, isVideo = false)
                    handlePhotoGet(call)
                }

                head("/s/{token}/slide/{slideIndex}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@head
                    }
                    applyDlnaHeaders(call, isVideo = false)
                    call.response.header(HttpHeaders.ContentType, "image/jpeg")
                    call.respond(HttpStatusCode.OK)
                }

                get("/s/{token}/slide/{slideIndex}") {
                    if (!isPathTokenAuthorized(call)) {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                    applyDlnaHeaders(call, isVideo = false)
                    handleDlnaSlideGet(call)
                }
            }
        }.start(wait = false)

        server = created
        boundPort = created.engine.resolvedConnectors().firstOrNull()?.port ?: 0
        Log.i(TAG, "MediaHttpServer listening on port $boundPort")
        return boundPort
    }

    fun getMediaBaseUrl(): String? {
        if (boundPort <= 0) return null
        val ip = findActiveLanIpv4() ?: return null
        return "http://$ip:$boundPort"
    }

    private fun isAuthorized(call: ApplicationCall): Boolean {
        val expected = sessionTokenProvider()
        if (expected.isBlank()) return false
        val provided = call.request.headers[ProtocolConstants.HEADER_SESSION_TOKEN]
            ?: call.request.queryParameters[ProtocolConstants.QUERY_TOKEN]
        return provided == expected
    }

    private fun isPathTokenAuthorized(call: ApplicationCall): Boolean {
        val expected = sessionTokenProvider()
        if (expected.isBlank()) return false
        return call.parameters["token"] == expected
    }

    private fun applyDlnaHeaders(call: ApplicationCall, isVideo: Boolean) {
        // CORS headers required by Google Cast Default Media Receiver & some webOS/Tizen players
        call.response.header("Access-Control-Allow-Origin", "*")
        call.response.header("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
        call.response.header("Access-Control-Allow-Headers", "Range, Content-Type")
        if (isVideo) {
            call.response.header("transferMode.dlna.org", "Streaming")
            call.response.header(
                "contentFeatures.dlna.org",
                "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
            )
        } else {
            call.response.header("transferMode.dlna.org", "Interactive")
            call.response.header(
                "contentFeatures.dlna.org",
                "DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000"
            )
        }
    }

    private suspend fun handleDlnaSlideGet(call: ApplicationCall) {
        val idx = call.parameters["slideIndex"]?.toIntOrNull()
            ?: return call.respond(HttpStatusCode.BadRequest)
        val slide = slideProvider(idx) ?: return call.respond(HttpStatusCode.NotFound)
        val jpegBytes = collageRenderer.renderSlideJpeg(
            slide = slide,
            config = configProvider(),
            uriLookup = { itemId -> mediaRegistry[itemId]?.uri }
        ) ?: return call.respond(HttpStatusCode.NotFound)

        call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
        call.respondBytes(jpegBytes, ContentType.Image.JPEG, HttpStatusCode.OK)
    }

    private suspend fun awaitResolvedEntry(id: String): RegisteredMedia? {
        val entry = mediaRegistry[id] ?: return null
        val pending = entry.pendingReady ?: return entry
        pending.await()
        return mediaRegistry[id] ?: entry
    }

    private suspend fun handleMediaHead(call: ApplicationCall) {
        val id = call.parameters["itemId"] ?: return call.respond(HttpStatusCode.BadRequest)
        val entry = awaitResolvedEntry(id) ?: return call.respond(HttpStatusCode.NotFound)

        val total = resolveTotalLength(entry)
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.response.header(HttpHeaders.Connection, "keep-alive")
        if (total > 0L) {
            call.response.header(HttpHeaders.ContentLength, total.toString())
        }
        call.response.header(HttpHeaders.ContentType, entry.mimeType)
        call.respond(HttpStatusCode.OK)
    }

    private suspend fun handleMediaGet(call: ApplicationCall) {
        val id = call.parameters["itemId"] ?: return call.respond(HttpStatusCode.BadRequest)
        val entry = awaitResolvedEntry(id) ?: return call.respond(HttpStatusCode.NotFound)

        val local = entry.localFile?.takeIf { it.exists() && it.length() > 0L }
        val afd = if (local == null) {
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openAssetFileDescriptor(entry.uri, "r") }.getOrNull()
            } ?: return call.respond(HttpStatusCode.NotFound)
        } else {
            null
        }

        val totalLength = local?.length() ?: resolveTotalLength(entry, afd)
        if (totalLength <= 0L) {
            runCatching { afd?.close() }
            return call.respond(HttpStatusCode.InternalServerError, "Unable to determine stream size")
        }

        val contentType = runCatching { ContentType.parse(entry.mimeType) }
            .getOrDefault(ContentType.Application.OctetStream)

        val rangeResult = RangeRequestParser.parse(
            call.request.headers[HttpHeaders.Range],
            totalLength
        )

        when (rangeResult) {
            is RangeParseResult.Unsatisfiable -> {
                runCatching { afd?.close() }
                call.response.header(HttpHeaders.ContentRange, "bytes */$totalLength")
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
            }

            is RangeParseResult.Valid -> {
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                call.response.header(
                    HttpHeaders.ContentRange,
                    "bytes ${rangeResult.start}-${rangeResult.endInclusive}/$totalLength"
                )
                call.response.header(HttpHeaders.Connection, "keep-alive")
                streamSource(
                    call = call,
                    localFile = local,
                    afd = afd,
                    contentType = contentType,
                    status = HttpStatusCode.PartialContent,
                    startOffset = rangeResult.start,
                    length = rangeResult.length
                )
            }

            RangeParseResult.NoRange -> {
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                call.response.header(HttpHeaders.Connection, "keep-alive")
                streamSource(
                    call = call,
                    localFile = local,
                    afd = afd,
                    contentType = contentType,
                    status = HttpStatusCode.OK,
                    startOffset = 0L,
                    length = totalLength
                )
            }
        }
    }

    private suspend fun streamSource(
        call: ApplicationCall,
        localFile: File?,
        afd: AssetFileDescriptor?,
        contentType: ContentType,
        status: HttpStatusCode,
        startOffset: Long,
        length: Long
    ) {
        try {
            call.respondBytesWriter(
                contentType = contentType,
                status = status,
                contentLength = length
            ) {
                withContext(Dispatchers.IO) {
                    val input = if (localFile != null) {
                        FileInputStream(localFile)
                    } else {
                        FileInputStream(afd!!.fileDescriptor)
                    }
                    input.use { stream ->
                        val channel = stream.channel
                        val baseOffset = if (localFile != null) 0L else afd!!.startOffset.coerceAtLeast(0L)
                        channel.position(baseOffset + startOffset)
                        val buffer = ByteArray(STREAM_CHUNK_BYTES)
                        var remaining = length
                        while (remaining > 0L) {
                            val toRead = min(buffer.size.toLong(), remaining).toInt()
                            val read = stream.read(buffer, 0, toRead)
                            if (read <= 0) break
                            writeFully(buffer, 0, read)
                            remaining -= read
                        }
                        flush()
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal on ExoPlayer seek/skip
        } catch (_: IOException) {
            // Normal when client closes socket mid-stream during seek
        } catch (t: Throwable) {
            Log.d(TAG, "Stream closed: ${t.message}")
        } finally {
            runCatching { afd?.close() }
        }
    }

    private suspend fun handlePhotoGet(call: ApplicationCall) {
        val id = call.parameters["itemId"] ?: return call.respond(HttpStatusCode.BadRequest)
        val entry = mediaRegistry[id] ?: return call.respond(HttpStatusCode.NotFound)

        val w = call.request.queryParameters["w"]?.toIntOrNull() ?: 1920
        val h = call.request.queryParameters["h"]?.toIntOrNull() ?: 1080
        val q = call.request.queryParameters["q"]?.toIntOrNull() ?: 85

        val jpegBytes = downscaler.encodeDownscaledJpeg(
            uri = entry.uri,
            isVideo = entry.type == MediaType.VIDEO,
            requestedWidth = w,
            requestedHeight = h,
            quality = q
        ) ?: return call.respond(HttpStatusCode.NotFound)

        call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
        call.respondBytes(jpegBytes, ContentType.Image.JPEG, HttpStatusCode.OK)
    }

    private suspend fun handleBenchmarkGet(call: ApplicationCall) {
        val requested = call.parameters["bytes"]?.toIntOrNull()
            ?: ProtocolConstants.BENCHMARK_DEFAULT_BYTES
        val clamped = requested.coerceIn(1024, MAX_BENCHMARK_BYTES)
        val chunk = ByteArray(STREAM_CHUNK_BYTES) { i -> ((i * 31 + 17) and 0xFF).toByte() }

        call.response.header(HttpHeaders.CacheControl, "no-store")
        try {
            call.respondBytesWriter(
                contentType = ContentType.Application.OctetStream,
                status = HttpStatusCode.OK,
                contentLength = clamped.toLong()
            ) {
                var remaining = clamped
                while (remaining > 0) {
                    val toWrite = min(chunk.size, remaining)
                    writeFully(chunk, 0, toWrite)
                    remaining -= toWrite
                }
                flush()
            }
        } catch (_: IOException) {
            // Ignored
        }
    }

    private fun resolveTotalLength(entry: RegisteredMedia, afd: AssetFileDescriptor? = null): Long {
        if (afd != null) {
            if (afd.length >= 0L) return afd.length
            val stat = afd.parcelFileDescriptor.statSize
            if (stat >= 0L) return stat
        }
        if (entry.fileSizeBytes > 0L) return entry.fileSizeBytes
        return runCatching {
            context.contentResolver.query(
                entry.uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun findActiveLanIpv4(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeIp = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
            ?.linkAddresses
            ?.mapNotNull { it.address as? Inet4Address }
            ?.firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
        if (!activeIp.isNullOrBlank()) return activeIp

        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { it.isUp && !it.isLoopback }
                ?.flatMap { it.inetAddresses.toList() }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }

    fun stop() {
        runCatching { server?.stop(gracePeriodMillis = 200L, timeoutMillis = 800L) }
        server = null
        boundPort = 0
    }

    private companion object {
        const val TAG = "MediaHttpServer"
        const val STREAM_CHUNK_BYTES = 256 * 1024
        const val MAX_BENCHMARK_BYTES = 16 * 1024 * 1024
    }
}
