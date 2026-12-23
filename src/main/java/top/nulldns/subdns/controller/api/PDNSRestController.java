package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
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
import java.util.Locale;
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

    // 세션 사용자 조회 (삭제된 계정이면 세션·보안 컨텍스트 정리)
    private User findAuthenticatedUserOrInvalidate(HttpSession session) {
        Long userId = (Long) session.getAttribute("userId");
        try {
            return userService.getUserById(userId);
        } catch (NoSuchElementException e) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return null;
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Void> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
    }

    // 분산 락 경합 시 409 Conflict 반환
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<Void> handleConcurrencyFailure(ConcurrencyFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @PatchMapping("/update-record/{subDomain}/{zone}")
    public ResponseEntity<Void> updateRecord(HttpSession session, @PathVariable String subDomain, @PathVariable String zone) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build(); // 로그인 필요
        }

        FullDomain fullDomain = FullDomain.of(subDomain, zone);
        User user = findAuthenticatedUserOrInvalidate(session);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        // throw new ResponseStatusException(STATUS, "MSG") 로 예외 넘어옴 - 로그 남길필요 없다고 판단하여 CATCH 안함
        try {
            userDomainService.renewDate(user, fullDomain);
        } catch (IllegalArgumentException e) {
            log.error("도메인 만료일 갱신 중 만료일 캐시 조회 실패 ({}): {}", fullDomain, e.toString());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/delete-record/{subDomain}/{zone}")
    public ResponseEntity<Void> deleteRecord(HttpSession session, @PathVariable String subDomain, @PathVariable String zone) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        FullDomain fullDomain = FullDomain.of(subDomain, zone);

        User user = findAuthenticatedUserOrInvalidate(session);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            pdnsService.deleteSubRecord(user, fullDomain);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (ConcurrencyFailureException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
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

        List<HaveDomainsDto> haveDomains = userDomainService.getUserDomains(userId).stream()
                .filter(d -> d.getStatus() != Status.DELETE_PENDING)
                .map(d -> {
                    FullDomain fd = d.toFullDomain();
                    return new HaveDomainsDto(fd.labelValue(), fd.zoneValue(), d.getExpiryDate());
                })
                .toList();

        if (haveDomains.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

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

        FullDomain fullDomain = FullDomain.of(subDomain, zone);

        User user = findAuthenticatedUserOrInvalidate(session);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        boolean isDomainOwner = userDomainService.isOwnerOfDomain(user, fullDomain);
        if (!isDomainOwner) {
            if (!pdnsService.isAllowZone(fullDomain.zone())) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
            if (userDomainService.canAddSubDomain(fullDomain)) {
                return ResponseEntity.ok(Collections.emptyList());
            }
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<SubDomainDto> subDomains = domainRecordService.getRecordDTOs(fullDomain);

        return ResponseEntity.ok(subDomains);
    }

    @GetMapping("/available-domains/{subDomain}")
    public ResponseEntity<PDNSDto.CanAddSubDomainZones> availableDomains(@PathVariable String subDomain, HttpSession session) {
        DomainLabel label = null;
        String displaySubDomain;
        try {
            label = DomainLabel.of(subDomain);
            displaySubDomain = label.value();
        } catch (IllegalArgumentException e) {
            displaySubDomain = subDomain == null ? "" : subDomain.trim().toLowerCase(Locale.ROOT);
        }

        boolean isAdmin = checkAdminService.isAdmin((Long) session.getAttribute("userId"));
        boolean isAllowDomain = label != null
                && (isAdmin || PDNSRecordValidator.isValidLabel(label));

        Set<DomainZone> zones = pdnsService.getCachedZones();

        PDNSDto.CanAddSubDomainZones canAddSubDomainZones = PDNSDto.CanAddSubDomainZones.builder()
                .subDomain(displaySubDomain)
                .zones(new ArrayList<>())
                .build();

        for (DomainZone zone : zones) {
            boolean canAdd = false;
            if (isAllowDomain) {
                try {
                    canAdd = userDomainService.canAddSubDomain(FullDomain.of(label, zone));
                } catch (IllegalArgumentException ignored) {
                    canAdd = false;
                }
            }

            canAddSubDomainZones.getZones().add(
                    PDNSDto.ZoneAddCapability.builder()
                            .name(zone.value())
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
            FullDomain fullDomain = FullDomain.of(request.getSubDomain(), request.getZone());
            RecordType recordType = RecordType.of(request.getType());
            pdnsService.addRecord(fullDomain, recordType, request.getContent(), userId);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build(); // 레코드 수 제한 초과
        } catch (ConcurrencyFailureException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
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
