package top.nulldns.subdns.common.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MaintenanceFilter extends OncePerRequestFilter {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final List<String> EXCLUDED_PATTERNS = List.of(
            "/maintenance",
            "/health",
            "/login",
            "/oauth2/**",
            "/login/oauth2/**",
            "/run-login",
            "/logout",
            "/error",
            "/favicon.ico",
            "/css/**",
            "/js/**",
            "/assets/**",
            "/ObS/**",
            "/*.txt",
            "/*.xml",
            "/*.ico",
            "/*.css",
            "/*.js",
            "/*.png",
            "/*.svg",
            "/naver114d2366f4787248382a17a44f17b76b",
            "/naver114d2366f4787248382a17a44f17b76b.html"
    );

    private final MaintenanceModeService maintenanceModeService;
    private final CheckAdminService checkAdminService;

    public MaintenanceFilter(MaintenanceModeService maintenanceModeService, CheckAdminService checkAdminService) {
        this.maintenanceModeService = maintenanceModeService;
        this.checkAdminService = checkAdminService;
    }

    /**
     * 점검 모드 활성화 시 비관리자 요청을 차단 (HTML은 /maintenance 리다이렉트, API는 503 JSON)
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (maintenanceModeService == null || !maintenanceModeService.isMaintenanceEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        String uri = request.getRequestURI();
        if (isExcludedPath(uri)) {
            filterChain.doFilter(request, response);
            return;
        }

        // 비로그인 요청에 새 세션을 생성하지 않도록 getSession(false)만 사용
        HttpSession session = request.getSession(false);
        Long userId = (session != null) ? (Long) session.getAttribute("userId") : null;
        if (userId != null && checkAdminService != null && checkAdminService.isAdmin(userId)) {
            filterChain.doFilter(request, response);
            return;
        }

        String acceptHeader = request.getHeader("Accept");
        if (acceptHeader != null && acceptHeader.contains("text/html")) {
            response.sendRedirect("/maintenance");
            return;
        }

        MaintenanceModeService.MaintenanceState state = maintenanceModeService.getState();
        Map<String, String> body = new LinkedHashMap<>();
        body.put("error", "Service Unavailable");
        body.put("message", state.message());
        body.put("expectedEnd", MaintenanceModeService.formatExpectedEnd(state.expectedEnd()));

        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader("Retry-After", "300");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(OBJECT_MAPPER.writeValueAsString(body));
    }

    private boolean isExcludedPath(String uri) {
        if (uri == null || uri.isBlank()) {
            return false;
        }
        for (String pattern : EXCLUDED_PATTERNS) {
            if (PATH_MATCHER.match(pattern, uri)) {
                return true;
            }
        }
        return false;
    }
}
