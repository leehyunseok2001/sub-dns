package top.nulldns.subdns.controller.view;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class AdminController {

    /**
     * 관리자 대시보드 페이지 반환
     */
    @GetMapping("/admin")
    public String adminPage() {
        return "admin";
    }
}
