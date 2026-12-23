package top.nulldns.subdns.controller.view;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.util.NoSuchElementException;
import java.util.Optional;

@Controller
@RequiredArgsConstructor
public class DomainController {

    private final UserService userService;
    private final UserDomainService userDomainService;
    private final PDNSService pdnsService;
    private final CheckAdminService checkAdminService;

    @GetMapping("/domains")
    public String domains() {
        return "domainList";
    }

    @GetMapping("/domains/detail")
    public String domainDetail(@RequestParam(required = false) String subDomain,
                               @RequestParam(required = false) String zone,
                               HttpSession session,
                               Model model) {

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

        User user;
        try {
            user = userService.getUserById(userId);
        } catch (NoSuchElementException e) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return "redirect:/login";
        }

        boolean isNew;
        Optional<UserDomain> owned = userDomainService.getUserDomain(user, fullDomain);
        if (owned.isPresent()) {
            if (owned.get().getStatus() == Status.DELETE_PENDING) {
                return "redirect:/domains";
            }
            isNew = false;
        } else {
            boolean isAdmin = checkAdminService.isAdmin(userId);
            if (!pdnsService.isAllowZone(fullDomain.zone())
                    || (!isAdmin && !PDNSRecordValidator.isValidLabel(fullDomain.label()))
                    || !userDomainService.canAddSubDomain(fullDomain)) {
                return "redirect:/domains";
            }
            isNew = true;
        }

        model.addAttribute("subDomain", fullDomain.labelValue());
        model.addAttribute("zone", fullDomain.zoneValue());
        model.addAttribute("isNew", isNew);
        model.addAttribute("recordTypes", RecordType.values());
        return "domainDetail";
    }
}
