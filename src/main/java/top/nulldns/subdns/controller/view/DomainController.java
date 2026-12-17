package top.nulldns.subdns.controller.view;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;

@Controller
@RequiredArgsConstructor
public class DomainController {

    private final UserService userService;
    private final UserDomainService userDomainService;

    @GetMapping("/domains")
    public String domains() {
        return "domainList";
    }

    @GetMapping("/domains/detail")
    public String domainDetail(@RequestParam(required = false) String subDomain,
                               @RequestParam(required = false) String zone,
                               HttpSession session,
                               Model model) {

        boolean isNew = true;

        // 도메인 상세 조회 시 권한 체크
        if (subDomain != null && zone != null) {
            Long userId = (Long) session.getAttribute("userId");
            if (userId == null) {
                return "redirect:/login";
            }

            FullDomain fullDomain;
            try {
                fullDomain = FullDomain.of(subDomain, zone);
            } catch (IllegalArgumentException e) {
                return "redirect:/domains";
            }

            User user = userService.getUserById(userId);

            boolean isOwner = userDomainService.isOwnerOfDomain(user, fullDomain);
            boolean canAdd = userDomainService.canAddSubDomain(fullDomain);

            if (!isOwner && !canAdd) {
                return "redirect:/domains";
            }

            isNew = !isOwner;
            subDomain = fullDomain.labelValue();
            zone = fullDomain.zoneValue();
        }

        model.addAttribute("subDomain", subDomain);
        model.addAttribute("zone", zone);
        model.addAttribute("isNew", isNew);
        model.addAttribute("recordTypes", RecordType.values());
        return "domainDetail";
    }
}
