package top.nulldns.subdns.controller.view;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import java.util.Map;

@Controller
public class IndexController {

    private final MaintenanceModeService maintenanceModeService;

    @Autowired
    public IndexController(MaintenanceModeService maintenanceModeService) {
        this.maintenanceModeService = maintenanceModeService;
    }

    public IndexController() {
        this(null);
    }

    /**
     * 메인 페이지 반환
     */
    @GetMapping("/")
    public String index() {
        return "index";
    }

    /**
     * 로드밸런서 헬스체크 응답 (점검 모드와 무관하게 200 UP 반환)
     */
    @GetMapping("/health")
    @ResponseBody
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "UP"));
    }

    /**
     * 서비스 점검 안내 페이지 반환 (점검 OFF면 홈으로 리다이렉트, ON이면 503 + Retry-After)
     */
    @GetMapping("/maintenance")
    public String maintenance(
            @RequestParam(name = "denied", required = false) String denied,
            HttpServletResponse response,
            Model model
    ) {
        if (maintenanceModeService == null || !maintenanceModeService.isMaintenanceEnabled()) {
            return "redirect:/";
        }
        MaintenanceModeService.MaintenanceState state = maintenanceModeService.getState();
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader("Retry-After", "300");
        model.addAttribute("maintenanceMessage", state.message());
        model.addAttribute("maintenanceExpectedEnd", MaintenanceModeService.formatExpectedEnd(state.expectedEnd()));
        model.addAttribute("loginDenied", "login".equals(denied));
        return "maintenance";
    }

    /**
     * 정지 계정 안내 페이지 반환
     */
    @GetMapping("/banned")
    public String banned() {
        return "banned";
    }

    /**
     * 이용 가이드 페이지 반환
     */
    @GetMapping("/guide")
    public String guide() {
        return "guide";
    }

    /**
     * 자주 묻는 질문(FAQ) 페이지 반환
     */
    @GetMapping("/faq")
    public String faq() {
        return "faq";
    }

    /**
     * 이용약관 페이지 반환
     */
    @GetMapping("/terms")
    public String terms() {
        return "terms";
    }

    /**
     * 개인정보처리방침 페이지 반환
     */
    @GetMapping("/privacy")
    public String privacy() {
        return "privacy";
    }

}
