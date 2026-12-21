package com.example.EasyApply.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * CSRF protection for a cookie-authenticated SPA on another site.
 *
 * <p>State-changing requests must carry {@code X-Requested-With: XMLHttpRequest}. Browsers only let a page add
 * that header after a CORS preflight, which succeeds for allowed origins only, so forms and scripts on other
 * sites can't forge it. A present {@code Origin} header must also be allowed. Stripe webhooks are exempt (they
 * are authenticated by their signature).
 */
public class RequireAjaxHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Requested-With";
    private static final Logger log = LoggerFactory.getLogger(RequireAjaxHeaderFilter.class);
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final List<String> EXEMPT_PATHS = List.of("/easyapply/billing/webhook");

    private final CorsConfigurationSource corsConfigurationSource;

    public RequireAjaxHeaderFilter(CorsConfigurationSource corsConfigurationSource) {
        this.corsConfigurationSource = corsConfigurationSource;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SAFE_METHODS.contains(request.getMethod()) || isExempt(request)) {
            chain.doFilter(request, response);
            return;
        }
        if (!"XMLHttpRequest".equalsIgnoreCase(request.getHeader(HEADER))) {
            reject(response, request, "missing " + HEADER);
            return;
        }
        String origin = request.getHeader("Origin");
        if (origin != null && !isAllowedOrigin(request, origin)) {
            reject(response, request, "origin " + origin);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isExempt(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return EXEMPT_PATHS.contains(path);
    }

    private boolean isAllowedOrigin(HttpServletRequest request, String origin) {
        String self = request.getScheme() + "://" + request.getServerName()
                + (isDefaultPort(request) ? "" : ":" + request.getServerPort());
        if (origin.equalsIgnoreCase(self)) {
            return true;
        }
        CorsConfiguration config = corsConfigurationSource.getCorsConfiguration(request);
        return config != null && config.checkOrigin(origin) != null;
    }

    private static boolean isDefaultPort(HttpServletRequest request) {
        int port = request.getServerPort();
        return port <= 0 || ("http".equals(request.getScheme()) && port == 80) || ("https".equals(request.getScheme()) && port == 443);
    }

    private static void reject(HttpServletResponse response, HttpServletRequest request, String reason) throws IOException {
        log.info("Blocked {} {}: {}", request.getMethod(), request.getRequestURI(), reason);
        JsonErrorWriter.write(response, HttpStatus.FORBIDDEN, ErrorCodes.CSRF_CHECK_FAILED,
                "This request was blocked for your security. Reload the page and try again.");
    }
}
