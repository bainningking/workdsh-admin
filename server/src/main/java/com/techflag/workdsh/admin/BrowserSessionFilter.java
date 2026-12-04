package com.techflag.workdsh.admin;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Adds the browser's HttpOnly session to existing API auth without exposing it to JavaScript. */
@Component
public class BrowserSessionFilter extends OncePerRequestFilter {
    public static final String COOKIE_NAME = "workdsh-admin-session";
    private final Set<String> webOrigins;

    public BrowserSessionFilter(@Value("${workdsh.web.origin:http://127.0.0.1:18891}") String webOrigin) {
        this.webOrigins = parseOrigins(webOrigin);
    }

    /** Accepts a comma-separated allow-list, e.g. several LAN/Tailscale addresses of one deployment. */
    static Set<String> parseOrigins(String raw) {
        Set<String> origins = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) continue;
            while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
            origins.add(value);
        }
        return Set.copyOf(origins);
    }

    /**
     * A write request may come from any address the operator opened the console on, so the
     * allow-list is extended by the request's own authority. Cross-site requests are still
     * rejected, and the cookie is SameSite=Strict.
     */
    private boolean allowedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) return false;
        if (webOrigins.contains(origin)) return true;
        String host = request.getHeader("Host");
        return host != null && !host.isBlank()
                && origin.equals(request.getScheme() + "://" + host);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/")) { chain.doFilter(request, response); return; }
        String token = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (COOKIE_NAME.equals(cookie.getName())) { token = cookie.getValue(); break; }
            }
        }
        boolean browserLogin = path.equals("/api/auth/browser-login");
        if (browserLogin || token != null) {
            String site = request.getHeader("Sec-Fetch-Site");
            if ("cross-site".equals(site)) { reject(response, "跨站请求被拒绝"); return; }
            if (!isRead(request.getMethod()) && !allowedOrigin(request)) {
                reject(response, "请求来源未被允许（Origin 校验）。请通过 http://<本机地址>:18891 访问，并确认 WORKDSH_ADMIN_WEB_ORIGIN 包含该地址");
                return;
            }
        }
        if (token == null || request.getHeader("Authorization") != null) {
            chain.doFilter(request, response);
            return;
        }
        String authorization = "Bearer " + token;
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public String getHeader(String name) {
                return "Authorization".equalsIgnoreCase(name) ? authorization : super.getHeader(name);
            }
            @Override public Enumeration<String> getHeaders(String name) {
                return "Authorization".equalsIgnoreCase(name)
                        ? Collections.enumeration(Set.of(authorization)) : super.getHeaders(name);
            }
            @Override public Enumeration<String> getHeaderNames() {
                Set<String> names = new LinkedHashSet<>();
                super.getHeaderNames().asIterator().forEachRemaining(names::add);
                names.add("Authorization");
                return Collections.enumeration(names);
            }
        }, response);
    }

    private static void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(403);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"status\":403,\"message\":\"" + message.replace("\"", "'") + "\"}");
    }

    private static boolean isRead(String method) { return method.equals("GET") || method.equals("HEAD"); }
}
