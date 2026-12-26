package top.nulldns.subdns.common.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.UserService;

import java.util.NoSuchElementException;

@Component
@RequiredArgsConstructor
public class BannedInterceptor implements HandlerInterceptor {

    private final UserService userService;

    /**
     * 로그인 사용자의 계정 존재 및 ACTIVE 상태 검증 (삭제·정지 시 세션 정리 후 차단)
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return true;
        }

        Long userId = (Long) session.getAttribute("userId");
        if (userId == null) {
            return true;
        }

        String acceptHeader = request.getHeader("Accept");
        boolean isHtmlRequest = acceptHeader != null && acceptHeader.contains("text/html");

        // DB에서 유저 조회 (삭제된 계정이면 세션 무효화 후 차단)
        User user;
        try {
            user = userService.getUserById(userId);
        } catch (NoSuchElementException e) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            if (isHtmlRequest) {
                response.sendRedirect("/login");
            } else {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"error\": \"Unauthorized\", \"message\": \"유효하지 않은 세션입니다.\"}");
            }
            return false;
        }

        // 정지·탈퇴 대기 등 비활성 계정은 세션 무효화 후 차단
        if (user.getStatus() != UserStatus.ACTIVE) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            if (isHtmlRequest) {
                response.sendRedirect(user.isBanned() ? "/banned" : "/login");
            } else {
                response.setStatus(HttpStatus.FORBIDDEN.value());
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"error\": \"Forbidden\", \"message\": \"이용이 제한된 계정입니다.\"}");
            }
            return false;
        }

        return true;
    }
}
