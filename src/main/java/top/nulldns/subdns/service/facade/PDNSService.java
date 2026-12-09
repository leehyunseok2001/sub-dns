package top.nulldns.subdns.service.facade;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.config.PdnsProperties;
import top.nulldns.subdns.config.finalconfig.Action;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.InstanceIdProvider;
import top.nulldns.subdns.service.infra.LockService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class PDNSService {
    private final UserService userService;
    private final UserDomainService userDomainService;
    private final DomainRecordService domainRecordService;

    private final RestClient.Builder restClientBuilder;
    private final CheckAdminService checkAdminService;
    private final LockService lockService;
    private final PdnsProperties pdnsProperties;
    private final ExpirationDomainDateService expirationDomainDateService;

    private final StringRedisTemplate stringRedisTemplate;
    private final InstanceIdProvider instanceIdProvider;

    private static final String LOCK_KEY_PREFIX = "pdns:";

    private RestClient restClient;

    @Getter
    private volatile Set<PDNSDto.ZoneName> cachedZoneNames = Set.of();

    /**
     * 초기화 메서드
     */
    @PostConstruct
    private void init() {
        this.restClient = restClientBuilder
                .baseUrl(pdnsProperties.getUrl())
                .defaultHeader("X-API-Key", pdnsProperties.getApiKey())
                .build();

        try {
            this.refreshZones(false);
        } catch (Exception e) {
            log.error("초기 Zone Name 목록 갱신 중 에러 발생: {}", e.toString());
            this.cachedZoneNames = new HashSet<>();
            cachedZoneNames.add(PDNSDto.ZoneName.builder().name("nulldns.top").build());
        }
    }

    /**
     * 정기 Zone Name 목록 갱신
     */
    @Scheduled(cron = "0 0 0 * * ?")
    private void scheduledRefresh() {
        this.refreshZones(false);
    }

    public void refreshZones(boolean isSendEvent) {
        if (isSendEvent) {
            stringRedisTemplate.convertAndSend(PubSubChannel.REFRESH.name(), Event.REFRESH_ZONES.name() + ":" + instanceIdProvider.getInstanceId());
        }

        int maxRetries = 3;
        for (int i = 0; i < maxRetries; i++) {
            try {
                this.cachedZoneNames = this.getRefreshZoneNamesSet();
                return;
            } catch (Exception e) {
                if (i == maxRetries - 1) {
                    log.error("zones 갱신 최종({}회) 실패: {}", maxRetries, e.toString());
                } else {
                    log.warn("zones 갱신 중 에러 발생 (재시도 {}/{}): {}", i + 1, maxRetries, e.toString());
                    try { Thread.sleep(2000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }
        }
    }

    /**
     * 레코드 추가
     * @param subDomain example, www 등 (label)
     * @param zone      nulldns.top, example.com 등
     * @param type      A, CNAME, TXT 등
     * @param content   레코드 값
     * @param userId    userId
     */
    public void addRecord(String subDomain, String zone, String type, String content, Long userId) {
        if (subDomain == null || subDomain.isBlank()
                || zone == null || zone.isBlank()
                || type == null || type.isBlank()
                || content == null || content.isBlank()) {
            throw new IllegalArgumentException("옳바르지 않은 파라미터");
        }
        if (userId == null) {
            throw new IllegalArgumentException("사용자 ID가 비어있습니다.");
        }

        zone = zone.toLowerCase().trim();
        subDomain = subDomain.toLowerCase().trim();
        type = type.toUpperCase().trim();
        String formattedContent = this.modifyContentByType(type, content.trim());
        if (formattedContent == null || formattedContent.isBlank()) {
            throw new IllegalArgumentException("옳바르지 않은 파라미터");
        }
        content = formattedContent.trim();

        String fullDomain = this.buildFullDomain(subDomain, zone);

        // 1. 사용자 단위 락 획득 (사용자당 동시 요청 제어 - 최대 개수 초과 방지)
        String userLockKey = LOCK_KEY_PREFIX + "user:" + userId;
        String userLockValue = lockService.lock(userLockKey);

        try {
            User user = userService.getUserById(userId);
            if (user.getStatus() != UserStatus.ACTIVE) {
                throw new SecurityException("활성 상태의 사용자만 도메인을 등록하거나 수정할 수 있습니다.");
            }

            // 2. 도메인 단위 락 획득 (동일 도메인에 대한 동시 요청 제어 - 하이재킹 및 데이터 불일치 방지)
            String domainLockKey = LOCK_KEY_PREFIX + fullDomain;
            String domainLockValue = lockService.lock(domainLockKey);

            try {
                Optional<UserDomain> existingDomainOpt = userDomainService.getUserDomain(subDomain, zone);
                Set<String> existingRecordTypes = this.getAllRecordTypes(subDomain, zone);

                boolean isAdmin         = checkAdminService.isAdmin(userId),
                        isNewDomain     = existingDomainOpt.isEmpty(),
                        isContentUpdate = existingRecordTypes.contains(type),
                        coexistCNAMEAndOtherType    // 기존 레코드 존재 시 isTypeCNAME XOR alreadyCNAME
                                        = !existingRecordTypes.isEmpty()
                                        && (type.equals("CNAME") ^ existingRecordTypes.contains("CNAME"));

                // 도메인 소유주 체크
                if (!isNewDomain && !userDomainService.isOwnerOfDomain(user, subDomain, zone)) {
                    throw new SecurityException("보유 도메인이 아님에도 수정하려는 절차가 진행중임");
                }
                // 삭제 대기 중인 도메인 수정 차단
                if (!isNewDomain && existingDomainOpt.get().getStatus() == Status.DELETE_PENDING) {
                    throw new IllegalStateException("삭제 대기 중인 도메인에는 레코드를 추가하거나 수정할 수 없습니다.");
                }
                // 삭제 대기 중인 레코드와의 유니크 제약 충돌 및 CNAME 공존 경합 차단
                if (!isNewDomain) {
                    List<DomainRecord> deletePendingRecords = domainRecordService.getRecordsByDomainAndStatus(
                            existingDomainOpt.get(), Status.DELETE_PENDING
                    );
                    if (!deletePendingRecords.isEmpty()) {
                        boolean hasSameTypeDeletePending = false;
                        boolean hasCnameDeletePending = false;
                        for (DomainRecord record : deletePendingRecords) {
                            if (type.equalsIgnoreCase(record.getRecordType())) {
                                hasSameTypeDeletePending = true;
                            }
                            if ("CNAME".equalsIgnoreCase(record.getRecordType())) {
                                hasCnameDeletePending = true;
                            }
                        }
                        if (hasSameTypeDeletePending || hasCnameDeletePending || type.equals("CNAME")) {
                            throw new IllegalStateException("삭제 대기 중인 레코드가 처리 완료된 후 다시 시도해주세요.");
                        }
                    }
                }
                // 최대 레코드수 체크 (새로운 도메인을 추가할 때만 체크)
                if (!isAdmin && isNewDomain && !isNotOverMaxDomains(user)) {
                    throw new IllegalStateException("최대 레코드 수 초과");
                }
                // 파라미터 체크
                if (!isValidArguments(zone, subDomain, type, content, isAdmin)) {
                    throw new IllegalArgumentException("옳바르지 않은 파라미터");
                }
                // 도메인(라벨) 체크
                if (isNewDomain && !isValidLabel(subDomain, isAdmin)) {
                    throw new IllegalArgumentException("옳바르지 않은 서브 도메인");
                }
                // 존 검증
                if (!this.isAllowZone(zone)) {
                    throw new IllegalArgumentException("옳바르지 않은 존");
                }

                // 날짜 설정
                LocalDate expiryDate = null;
                // 신규 도메인은 6개월 or zone 최대 유효 날짜
                if (isNewDomain) {
                    if (isAdmin) {
                        expiryDate = LocalDate.now().plusYears(999);
                    } else {
                        LocalDate maximumDomainDate = expirationDomainDateService.getDomainExpiryDate(zone),
                                  plus6Month = LocalDate.now().plusMonths(6);

                        expiryDate = plus6Month.isBefore(maximumDomainDate) ? plus6Month : maximumDomainDate;
                    }
                }

                // CNAME 레코드는 단독으로만 존재 가능 -> 기존 활성 레코드만 백업 후 지우기
                List<DomainRecord> backupRecords = null;
                if (coexistCNAMEAndOtherType) {
                    List<DomainRecord> existingRecords = domainRecordService.getActiveRecordsByDomain(subDomain, zone);
                    if (!existingRecords.isEmpty()) {
                        Map<DomainRecord, Status> originalStatuses = new IdentityHashMap<>();
                        for (DomainRecord record : existingRecords) {
                            originalStatuses.put(record, record.getStatus());
                        }
                        backupRecords = new ArrayList<>(existingRecords);

                        List<DomainRecord> deletedRecords = this.deleteDomainRecords(existingRecords);
                        if (deletedRecords.size() != existingRecords.size()) {
                            Set<DomainRecord> deletedSet = Collections.newSetFromMap(new IdentityHashMap<>());
                            deletedSet.addAll(deletedRecords);

                            // DB에 삭제 대기 상태로 남아있는 미삭제 레코드는 원래 상태로 복구 (uk_domain_record_unique 충돌 방지)
                            for (DomainRecord record : existingRecords) {
                                if (!deletedSet.contains(record)) {
                                    Status originalStatus = originalStatuses.get(record);
                                    domainRecordService.updateStatus(record, originalStatus != null ? originalStatus : Status.ACTIVE);
                                }
                            }
                            // 실제 삭제된 일부 레코드만 DB 및 PowerDNS에 복원
                            if (!deletedRecords.isEmpty() && !isNewDomain) {
                                this.restoreBackupRecords(user, existingDomainOpt.get(), deletedRecords);
                            }
                            throw new RuntimeException("기존 레코드 삭제에 실패하여 레코드 변경을 중단했습니다.");
                        }
                    }
                }

                // UserDomain 엔티티 확보 (신규 생성 또는 기존 조회)
                UserDomain userDomain;
                if (isNewDomain) {
                    userDomain = userDomainService.createUserDomain(user, subDomain, zone, expiryDate, Status.ADD_PENDING);
                } else {
                    userDomain = existingDomainOpt.get();
                }

                // DomainRecord 등록 or 상태 수정
                DomainRecord domainRecord;
                String previousContent = null;
                Status previousStatus = null;
                try {
                    if (isContentUpdate) {
                        domainRecord = domainRecordService.getRecord(userDomain, type)
                                .orElseThrow(() -> new IllegalStateException("레코드를 찾을 수 없습니다."));
                        previousContent = domainRecord.getContent();
                        previousStatus = domainRecord.getStatus();
                        domainRecordService.updateContentAndSetPending(domainRecord, content);
                    } else {
                        domainRecord = domainRecordService.createRecord(userDomain, type, content, 3600, Status.ADD_PENDING);
                    }
                } catch (RuntimeException e) {
                    if (isNewDomain) {
                        try {
                            userDomainService.deleteUserDomain(userDomain);
                        } catch (Exception cleanupEx) {
                            log.error("신규 UserDomain 보상 삭제 실패 ({}): {}", fullDomain, cleanupEx.toString());
                        }
                    }
                    if (!isContentUpdate && backupRecords != null && !backupRecords.isEmpty()) {
                        try {
                            this.restoreBackupRecords(user, userDomain, backupRecords);
                        } catch (Exception restoreEx) {
                            log.error("기존 레코드 보상 복원 실패 ({}): {}", fullDomain, restoreEx.toString());
                        }
                    }
                    throw e;
                }

                // PDNS 반영
                List<DomainRecord> successRecords = this.actionSubRecordsInPDNS(List.of(domainRecord), Action.REPLACE);

                // 반영 실패 시: DB 롤백 후 예외 던져서 클라이언트에 실패 알림
                if (successRecords.isEmpty()) {
                    if (isContentUpdate) {
                        Status statusToRestore = previousStatus != null ? previousStatus : Status.ACTIVE;
                        domainRecordService.updateContentAndStatus(domainRecord, previousContent, statusToRestore);
                    } else {
                        domainRecordService.deleteRecord(domainRecord);
                        if (isNewDomain) {
                            userDomainService.deleteUserDomain(userDomain);
                        }
                        // CNAME 공존 충돌로 삭제되었던 기존 레코드 복원
                        if (backupRecords != null && !backupRecords.isEmpty()) {
                            this.restoreBackupRecords(user, userDomain, backupRecords);
                        }
                    }
                    throw new RuntimeException("PowerDNS 레코드 반영에 실패했습니다.");
                }

                // 성공한 경우에만 ACTIVE로 전환
                domainRecordService.setStatusActive(domainRecord);
                if (userDomain.getStatus() != Status.ACTIVE) {
                    userDomainService.setStatusActive(userDomain);
                }
            } finally {
                lockService.unlock(domainLockKey, domainLockValue);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }

    public void deleteSubRecord(User user, String subDomain, String zone) {
        String fullDomain = this.buildFullDomain(subDomain, zone);

        String userLockKey = LOCK_KEY_PREFIX + "user:" + user.getId();
        String userLockValue = lockService.lock(userLockKey);

        try {
            User currentUser = userService.getUserById(user.getId());
            if (currentUser.getStatus() != UserStatus.ACTIVE) {
                throw new SecurityException("활성 상태의 사용자만 도메인을 삭제할 수 있습니다.");
            }

            String key = LOCK_KEY_PREFIX + fullDomain;
            String value = lockService.lock(key);

            try {
                UserDomain userDomain = userDomainService.getUserDomain(currentUser, subDomain, zone)
                        .orElseThrow(() -> new NoSuchElementException("삭제하려는 도메인 보유 기록 없음"));

                this.deleteUserDomains(List.of(userDomain));
            } finally {
                lockService.unlock(key, value);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }

    public void modifyPendingRecords(List<DomainRecord> domainRecords, Status status) {
        if (domainRecords.isEmpty()) {
            throw new IllegalArgumentException("추가하려는 도메인 레코드 목록이 비어있음");
        }

        if (!(status.equals(Status.ADD_PENDING) || status.equals(Status.DELETE_PENDING) || status.equals(Status.UPDATE_PENDING))) {
            throw new IllegalArgumentException("옳바르지 않은 상태 파라미터 넘어옴");
        }

        Action action = status.equals(Status.DELETE_PENDING) ? Action.DELETE : Action.REPLACE;
        Map<String, String> keyAndValues = new HashMap<>();

        try {
            // 처리하기 전에 락 시작
            List<DomainRecord> canProcessRecords = new ArrayList<>();
            for (DomainRecord record : domainRecords) {
                UserDomain userDomain = record.getUserDomain();
                if (action.equals(Action.REPLACE) && userDomain.getStatus() == Status.DELETE_PENDING) {
                    log.warn("삭제 대기(DELETE_PENDING) 도메인의 보류 레코드 반영 스킵: {} ({})",
                            userDomain.getFullDomain(), record.getRecordType());
                    continue;
                }

                String fullDomain = userDomain.getFullDomain();
                String key = LOCK_KEY_PREFIX + fullDomain;
                if (keyAndValues.containsKey(key)) {
                    // 이미 이번 배치에서 해당 도메인에 대한 락을 획득했으므로 그대로 통과
                    canProcessRecords.add(record);
                    continue;
                }

                String value;
                try {
                    value = lockService.lock(key);
                } catch (ConcurrencyFailureException e) {
                    // 이미 다른 작업에서 처리중
                    continue;
                }
                canProcessRecords.add(record);
                keyAndValues.put(key, value);
            }

            if (canProcessRecords.isEmpty()) {
                return;
            }

            // 이미 DB에 저장된 레코드 - PDNS에 반영하고 상태 수정
            List<DomainRecord> successRecords = this.actionSubRecordsInPDNS(canProcessRecords, action);
            log.info("{} 레코드 {}개 PDNS 반영 완료", status.name(), successRecords.size());

            if (action.equals(Action.REPLACE) && !successRecords.isEmpty()) {
                domainRecordService.setStatusActive(successRecords);
                Set<UserDomain> activatedDomains = new LinkedHashSet<>();
                for (DomainRecord record : successRecords) {
                    UserDomain userDomain = record.getUserDomain();
                    if (userDomain.getStatus() == Status.ADD_PENDING && activatedDomains.add(userDomain)) {
                        userDomainService.setStatusActive(userDomain);
                    }
                }
            } else if (action.equals(Action.DELETE) && !successRecords.isEmpty()) {
                domainRecordService.deleteRecords(successRecords);

                Set<UserDomain> affectedDomains = new LinkedHashSet<>();
                for (DomainRecord record : successRecords) {
                    affectedDomains.add(record.getUserDomain());
                }
                for (UserDomain userDomain : affectedDomains) {
                    if (domainRecordService.getRecordsByDomain(userDomain).isEmpty()) {
                        userDomainService.deleteUserDomain(userDomain);
                    }
                }
            }
        } finally {
            for (Map.Entry<String, String> entry : keyAndValues.entrySet()) {
                lockService.unlock(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 레코드 삭제 (단위 레코드 목록 기반)
     * @param domainRecords 삭제 대상 레코드 목록
     * @return List<DomainRecord> 삭제 성공한 레코드 목록
     */
    public List<DomainRecord> deleteDomainRecords(List<DomainRecord> domainRecords) {
        if (domainRecords == null || domainRecords.isEmpty()) {
            return List.of();
        }
        domainRecordService.setDeletePending(domainRecords);
        List<DomainRecord> deleteSuccess = this.actionSubRecordsInPDNS(domainRecords, Action.DELETE);
        if (!deleteSuccess.isEmpty()) {
            domainRecordService.deleteRecords(deleteSuccess);
        }
        return deleteSuccess;
    }

    /**
     * 도메인 전체 및 속한 레코드 일괄 삭제
     * @param userDomains 삭제 대상 도메인 목록
     * @return List<UserDomain> 삭제 완료된 도메인 목록
     */
    public List<UserDomain> deleteUserDomains(List<UserDomain> userDomains) {
        if (userDomains == null || userDomains.isEmpty()) {
            return List.of();
        }

        userDomainService.setDeletePending(userDomains);

        Map<UserDomain, List<DomainRecord>> recordsByDomain = new LinkedHashMap<>();
        List<DomainRecord> allRecords = new ArrayList<>();
        for (UserDomain userDomain : userDomains) {
            List<DomainRecord> records = domainRecordService.getRecordsByDomain(userDomain);
            recordsByDomain.put(userDomain, records);
            allRecords.addAll(records);
        }

        Set<DomainRecord> successSet = Collections.newSetFromMap(new IdentityHashMap<>());
        if (!allRecords.isEmpty()) {
            domainRecordService.setDeletePending(allRecords);
            List<DomainRecord> deleteSuccess = this.actionSubRecordsInPDNS(allRecords, Action.DELETE);
            successSet.addAll(deleteSuccess);
        }

        List<UserDomain> fullyDeletedDomains = new ArrayList<>();
        List<DomainRecord> recordsToDeleteForFailedDomains = new ArrayList<>();

        for (Map.Entry<UserDomain, List<DomainRecord>> entry : recordsByDomain.entrySet()) {
            UserDomain userDomain = entry.getKey();
            List<DomainRecord> domainRecords = entry.getValue();

            if (domainRecords.isEmpty() || successSet.containsAll(domainRecords)) {
                fullyDeletedDomains.add(userDomain);
            } else {
                for (DomainRecord record : domainRecords) {
                    if (successSet.contains(record)) {
                        recordsToDeleteForFailedDomains.add(record);
                    }
                }
            }
        }

        if (!recordsToDeleteForFailedDomains.isEmpty()) {
            domainRecordService.deleteRecords(recordsToDeleteForFailedDomains);
        }

        if (!fullyDeletedDomains.isEmpty()) {
            userDomainService.deleteUserDomains(fullyDeletedDomains);
        }

        return fullyDeletedDomains;
    }

    public void deleteSubRecordsByUserId(Long userId) {
        List<UserDomain> userDomains = userDomainService.getUserDomains(userId);
        if (userDomains.isEmpty()) {
            return;
        }

        Map<String, String> domainLocks = new LinkedHashMap<>();
        try {
            for (UserDomain userDomain : userDomains) {
                String fullDomain = this.buildFullDomain(
                        userDomain.getLabel().trim().toLowerCase(),
                        userDomain.getZone().trim().toLowerCase()
                );
                String key = LOCK_KEY_PREFIX + fullDomain;
                if (!domainLocks.containsKey(key)) {
                    domainLocks.put(key, lockService.lock(key));
                }
            }

            List<UserDomain> deletedDomains = this.deleteUserDomains(userDomains);
            if (deletedDomains.size() != userDomains.size()) {
                throw new IllegalStateException("일부 도메인 삭제에 실패하여 계정 삭제를 중단했습니다.");
            }
        } finally {
            for (Map.Entry<String, String> entry : domainLocks.entrySet()) {
                lockService.unlock(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 존 생성
     * @param zoneName 존 이름
     */
    public void createZone(String zoneName) {
        if (!zoneName.endsWith(".")) {
            zoneName = zoneName + ".";
        }

        Map<String, Object> body = Map.of(
                "name", zoneName,
                "kind", "Master",
                "nameservers", List.of()
        );

        restClient.post()
                .uri("zones")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = "";
                    try {
                        errorBody = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    } catch (Exception ignored) {}
                    log.error("PowerDNS API 존 생성 실패 [상태: {}]: {}", res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 존 생성 중 에러 발생: " + res.getStatusCode() + " - " + errorBody);
                })
                .toBodilessEntity();

        log.info("존 생성 완료: {}", zoneName);
        this.refreshZones(true);
    }

    /**
     * 존 삭제
     * @param zoneName 존 이름
     */
    public void deleteZone(String zoneName) {
        restClient.delete()
                .uri("zones/{zone}.", zoneName)
                .header("X-API-Key", pdnsProperties.getApiKey())
                .retrieve()
                .toBodilessEntity();
        log.info("존 삭제 완료: {}", zoneName);
        this.refreshZones(true);
    }

    /**
     * PDNS에 레코드 반영하는 공통 메서드
     * @param domainRecords 도메인 레코드 목록
     * @param action Action (REPLACE, DELETE)
     * @return List<DomainRecord> PDNS 반영 성공한 엔티티 리스트
     */
    private List<DomainRecord> actionSubRecordsInPDNS(List<DomainRecord> domainRecords, Action action) {
        if (action == null) {
            throw new IllegalArgumentException("Action cannot be null");
        }

        // 성공한 엔티티만 담아서 반환함
        List<DomainRecord> successRecords = new ArrayList<>();

        boolean actionIsReplace = Action.REPLACE.equals(action);

        Map<String, List<DomainRecord>> zoneRecordsMap = new HashMap<>();   // 반환 용도
        Map<String, List<PDNSDto.Rrset>> zoneRrsetsMap = new HashMap<>();       // PDNS 요청 용도

        for (DomainRecord domainRecord : domainRecords) {
            UserDomain userDomain = domainRecord.getUserDomain();
            String zone = userDomain.getZone();
            String fullDomain = userDomain.getFullDomain();

            PDNSDto.Rrset.RrsetBuilder builder = PDNSDto.Rrset.builder()
                    .name(buildFqdnForPowerDns(fullDomain))
                    .type(domainRecord.getRecordType())
                    .changeType(action.name());

            if (actionIsReplace) {
                builder = builder.records(List.of(PDNSDto.Record.builder().content(domainRecord.getContent()).build()));
            }

            zoneRrsetsMap.computeIfAbsent(zone, k -> new ArrayList<>()).add(builder.build());
            zoneRecordsMap.computeIfAbsent(zone, k -> new ArrayList<>()).add(domainRecord);
        }

        for (String zone : zoneRrsetsMap.keySet()) {
            try {
                patchModifyRecord(zoneRrsetsMap.get(zone), zone);
            } catch (Exception e) {
                log.error("존 {} 에 대한 레코드 {} 중 {} 작업 실패: {}", zone, zoneRrsetsMap.get(zone).size(), action.name(), e.toString());
                continue;
            }
            try {
                notifyZone(zone);
            } catch (Exception e) {
                log.warn("존 {} 에 대한 Master 반영은 성공했으나 NOTIFY 전송 중 예외 발생: {}", zone, e.toString());
            }
            successRecords.addAll(zoneRecordsMap.get(zone));
        }

        return successRecords;
    }

    /**
     * 레코드 수정/삭제 공통 패치 메서드
     * @param rrsets
     * @param zone
     */
    private void patchModifyRecord(List<PDNSDto.Rrset> rrsets, String zone) {
        restClient.patch().uri("/zones/{zone}.", zone)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("rrsets", rrsets))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    if (res.getStatusCode() == HttpStatus.NOT_FOUND) {
                        log.warn("{} 구역의 {} 데이터는 이미 삭제되었지만 요청이 들어옴", zone, rrsets.toString());
                        return;
                    }

                    String errorBody = "";
                    try {
                        errorBody = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    } catch (Exception ignored) {}

                    log.error("PowerDNS API 통신 에러 [상태: {}]: {}", res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 통신 중 에러 발생: " + res.getStatusCode() + " - " + errorBody);
                })
                .body(Void.class);
    }

    /**
     * 타입에 따른 content 수정
     * @param type      A, CNAME, TXT 등
     * @param content   레코드 값
     * @return String   수정된 content 값
     */
    private String modifyContentByType(String type, String content) {
        return PDNSRecordValidator.formatContentByType(type, content);
    }

    /**
     * Record REPLACE 에 사용되는 파라미터 체크
     * @param zone          nulldns.top, example.com 등
     * @param subDomain     example, www 등
     * @param type          A, CNAME, TXT 등
     * @return boolean      파라미터 유효성 여부
     */
    private boolean isValidArguments(String zone, String subDomain, String type, String content, boolean isAdmin) {
        if (zone == null || subDomain == null || type == null || content == null) {
            return false;
        }
        if (zone.isEmpty() || subDomain.isEmpty() || type.isEmpty() || content.isEmpty()) {
            return false;
        }

        return PDNSRecordValidator.validate(type, content, isAdmin);
    }

    /**
     * 서브 도메인 라벨 유효성 체크
     * @param subDomain     example, www 등
     * @param isAdmin       관리자 여부
     * @return boolean      라벨 유효성 여부
     */
    private boolean isValidLabel(String subDomain, boolean isAdmin) {
        if (isAdmin) {
            return PDNSRecordValidator.isValidLabelAdmin(subDomain);
        } else {
            return PDNSRecordValidator.isValidLabel(subDomain);
        }
    }

    /**
     * PowerDNS API는 FQDN 형태로 도메인 입력 필요 -> 풀 도메인에 . 붙여주는 메서드
     * @param fullDomain example.nulldns.top, www.example.com 등
     * @return String    FQDN 형태의 도메인 문자열
     */
    private String buildFqdnForPowerDns(String fullDomain) {
        if (fullDomain.charAt(fullDomain.length() - 1) != '.') {
            fullDomain = fullDomain + ".";
        }

        return fullDomain;
    }

    /**
     * 풀 도메인 생성
     * @param subDomain    example, www 등
     * @param zone         nulldns.top, example.com 등
     * @return String      풀 도메인 문자열
     */
    public String buildFullDomain(String subDomain, String zone) {
        return subDomain + "." + zone;
    }

    private Set<PDNSDto.ZoneName> getRefreshZoneNamesSet() {
        List<PDNSDto.ZoneName> zones = restClient.get()
                .uri("zones")
                .retrieve()
                .body(new ParameterizedTypeReference<List<PDNSDto.ZoneName>>() {});

        if (zones == null || zones.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 zones가 비어있습니다");
        }

        // PowerDNS API에서 Zone 정보 가져오면 마지막 문자가 . 으로 끝남
        // Set 원소를 제자리 수정하면 hashCode 버킷이 깨지므로 정규화된 새 인스턴스로 불변 Set 구성
        Set<PDNSDto.ZoneName> normalizedZones = new LinkedHashSet<>();
        for (PDNSDto.ZoneName zone : zones) {
            if (zone == null || zone.getName() == null) {
                continue;
            }

            String normalizedName = zone.getName().trim().toLowerCase(Locale.ROOT);
            while (normalizedName.endsWith(".")) {
                normalizedName = normalizedName.substring(0, normalizedName.length() - 1);
            }

            if (!normalizedName.isEmpty()) {
                normalizedZones.add(PDNSDto.ZoneName.builder().name(normalizedName).build());
            }
        }

        if (normalizedZones.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 zones가 비어있습니다");
        }

        return Collections.unmodifiableSet(normalizedZones);
    }

    /**
     * 유저의 최대 도메인 수 초과 체크
     * @param user 유저 정보
     * @return boolean 최대 도메인 수 초과 여부
     */
    private boolean isNotOverMaxDomains(User user) {
        int currentRecords = userDomainService.getOwnedDomainCount(user.getId());

        return currentRecords < user.getMaxDomains();
    }

    /**
     * 특정 서브도메인 및 존의 레코드 타입 전체 반환
     * @param subDomain example, www 등
     * @param zone      nulldns.top 등
     * @return Set<String> 레코드 타입 집합
     */
    public Set<String> getAllRecordTypes(String subDomain, String zone) {
        return domainRecordService.getRecordTypes(subDomain, zone);
    }

    /**
     * 보조 DNS 서버에 변경 사항 알림
     * @param zone 업데이트 된 도메인 존
     */
    private void notifyZone(String zone) {
        restClient.put().uri("/zones/{zone}./notify", zone)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = "";
                    try {
                        errorBody = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    } catch (Exception ignored) {}
                    log.error("{} 구역 NOTIFY 전송 실패 [상태: {}]: {}", zone, res.getStatusCode(), errorBody);
                })
                .toBodilessEntity();
    }

    private boolean isAllowZone(String zone) {
        if (zone == null || zone.isEmpty()) {
            return false;
        }

        for (PDNSDto.ZoneName z : this.cachedZoneNames) {
            if (z.getName().equalsIgnoreCase(zone)) {
                return true;
            }
        }

        return false;
    }

    /**
     * CNAME 충돌 등으로 사전에 삭제되었던 기존 레코드들을 DB 및 PowerDNS에 원상 복구하는 메서드
     */
    private void restoreBackupRecords(User user, UserDomain userDomain, List<DomainRecord> backupRecords) {
        List<DomainRecord> restoredList = new ArrayList<>();
        for (DomainRecord backup : backupRecords) {
            DomainRecord restored = domainRecordService.createRecord(
                    userDomain,
                    backup.getRecordType(),
                    backup.getContent(),
                    backup.getTtl(),
                    Status.ADD_PENDING
            );
            restoredList.add(restored);
        }

        // PowerDNS에 기존 레코드 재반영 (REPLACE)
        List<DomainRecord> restoredSuccess = this.actionSubRecordsInPDNS(restoredList, Action.REPLACE);
        if (!restoredSuccess.isEmpty()) {
            domainRecordService.setStatusActive(restoredSuccess);
            log.info("CNAME 등록 실패로 인한 기존 레코드 {}개 복원 완료: {}", restoredSuccess.size(), userDomain.getFullDomain());
        }
    }
}
