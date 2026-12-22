package com.platform.identity.api.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Development aid: logs the incoming method, URI, {@code Idempotency-Key} and body, then the outgoing status and body.
 * It does nothing unless this class is enabled at {@code DEBUG} (the {@code com.platform.identity} logger level), and the
 * body is passed through untouched either way. It runs right after the correlation filter, so every line carries
 * {@code TID} and {@code SID} from the MDC. Bodies are truncated; actuator and API-doc paths are skipped.
 * Never enable it in production: request bodies may contain customer data.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class HttpDebugLoggingFilter extends OncePerRequestFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpDebugLoggingFilter.class);
    private static final int MAX_LOGGED_BODY_CHARS = 2000;
    private static final Set<String> SKIPPED_PREFIXES = Set.of("/actuator", "/v3/api-docs", "/swagger-ui");
    /** Credentials, tokens and personal data (phone numbers, names) travel in these bodies: never logged, even in development. */
    private static final Set<String> REDACTED_BODY_PREFIXES = Set.of("/api/v1/auth/", "/api/v1/users/");
    private static final java.util.regex.Pattern PHONE_QUERY = java.util.regex.Pattern.compile("(phone=)[^&]*");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!LOGGER.isDebugEnabled()) {
            return true;
        }
        String path = request.getRequestURI();
        return SKIPPED_PREFIXES.stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        CachedBodyRequest cached = new CachedBodyRequest(request);
        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        long start = System.nanoTime();
        boolean redact = REDACTED_BODY_PREFIXES.stream().anyMatch(request.getRequestURI()::startsWith);
        LOGGER.debug("HTTP request: {} {} Idempotency-Key={} body={}", request.getMethod(), describeUri(request),
                request.getHeader("Idempotency-Key"), redact ? "<redacted>" : printable(cached.body(), cached.charset()));
        try {
            chain.doFilter(cached, wrapped);
            LOGGER.debug("HTTP response: {} {} {} in {} ms body={}", request.getMethod(), describeUri(request),
                    wrapped.getStatus(), elapsedMillis(start),
                    redact ? "<redacted>" : printable(wrapped.getContentAsByteArray(), charsetOf(wrapped)));
        } catch (ServletException | IOException | RuntimeException e) {
            LOGGER.debug("HTTP request failed: {} {} after {} ms ({})", request.getMethod(), describeUri(request),
                    elapsedMillis(start), e.getClass().getSimpleName());
            throw e;
        } finally {
            wrapped.copyBodyToResponse();
        }
    }

    private static String describeUri(HttpServletRequest request) {
        String query = request.getQueryString();
        return query == null ? request.getRequestURI()
                : request.getRequestURI() + "?" + PHONE_QUERY.matcher(query).replaceAll("$1<masked>");
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static Charset charsetOf(HttpServletResponse response) {
        try {
            return Charset.forName(response.getCharacterEncoding());
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String printable(byte[] body, Charset charset) {
        if (body.length == 0) {
            return "<empty>";
        }
        String text = new String(body, charset);
        if (text.length() <= MAX_LOGGED_BODY_CHARS) {
            return text;
        }
        return text.substring(0, MAX_LOGGED_BODY_CHARS) + "... (truncated, " + text.length() + " chars)";
    }

    /** Reads the request body once so it can be logged and still be consumed by the controller. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            request.getInputStream().transferTo(buffer);
            this.body = buffer.toByteArray();
        }

        byte[] body() {
            return body;
        }

        Charset charset() {
            String encoding = getCharacterEncoding();
            try {
                return encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            } catch (RuntimeException e) {
                return StandardCharsets.UTF_8;
            }
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(jakarta.servlet.ReadListener listener) {
                    throw new UnsupportedOperationException("Asynchronous reads are not supported");
                }

                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return source.read(target, offset, length);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body), charset()));
        }
    }
}
