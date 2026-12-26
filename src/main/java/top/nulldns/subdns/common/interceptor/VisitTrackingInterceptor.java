package top.nulldns.subdns.common.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import top.nulldns.subdns.service.domain.DailyMetricService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Component
@RequiredArgsConstructor
@Slf4j
public class VisitTrackingInterceptor implements HandlerInterceptor {

    private static final String REDIS_KEY_PREFIX = "metrics:uv:";
    private static final Duration KEY_TTL = Duration.ofHours(25);

    private static final List<String> EXCLUDED_PREFIXES = List.of(
            "/admin", "/api/", "/test", "/css/", "/js/", "/assets/", "/ObS/",
            "/error", "/oauth2/", "/login/oauth2/", "/logout"
    );

    private static final List<String> STATIC_EXTENSIONS = List.of(
            ".css", ".js", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".ico",
            ".woff", ".woff2", ".ttf", ".map", ".txt", ".xml", ".json"
    );

    private final StringRedisTemplate stringRedisTemplate;
    private final DailyMetricService dailyMetricService;

    /**
     * 일반 페이지 방문 시 당일 중복 제외한 접속자 수 집계 (Redis 장애 시 스킵)
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        try {
            if (!isTrackableViewRequest(request)) {
                return true;
            }
            if (stringRedisTemplate == null) {
                return true;
            }
            ValueOperations<String, String> valueOps = stringRedisTemplate.opsForValue();
            if (valueOps == null) {
                return true;
            }

            LocalDate today = LocalDate.now();
            String visitorKey = REDIS_KEY_PREFIX + today + ":" + hashVisitorIdentity(resolveVisitorIdentity(request));
            Boolean isFirstVisitToday = valueOps.setIfAbsent(visitorKey, "1", KEY_TTL);
            if (Boolean.TRUE.equals(isFirstVisitToday)) {
                dailyMetricService.incrementVisit(today);
            }
        } catch (Exception e) {
            log.debug("방문자 집계 생략 - fail-open 처리: {}", e.getMessage());
        }
        return true;
    }

    // 관리자·API·정적 리소스 제외하고 실제 뷰 GET 요청만 선별
    private boolean isTrackableViewRequest(HttpServletRequest request) {
        if (request == null || !"GET".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String uri = request.getRequestURI();
        if (uri == null || uri.isBlank()) {
            return false;
        }
        for (String prefix : EXCLUDED_PREFIXES) {
            if (uri.equals(prefix) || uri.startsWith(prefix)) {
                return false;
            }
        }
        String lowerUri = uri.toLowerCase(Locale.ROOT);
        for (String ext : STATIC_EXTENSIONS) {
            if (lowerUri.endsWith(ext)) {
                return false;
            }
        }
        String accept = request.getHeader("Accept");
        if (accept != null && accept.contains("application/json") && !accept.contains("text/html")) {
            return false;
        }
        return true;
    }

    // 세션 ID 우선, 없으면 X-Forwarded-For 또는 원격 IP로 방문자 식별
    private String resolveVisitorIdentity(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getId() != null && !session.getId().isBlank()) {
            return "sid:" + session.getId();
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String firstIp = xff.split(",")[0].trim();
            if (!firstIp.isBlank()) {
                return "ip:" + firstIp;
            }
        }
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? "ip:" + remoteAddr : "unknown";
    }

    // 원본 IP·세션 노출 막으려고 SHA-256 앞 32자리로 해시
    private String hashVisitorIdentity(String rawIdentity) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawIdentity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(rawIdentity.hashCode());
        }
    }
}
