package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import top.nulldns.subdns.dto.HaveDomainsDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.dto.SubDomainDto;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/api")
public class PDNSRestController {
    private final PDNSService pdnsService;
    private final UserDomainService userDomainService;
    private final DomainRecordService domainRecordService;
    private final UserService userService;
    private final CheckAdminService checkAdminService;

    private boolean isLoggedIn(HttpSession session) {
        return session.getAttribute("userId") != null && session.getAttribute("id") != null;
    }

    @PatchMapping("/update-record/{subDomain}/{zone}")
    public ResponseEntity<Void> updateRecord(HttpSession session, @PathVariable String subDomain, @PathVariable String zone) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build(); // 로그인 필요
        }

        Long userId = (Long) session.getAttribute("userId");

        // throw new ResponseStatusException(STATUS, "MSG") 로 예외 넘어옴 - 로그 남길필요 없다고 판단하여 CATCH 안함
        userDomainService.renewDate(userService.getUserById(userId), subDomain, zone);

        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/delete-record/{subDomain}/{zone}")
    public ResponseEntity<Void> deleteRecord(HttpSession session, @PathVariable String subDomain, @PathVariable String zone) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Long userId = (Long) session.getAttribute("userId");
        User user = userService.getUserById(userId);

        try {
            pdnsService.deleteSubRecord(user, subDomain, zone);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (Exception e) {
            log.error("서브도메인 삭제 요청 중 에러 발생: {}", e.toString());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    @GetMapping("/my-domains")
    public ResponseEntity<List<HaveDomainsDto>> myDomains(HttpSession session) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Long userId = (Long) session.getAttribute("userId");

        List<UserDomain> userDomains = userDomainService.getUserDomains(userId);
        if (userDomains.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        List<HaveDomainsDto> haveDomains = userDomains.stream()
                .map(d -> new HaveDomainsDto(d.getLabel(), d.getZone(), d.getExpiryDate()))
                .toList();

        return ResponseEntity.ok(haveDomains);
    }

    @GetMapping("/get-records/{subDomain}/{zone}")
    public ResponseEntity<List<SubDomainDto>> getRecords(
            @PathVariable String subDomain,
            @PathVariable String zone,
            HttpSession session) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String label = subDomain == null ? "" : subDomain.trim().toLowerCase();
        String normalizedZone = zone == null ? "" : zone.trim().toLowerCase();
        if (label.isEmpty() || normalizedZone.isEmpty()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        Long userId = (Long) session.getAttribute("userId");
        User user;
        try {
            user = userService.getUserById(userId);
        } catch (NoSuchElementException e) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        boolean isDomainOwner = userDomainService.isOwnerOfDomain(user, label, normalizedZone);
        if (!isDomainOwner) {
            boolean isAllowedZone = pdnsService.getCachedZoneNames().stream()
                    .anyMatch(z -> z != null && z.getName() != null && z.getName().equalsIgnoreCase(normalizedZone));
            if (!isAllowedZone) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
            if (userDomainService.canAddSubDomain(label, normalizedZone)) {
                return ResponseEntity.ok(Collections.emptyList());
            }
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<SubDomainDto> subDomains = domainRecordService.getRecordDTOs(label, normalizedZone);

        return ResponseEntity.ok(subDomains);
    }

    @GetMapping("/available-domains/{subDomain}")
    public ResponseEntity<PDNSDto.CanAddSubDomainZones> availableDomains(@PathVariable String subDomain, HttpSession session) {
        if (subDomain != null) {
            subDomain = subDomain.toLowerCase().trim();
        }
        boolean isAdmin = checkAdminService.isAdmin((Long) session.getAttribute("userId"));

        boolean isAllowDomain = isAdmin ? PDNSRecordValidator.isValidLabelAdmin(subDomain)
                                        : PDNSRecordValidator.isValidLabel(subDomain);

        Set<PDNSDto.ZoneName> zoneNames = pdnsService.getCachedZoneNames();

        PDNSDto.CanAddSubDomainZones canAddSubDomainZones = PDNSDto.CanAddSubDomainZones.builder()
                .subDomain(subDomain)
                .zones(new ArrayList<>())
                .build();

        for (PDNSDto.ZoneName zone : zoneNames) {
            String zoneName = zone.getName();

            boolean canAdd = isAllowDomain && userDomainService.canAddSubDomain(subDomain, zoneName);

            canAddSubDomainZones.getZones().add(
                    PDNSDto.ZoneAddCapability.builder()
                            .name(zoneName)
                            .canAdd(canAdd)
                            .build()
            );
        }

        return ResponseEntity.ok(canAddSubDomainZones);
    }

    @PostMapping("/add-record")
    public ResponseEntity<Void> addRecord(@RequestBody PDNSDto.AddRecordRequest request, HttpSession session) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Long userId = (Long) session.getAttribute("userId");

        try {
            pdnsService.addRecord(request.getSubDomain(), request.getZone(), request.getType(), request.getContent(), userId);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build(); // 레코드 수 제한 초과
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
