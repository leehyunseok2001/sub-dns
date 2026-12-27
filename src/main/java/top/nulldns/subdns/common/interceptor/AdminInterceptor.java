package top.nulldns.subdns.common.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import top.nulldns.subdns.service.domain.CheckAdminService;

@Component
@RequiredArgsConstructor
public class AdminInterceptor implements HandlerInterceptor {

    private final CheckAdminService checkAdminService;

    /**
     * 관리자 권한 체크 (비관리자면 HTML은 홈 리다이렉트, API는 403 반환)
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        HttpSession session = request.getSession(false);
        Long userId = (session != null) ? (Long) session.getAttribute("userId") : null;

        if (userId == null || !checkAdminService.isAdmin(userId)) {
            String acceptHeader = request.getHeader("Accept");

            if (acceptHeader != null && acceptHeader.contains("text/html")) {
                response.sendRedirect("/");
            } else {
                response.setStatus(HttpStatus.FORBIDDEN.value());
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"error\": \"Forbidden\", \"message\": \"Access Denied\"}");
            }
            return false;
        }

        return true;
    }
}
