package top.nulldns.subdns.controller.view;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

@Controller
@RequiredArgsConstructor
public class AuthController {
    private final UserService userService;
    private final MaintenanceModeService maintenanceModeService;
    private final CheckAdminService checkAdminService;

    /**
     * 로그인 페이지 반환
     */
    @GetMapping("/login")
    public String login() {
        return "login";
    }

    /**
     * OAuth2 로그인 후처리 (가입자는 세션 생성 후 홈 이동, 미가입자는 가입 페이지로 이동, 점검 중에는 관리자만 허용)
     */
    @GetMapping("/run-login")
    public String loginSuccess(OAuth2AuthenticationToken token, HttpSession session, Model model) {
        String provider = token.getAuthorizedClientRegistrationId();
        String providerId = token.getName();
        boolean maintenance = maintenanceModeService.isMaintenanceEnabled();

        User user = userService.findUser(provider, providerId);

        if (user != null) {
            if (user.getStatus() != UserStatus.ACTIVE) {
                session.invalidate();
                SecurityContextHolder.clearContext();
                return user.isBanned() ? "redirect:/banned" : "redirect:/login";
            }
            if (maintenance && !checkAdminService.isAdmin(user.getId())) {
                session.invalidate();
                SecurityContextHolder.clearContext();
                return "redirect:/maintenance?denied=login";
            }
            session.setAttribute("id", user.getProvider() + user.getProviderId());
            session.setAttribute("userId", user.getId());
            return maintenance ? "redirect:/admin" : "redirect:/";
        } else {
            if (maintenance) {
                session.invalidate();
                SecurityContextHolder.clearContext();
                return "redirect:/maintenance?denied=login";
            }
            model.addAttribute("provider", provider);
            model.addAttribute("providerId", providerId);
            return "signup";
        }
    }

    /**
     * OAuth2 신규 회원가입 처리 후 로그인 세션 생성 (점검 중에는 차단)
     */
    @PostMapping("/signup")
    public String signupPost(OAuth2AuthenticationToken token, HttpSession session) {
        if (maintenanceModeService.isMaintenanceEnabled()) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return "redirect:/maintenance?denied=login";
        }

        String provider = token.getAuthorizedClientRegistrationId();
        String providerId = token.getName();

        // 기존 가입 여부 재확인 (새로고침 중복 가입 방지)
        User user = userService.findUser(provider, providerId);
        if (user == null) {
            user = userService.signup(provider, providerId);
        }

        if (user.getStatus() != UserStatus.ACTIVE) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return user.isBanned() ? "redirect:/banned" : "redirect:/login";
        }

        session.setAttribute("id", user.getProvider() + user.getProviderId());
        session.setAttribute("userId", user.getId());

        return "redirect:/";
    }
}
