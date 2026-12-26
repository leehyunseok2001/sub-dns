package top.nulldns.subdns.controller.view;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@RequiredArgsConstructor
public class IndexController {

    /**
     * 메인 페이지 반환
     */
    @GetMapping("/")
    public String index() {
        return "index";
    }

    /**
     * 정지 계정 안내 페이지 반환
     */
    @GetMapping("/banned")
    public String banned() {
        return "banned";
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
