package com.studyroom.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

/**
 * Applies {@link RateLimitService} quotas to the REST API. Runs inside the
 * security chain right after {@link JwtAuthenticationFilter}, so the verified
 * participant is known.
 *
 * <table>
 *   <tr><th>Request</th><th>Counted per</th><th>Quota</th></tr>
 *   <tr><td>POST /api/v1/auth/anonymous</td><td>client IP</td><td>30 / 10 min</td></tr>
 *   <tr><td>POST /api/v1/rooms (create)</td><td>participant</td><td>20 / hour</td></tr>
 *   <tr><td>other POST/PUT/PATCH/DELETE</td><td>participant</td><td>120 / min</td></tr>
 *   <tr><td>GET</td><td>participant</td><td>600 / min</td></tr>
 * </table>
 *
 * <p>Over quota: HTTP 429 with {@code Retry-After}. If Redis is unreachable the
 * request is allowed (fail-open) and logged: the limiter protects the service
 * and must not become a reason for it to go down.</p>
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    record Rule(String scope, long limit, Duration window) { }

    static final Rule AUTH = new Rule("auth", 30, Duration.ofMinutes(10));
    static final Rule CREATE_ROOM = new Rule("room-create", 20, Duration.ofHours(1));
    static final Rule WRITE = new Rule("write", 120, Duration.ofMinutes(1));
    static final Rule READ = new Rule("read", 600, Duration.ofMinutes(1));

    private final RateLimitService limiter;

    public RateLimitFilter(RateLimitService limiter) {
        this.limiter = Objects.requireNonNull(limiter, "limiter");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String method = request.getMethod();
        String path = request.getRequestURI();
        Rule rule;
        String subject;
        if ("POST".equals(method) && path.equals("/api/v1/auth/anonymous")) {
            rule = AUTH;
            subject = clientKey(request.getRemoteAddr());
        } else {
            String participant = participantId();
            if (participant == null) {
                chain.doFilter(request, response); // unauthenticated: SecurityConfig answers 401/403
                return;
            }
            subject = participant;
            if ("POST".equals(method) && path.equals("/api/v1/rooms")) {
                rule = CREATE_ROOM;
            } else if ("GET".equals(method) || "HEAD".equals(method)) {
                rule = READ;
            } else {
                rule = WRITE;
            }
        }

        if (allowed(rule, subject)) {
            chain.doFilter(request, response);
        } else {
            reject(response, rule);
        }
    }

    private boolean allowed(Rule rule, String subject) {
        try {
            return limiter.allow(rule.scope(), subject, rule.limit(), rule.window());
        } catch (DataAccessException | IllegalStateException e) {
            log.warn("Rate limiter unavailable, allowing request (scope={})", rule.scope(), e);
            return true;
        }
    }

    private static String participantId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof JwtService.AnonymousIdentity identity) {
            return identity.participantId().toString();
        }
        return null;
    }

    /** Turns an IPv4/IPv6 address into a Redis-key-safe token. */
    static String clientKey(String address) {
        String cleaned = address == null ? "" : address.replaceAll("[^A-Za-z0-9]", "_");
        if (cleaned.isEmpty()) {
            return "unknown";
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private static void reject(HttpServletResponse response, Rule rule) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(rule.window().toSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"rate_limited\"}");
    }
}
