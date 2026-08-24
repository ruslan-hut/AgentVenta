package ua.com.programmer.agentventa.extensions

import okhttp3.HttpUrl
import retrofit2.HttpException

private const val ERROR_BODY_LIMIT = 2000

/**
 * Diagnostic description of an HTTP failure: status, protocol, the *final*
 * request URL (after any redirect) and the truncated response body.
 *
 * Retrofit's [HttpException.message] is only "HTTP <code> <reason>", and the
 * reason phrase is empty over HTTP/2 — which leaves a field report with a bare
 * "HTTP 500" and no way to tell a 1C handler error from a proxy error. The body
 * is where 1C puts its actual error text, so it is worth carrying into the log.
 *
 * Path segments longer than 8 chars are trimmed the same way [trimForLog] trims
 * tokens: the URL shape, scheme and host stay readable while the token/GUID does
 * not land in the uploaded debug log.
 *
 * The error body can only be consumed once — call this at the catch site.
 */
fun HttpException.describe(): String {
    val response = response()
    val raw = response?.raw()
    val parts = buildList {
        raw?.let {
            add(it.protocol.toString())
            add(it.request.url.redactedForLog())
        }
        val body = try {
            response?.errorBody()?.string()
        } catch (_: Exception) {
            null
        }
        if (!body.isNullOrBlank()) add(body.oneLineForLog())
    }
    val status = "HTTP ${code()}"
    return if (parts.isEmpty()) status else "$status: ${parts.joinToString(" | ")}"
}

private fun HttpUrl.redactedForLog(): String {
    val builder = newBuilder().query(null)
    pathSegments.forEachIndexed { index, segment ->
        if (segment.length > 8) builder.setPathSegment(index, segment.trimForLog())
    }
    return builder.build().toString()
}

private fun String.oneLineForLog(): String {
    val collapsed = replace(Regex("\\s+"), " ").trim()
    return if (collapsed.length > ERROR_BODY_LIMIT) {
        collapsed.substring(0, ERROR_BODY_LIMIT) + "…"
    } else {
        collapsed
    }
}
