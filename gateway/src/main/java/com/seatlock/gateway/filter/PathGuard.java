package com.seatlock.gateway.filter;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.web.util.UriUtils;

/**
 * Pure rules for request paths the gateway refuses before route lookup (unit-tested on their own).
 *
 * <p>Why bother when no route matches {@code /internal/**}: a path like {@code /api/v1/shows/..%2f..%2finternal/v1/x}
 * matches catalog's {@code /api/v1/shows/**} at the gateway, but a backend that decodes and normalises it could end up
 * serving {@code /internal/v1/x}. Different components disagreeing on what a path means is a classic way around
 * gateways, so ambiguous paths are rejected outright: our API never needs dot segments, encoded slashes, backslashes,
 * empty segments or matrix parameters ({@code ;}).
 */
public final class PathGuard {

    /** What to do with a request path. */
    public enum Verdict { ALLOW, BAD_REQUEST, NOT_FOUND }

    private PathGuard() {
    }

    /** @param rawPath the path exactly as the client sent it (still percent-encoded) */
    public static Verdict check(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return Verdict.ALLOW;
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (lower.contains("\\") || lower.contains(";") || lower.contains("//")
                || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("%00")) {
            return Verdict.BAD_REQUEST;
        }
        for (String segment : lower.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                return Verdict.BAD_REQUEST;
            }
        }
        String decoded;
        try {
            decoded = UriUtils.decode(lower, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedEncoding) {
            return Verdict.BAD_REQUEST;
        }
        if (decoded.equals("/internal") || decoded.startsWith("/internal/")) {
            return Verdict.NOT_FOUND;
        }
        return Verdict.ALLOW;
    }
}
