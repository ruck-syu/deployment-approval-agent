package com.deployagent.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects oversized API bodies before Jackson reads them. Bean validation then bounds each field.
 *
 * <p>A chunked body has no declared length, so it is refused with 411 rather than counted while streaming: every real
 * client of this API (the UI's fetch, curl -d, Swagger UI) sends Content-Length, and refusing is simpler than a
 * byte-counting stream wrapper.
 */
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private final long maxBytes;
    private final ObjectMapper objectMapper;

    public RequestSizeLimitFilter(DataSize maxBodySize, ObjectMapper objectMapper) {
        this.maxBytes = maxBodySize.toBytes();
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (length > maxBytes) {
            ProblemResponses.write(response, objectMapper, HttpStatus.PAYLOAD_TOO_LARGE,
                    "Request body is " + length + " bytes; the limit is " + maxBytes);
            return;
        }
        if (length < 0 && request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null) {
            ProblemResponses.write(response, objectMapper, HttpStatus.LENGTH_REQUIRED,
                    "Send the request body with a Content-Length header");
            return;
        }
        chain.doFilter(request, response);
    }
}
