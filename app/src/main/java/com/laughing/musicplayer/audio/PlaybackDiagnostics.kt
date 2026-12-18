package com.laughing.musicplayer.audio

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.util.ActivityLogger
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

enum class PlaybackFailureCategory(val logCategory: String, val labelVi: String) {
    NEWPIPE_EXTRACTOR("NEWPIPE_EXTRACTOR", "Trích xuất YouTube"),
    NETWORK_HTTP("NETWORK_HTTP", "Mạng / HTTP"),
    EXOPLAYER_MEDIA3("EXOPLAYER_MEDIA3", "Trình phát Media3"),
    BACKGROUND_EXECUTION("BACKGROUND_EXECUTION", "Thực thi nền"),
    AUDIO_FOCUS("AUDIO_FOCUS", "Tiêu điểm âm thanh"),
    QUEUE_CROSSFADE("QUEUE_CROSSFADE", "Hàng đợi / Crossfade")
}

enum class PlaybackErrorKind(
    val isRetryable: Boolean,
    val shouldRefreshUrl: Boolean,
    val shouldTryFallbackFormat: Boolean
) {
    EXPIRED_URL(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = true),
    HTTP_NOT_FOUND(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = true),
    RATE_LIMITED(isRetryable = true, shouldRefreshUrl = false, shouldTryFallbackFormat = false),
    TIMEOUT(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = true),
    NETWORK_OFFLINE(isRetryable = true, shouldRefreshUrl = false, shouldTryFallbackFormat = false),
    INCOMPLETE_OR_EMPTY(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = true),
    DECODER_OR_FORMAT(isRetryable = true, shouldRefreshUrl = false, shouldTryFallbackFormat = true),
    BEHIND_LIVE_WINDOW(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = false),
    LOGIN_REQUIRED(isRetryable = false, shouldRefreshUrl = false, shouldTryFallbackFormat = false),
    UNAVAILABLE_PERMANENT(isRetryable = false, shouldRefreshUrl = false, shouldTryFallbackFormat = false),
    UNKNOWN(isRetryable = true, shouldRefreshUrl = true, shouldTryFallbackFormat = true)
}

data class ClassifiedPlaybackError(
    val category: PlaybackFailureCategory,
    val kind: PlaybackErrorKind,
    val httpStatusCode: Int?,
    val userMessageVi: String,
    val technicalDetail: String
)

class PermanentYouTubeTrackException(
    val kind: PlaybackErrorKind,
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

class RetryableYouTubeExtractionException(
    val kind: PlaybackErrorKind,
    val httpCode: Int? = null,
    message: String,
    cause: Throwable? = null
) : java.io.IOException(message, cause)

@UnstableApi
object PlaybackDiagnostics {

    private val httpCodeRegex = Regex("(?i)(?:http|response code)\\s*[:=]?\\s*(4\\d\\d|5\\d\\d)\\b")
    private val expireQueryRegex = Regex("(?:[?&])expire=(\\d+)")

    fun parseGoogleVideoExpireMs(url: String?): Long? {
        if (url.isNullOrBlank()) return null
        val match = expireQueryRegex.find(url) ?: return null
        val epochSec = match.groupValues.getOrNull(1)?.toLongOrNull() ?: return null
        return if (epochSec > 0L) epochSec * 1_000L else null
    }

    fun isStreamUrlExpiredOrNearExpiry(
        expiresAtEpochMs: Long?,
        nowEpochMs: Long = System.currentTimeMillis(),
        safetyMarginMs: Long = 90_000L
    ): Boolean {
        if (expiresAtEpochMs == null || expiresAtEpochMs <= 0L) return false
        return nowEpochMs + safetyMarginMs >= expiresAtEpochMs
    }

    fun redactStreamUrlForLogs(url: String?, expiresAtEpochMs: Long? = null): String {
        if (url.isNullOrBlank()) return "none"
        if (url.startsWith("file://") || url.startsWith("/") || url.startsWith("content://")) {
            return "local"
        }
        if (url.startsWith("tg://")) {
            return "tg://[REDACTED]"
        }
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return "http://[REDACTED]"
        val scheme = parsed.scheme ?: "https"
        val host = parsed.host ?: "[unknown-host]"
        val pathPreview = parsed.encodedPath?.take(24).orEmpty()
        val exp = expiresAtEpochMs ?: parseGoogleVideoExpireMs(url)
        val expNote = if (exp != null) " expireEpochSec=${exp / 1000L}" else ""
        return "$scheme://$host$pathPreview?[REDACTED]$expNote"
    }

    fun computeBackoffWithJitterMs(
        attemptIndex: Int,
        baseMs: Long = 600L,
        maxMs: Long = 8_000L,
        jitterFraction: Double = 0.20,
        randomFactor: Double = Math.random()
    ): Long {
        val safeAttempt = attemptIndex.coerceAtLeast(0).coerceAtMost(6)
        val exponential = (baseMs.toDouble() * Math.pow(2.0, safeAttempt.toDouble()))
            .toLong()
            .coerceAtMost(maxMs)
        val boundedRand = randomFactor.coerceIn(0.0, 1.0)
        val signedOffset = (boundedRand * 2.0 - 1.0) * jitterFraction
        return (exponential + (exponential * signedOffset).toLong()).coerceAtLeast(150L)
    }

    fun classifyPlaybackError(
        throwable: Throwable?,
        playbackException: PlaybackException? = throwable as? PlaybackException,
        httpStatusCode: Int? = null,
        isNetworkConnected: Boolean = true,
        source: MusicSource = MusicSource.YOUTUBE_MUSIC
    ): ClassifiedPlaybackError {
        val chain = collectCauseChain(playbackException ?: throwable)
        val detectedHttpCode = httpStatusCode
            ?: chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()?.responseCode
            ?: chain.filterIsInstance<RetryableYouTubeExtractionException>()
                .firstOrNull()?.httpCode
            ?: chain.firstNotNullOfOrNull { t ->
                t.message?.let { msg -> httpCodeRegex.find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            }

        val combinedMsg = chain.mapNotNull { it.message }.joinToString(" | ")
        val lowerMsg = combinedMsg.lowercase(Locale.US)

        val permanentExplicit = chain.filterIsInstance<PermanentYouTubeTrackException>().firstOrNull()
        if (permanentExplicit != null) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                kind = permanentExplicit.kind,
                httpStatusCode = detectedHttpCode,
                userMessageVi = permanentExplicit.message ?: "Nội dung YouTube không khả dụng",
                technicalDetail = permanentExplicit.message ?: permanentExplicit.kind.name
            )
        }

        // 1. Check permanent NewPipeExtractor content restrictions
        val permanentContent = chain.firstOrNull { err ->
            err is AgeRestrictedContentException ||
                err is PrivateContentException ||
                err is GeographicRestrictionException ||
                err is PaidContentException ||
                err is ContentNotAvailableException
        }
        if (permanentContent != null) {
            val friendly = when (permanentContent) {
                is AgeRestrictedContentException -> "Video giới hạn độ tuổi trên YouTube"
                is PrivateContentException -> "Video riêng tư hoặc đã bị khóa"
                is GeographicRestrictionException -> "Nội dung bị giới hạn theo khu vực"
                is PaidContentException -> "Nội dung yêu cầu trả phí"
                else -> "Bài hát không còn khả dụng trên YouTube"
            }
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                kind = PlaybackErrorKind.UNAVAILABLE_PERMANENT,
                httpStatusCode = detectedHttpCode,
                userMessageVi = friendly,
                technicalDetail = "${permanentContent::class.java.simpleName}: ${permanentContent.message.orEmpty()}"
            )
        }

        if (chain.any { it is ReCaptchaException } ||
            lowerMsg.contains("sign in") ||
            lowerMsg.contains("confirm you're not a bot") ||
            lowerMsg.contains("yêu cầu đăng nhập")
        ) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                kind = PlaybackErrorKind.LOGIN_REQUIRED,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "YouTube yêu cầu xác minh/đăng nhập. Vui lòng vào Cài đặt > Nguồn nhạc > Đăng nhập YouTube.",
                technicalDetail = combinedMsg.ifBlank { "LOGIN_REQUIRED" }
            )
        }

        // 2. Check ExoPlayer behind-live-window
        if (playbackException?.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
                kind = PlaybackErrorKind.BEHIND_LIVE_WINDOW,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Luồng phát bị trễ cửa sổ, đang làm mới lại...",
                technicalDetail = playbackException.errorCodeName
            )
        }

        // 3. Check HTTP status codes (403, 404, 410, 429, 5xx)
        when (detectedHttpCode) {
            403, 410 -> return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.EXPIRED_URL,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Liên kết luồng âm thanh đã hết hạn (HTTP $detectedHttpCode)",
                technicalDetail = "HTTP $detectedHttpCode: ${combinedMsg.take(180)}"
            )
            404 -> return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.HTTP_NOT_FOUND,
                httpStatusCode = 404,
                userMessageVi = "Không tìm thấy tệp luồng âm thanh (HTTP 404)",
                technicalDetail = "HTTP 404: ${combinedMsg.take(180)}"
            )
            429 -> return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.RATE_LIMITED,
                httpStatusCode = 429,
                userMessageVi = "YouTube tạm giới hạn tần suất (HTTP 429)",
                technicalDetail = "HTTP 429: ${combinedMsg.take(180)}"
            )
        }

        // 4. Check offline / connectivity / socket exceptions
        val isOfflineCause = !isNetworkConnected ||
            chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } ||
            lowerMsg.contains("unable to resolve host") ||
            lowerMsg.contains("network is unreachable") ||
            lowerMsg.contains("network_offline")
        if (isOfflineCause) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.NETWORK_OFFLINE,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Mất kết nối mạng, đang chờ mạng ổn định lại...",
                technicalDetail = combinedMsg.ifBlank { "NETWORK_OFFLINE" }
            )
        }

        val isTimeoutCause = chain.any {
            it is SocketTimeoutException ||
                it is TimeoutException ||
                it is InterruptedIOException ||
                it is kotlinx.coroutines.TimeoutCancellationException
        } || lowerMsg.contains("timeout") || lowerMsg.contains("hết thời gian")
        if (isTimeoutCause) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.TIMEOUT,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Kết nối tải luồng âm thanh bị quá thời gian",
                technicalDetail = combinedMsg.ifBlank { "TIMEOUT" }
            )
        }

        val isIncompleteOrEmpty = chain.any { it is EOFException } ||
            lowerMsg.contains("empty body") ||
            lowerMsg.contains("incomplete") ||
            lowerMsg.contains("unexpected end of stream") ||
            lowerMsg.contains("truncated")
        if (isIncompleteOrEmpty) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.INCOMPLETE_OR_EMPTY,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Dữ liệu luồng âm thanh bị gián đoạn hoặc trống",
                technicalDetail = combinedMsg.ifBlank { "INCOMPLETE_OR_EMPTY" }
            )
        }

        // 5. Check ExoPlayer / Decoder / Container errors
        val isDecoderOrFormat = chain.any { it is UnrecognizedInputFormatException } ||
            (playbackException != null && playbackException.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
            )) ||
            lowerMsg.contains("unsupported") ||
            lowerMsg.contains("decoder") ||
            lowerMsg.contains("unrecognizedinputformat")
        if (isDecoderOrFormat) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.EXOPLAYER_MEDIA3,
                kind = PlaybackErrorKind.DECODER_OR_FORMAT,
                httpStatusCode = detectedHttpCode,
                userMessageVi = "Định dạng âm thanh không tương thích hoặc giải mã lỗi",
                technicalDetail = playbackException?.errorCodeName ?: combinedMsg.ifBlank { "DECODER_OR_FORMAT" }
            )
        }

        // 6. Check generic NewPipe parsing or missing audio streams
        if (chain.any { it is ParsingException } ||
            lowerMsg.contains("không tìm thấy luồng âm thanh") ||
            lowerMsg.contains("video unavailable") ||
            lowerMsg.contains("not available") ||
            lowerMsg.contains("this video is private")
        ) {
            val isPermanent = lowerMsg.contains("unavailable") ||
                lowerMsg.contains("private") ||
                lowerMsg.contains("thiếu id") ||
                lowerMsg.contains("không tìm thấy luồng âm thanh")
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
                kind = if (isPermanent) PlaybackErrorKind.UNAVAILABLE_PERMANENT else PlaybackErrorKind.UNKNOWN,
                httpStatusCode = detectedHttpCode,
                userMessageVi = if (isPermanent) "Không có luồng âm thanh khả dụng cho bài hát này" else "Lỗi trích xuất dữ liệu YouTube",
                technicalDetail = combinedMsg.ifBlank { "NEWPIPE_EXTRACTOR" }
            )
        }

        // 7. Generic HTTP / Socket / Media3 IO failure
        if (chain.any { it is HttpDataSource.HttpDataSourceException || it is SocketException || it is SSLException } ||
            detectedHttpCode != null
        ) {
            return ClassifiedPlaybackError(
                category = PlaybackFailureCategory.NETWORK_HTTP,
                kind = PlaybackErrorKind.UNKNOWN,
                httpStatusCode = detectedHttpCode,
                userMessageVi = if (detectedHttpCode != null) {
                    "Lỗi mạng khi tải luồng (HTTP $detectedHttpCode)"
                } else {
                    "Kết nối mạng bị gián đoạn khi phát ${source.labelVi}"
                },
                technicalDetail = combinedMsg.ifBlank { "NETWORK_IO" }
            )
        }

        return ClassifiedPlaybackError(
            category = if (playbackException != null) PlaybackFailureCategory.EXOPLAYER_MEDIA3 else PlaybackFailureCategory.NEWPIPE_EXTRACTOR,
            kind = PlaybackErrorKind.UNKNOWN,
            httpStatusCode = detectedHttpCode,
            userMessageVi = combinedMsg.ifBlank { "Không thể phát bài hát hiện tại" },
            technicalDetail = playbackException?.errorCodeName ?: combinedMsg.ifBlank { "UNKNOWN" }
        )
    }

    private fun collectCauseChain(root: Throwable?): List<Throwable> {
        if (root == null) return emptyList()
        val list = ArrayList<Throwable>(6)
        val seen = HashSet<Throwable>()
        var current: Throwable? = root
        while (current != null && seen.add(current) && list.size < 12) {
            list += current
            current = current.cause
        }
        return list
    }

    fun logPlaybackEvent(
        logger: ActivityLogger,
        category: PlaybackFailureCategory,
        level: String,
        trackId: String?,
        source: MusicSource?,
        format: AudioFormat?,
        detail: String,
        httpCode: Int? = null,
        retryCount: Int? = null,
        bufferingMs: Long? = null,
        redactedTarget: String? = null
    ) {
        val parts = buildList {
            if (!trackId.isNullOrBlank()) add("track=$trackId")
            if (source != null) add("src=${source.name}")
            if (format != null) add("fmt=${format.name}")
            if (httpCode != null) add("http=$httpCode")
            if (retryCount != null) add("retry=$retryCount")
            if (bufferingMs != null) add("bufMs=$bufferingMs")
            if (!redactedTarget.isNullOrBlank()) add("target=$redactedTarget")
            add(detail)
        }
        logger.log(category.logCategory, level, parts.joinToString(" | "))
    }
}
