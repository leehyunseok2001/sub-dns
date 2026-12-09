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
