package com.platform.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

public class CorrelationFilter extends OncePerRequestFilter {

    public static final String HEADER_TID = "X-TID";
    public static final String HEADER_SID = "X-SID";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        try {
            LogContext.init(
                    request.getHeader(HEADER_TID),
                    request.getHeader(HEADER_SID)
            );
            response.setHeader(HEADER_TID, LogContext.getTid());
            response.setHeader(HEADER_SID, LogContext.getSid());

            filterChain.doFilter(request, response);
        } finally {
            LogContext.clear();
        }
    }
}
