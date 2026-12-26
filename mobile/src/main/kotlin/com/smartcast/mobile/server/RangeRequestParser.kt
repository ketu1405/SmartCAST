package com.smartcast.mobile.server

sealed interface RangeParseResult {
    data object NoRange : RangeParseResult
    data class Valid(val start: Long, val endInclusive: Long) : RangeParseResult {
        val length: Long get() = (endInclusive - start + 1L)
    }
    data object Unsatisfiable : RangeParseResult
}

/**
 * Strict RFC 9110 single-range byte parser (`bytes=start-`, `bytes=start-end`, `bytes=-suffix`).
 */
object RangeRequestParser {

    fun parse(headerValue: String?, totalLength: Long): RangeParseResult {
        if (headerValue.isNullOrBlank()) return RangeParseResult.NoRange
        if (totalLength <= 0L) return RangeParseResult.Unsatisfiable

        val trimmed = headerValue.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return RangeParseResult.Unsatisfiable
        val spec = trimmed.substring(6).trim()
        // Reject multi-range requests cleanly
        if (spec.isEmpty() || spec.contains(',')) return RangeParseResult.Unsatisfiable

        val dash = spec.indexOf('-')
        if (dash < 0) return RangeParseResult.Unsatisfiable

        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()

        return if (startPart.isEmpty()) {
            // Suffix range: bytes=-500
            val suffix = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
            if (suffix <= 0L) return RangeParseResult.Unsatisfiable
            val start = (totalLength - suffix).coerceAtLeast(0L)
            RangeParseResult.Valid(start = start, endInclusive = totalLength - 1L)
        } else {
            val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
            if (start < 0L || start >= totalLength) return RangeParseResult.Unsatisfiable
            val end = if (endPart.isEmpty()) {
                totalLength - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (parsedEnd < start) return RangeParseResult.Unsatisfiable
                parsedEnd.coerceAtMost(totalLength - 1L)
            }
            RangeParseResult.Valid(start = start, endInclusive = end)
        }
    }
}
