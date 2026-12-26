package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.dto.HaveDomainsDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.dto.SubDomainDto;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.util.*;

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

    /**
     * 잘못된 입력 예외 시 400 Bad Request 반환
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Void> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
    }

    /**
     * 분산 락 경합 시 409 Conflict 반환
     */
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<Void> handleConcurrencyFailure(ConcurrencyFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    /**
     * 서브도메인 만료일 연장 요청 처리
     */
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

    /**
     * 서브도메인 및 소속 레코드 삭제 요청 처리
     */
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
        } catch (NoSuchElementException | SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (ConcurrencyFailureException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (Exception e) {
            log.error("서브도메인 삭제 요청 중 에러 발생: {}", e.toString());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /**
     * 도메인 레코드 일괄 동기화
     */
    @PutMapping("/records")
    public ResponseEntity<Void> syncRecords(@RequestBody PDNSDto.SyncRecordsRequest request, HttpSession session) {
        if (!isLoggedIn(session)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (request.getRecords() == null || request.getRecords().isEmpty()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        Long userId = (Long) session.getAttribute("userId");

        try {
            FullDomain fullDomain = FullDomain.of(request.getSubDomain(), request.getZone());
            Map<RecordType, String> desiredRecords = new EnumMap<>(RecordType.class);

            for (PDNSDto.RecordItem item : request.getRecords()) {
                if (item == null || item.getContent() == null || item.getContent().isBlank()) {
                    return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
                }
                RecordType recordType = RecordType.of(item.getType());
                if (desiredRecords.putIfAbsent(recordType, item.getContent()) != null) {
                    return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
                }
            }

            pdnsService.syncRecords(fullDomain, desiredRecords, userId);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (IllegalStateException | ConcurrencyFailureException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        } catch (Exception e) {
            log.error("레코드 일괄 동기화 요청 중 에러 발생: {}", e.toString());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        return ResponseEntity.ok().build();
    }

    /**
     * 로그인 사용자 보유 도메인 목록 조회 (삭제 대기 제외, 없으면 404 반환)
     */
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
                    return new HaveDomainsDto(fd.labelValue(), fd.zoneValue(), d.getExpiryDate(), d.getStatus());
                })
                .toList();

        if (haveDomains.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        return ResponseEntity.ok(haveDomains);
    }

    /**
     * 서브도메인 레코드 목록 조회 (신규 등록 가능한 미소유 도메인은 빈 목록 반환)
     */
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

    /**
     * 서브도메인 라벨의 허용 존별 등록 가능 여부 조회
     */
    @GetMapping("/available-domains/{subDomain}")
    public ResponseEntity<PDNSDto.CanAddSubDomainZones> availableDomains(
            @PathVariable String subDomain, HttpServletRequest request) {
        DomainLabel label = null;
        String displaySubDomain;
        try {
            label = DomainLabel.of(subDomain);
            displaySubDomain = label.value();
        } catch (IllegalArgumentException e) {
            displaySubDomain = subDomain.trim().toLowerCase(Locale.ROOT);
        }

        HttpSession session = request.getSession(false);
        Long userId = (session != null) ? (Long) session.getAttribute("userId") : null;
        boolean isAdmin = checkAdminService.isAdmin(userId);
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
}
