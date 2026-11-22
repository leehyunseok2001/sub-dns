package top.nulldns.subdns.common.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.UserService;

@Component
@RequiredArgsConstructor
public class BannedInterceptor implements HandlerInterceptor {

    private final UserService userService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        HttpSession session = request.getSession(false);
        if (session != null) {
            Long userId = (Long) session.getAttribute("userId");
            if (userId != null) {
                User user = userService.getUserById(userId);
                if (user.isBanned()) {
                    session.invalidate();
                    response.sendRedirect("/banned");
                    return false;
                }
            }
        }
        return true;
    }
}
