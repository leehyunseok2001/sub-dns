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
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.PdnsProperties;
import top.nulldns.subdns.config.finalconfig.*;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DailyMetricService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.InstanceIdProvider;
import top.nulldns.subdns.service.infra.LockService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.net.http.HttpClient;
import java.time.Duration;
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
    private final DailyMetricService dailyMetricService;

    private static final String LOCK_KEY_PREFIX = "pdns:";
    private static final Duration HTTP_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration HTTP_READ_TIMEOUT = Duration.ofSeconds(10);

    private RestClient restClient;

    @Getter
    private volatile Set<DomainZone> cachedZones = Set.of();

    // 초기화 메서드
    @PostConstruct
    private void init() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(HTTP_CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(HTTP_READ_TIMEOUT);
        this.restClient = restClientBuilder
                .requestFactory(requestFactory)
                .baseUrl(pdnsProperties.getUrl())
                .defaultHeader("X-API-Key", pdnsProperties.getApiKey())
                .build();

        this.refreshZones(false);
        if (this.cachedZones.isEmpty()) {
            log.warn("초기 Zone 목록 갱신에 실패하여 기본 폴백 Zone(nulldns.top)을 적용합니다.");
            this.cachedZones = Set.of(DomainZone.of("nulldns.top"));
        }
    }

    // 정기 Zone Name 목록 갱신
    @Scheduled(cron = "0 0 0 * * ?")
    private void scheduledRefresh() {
        this.refreshZones(false);
    }

    /**
     * PowerDNS 존 목록 캐시 갱신 (최대 3회 재시도)
     * @param isSendEvent true면 다른 서버에도 갱신 이벤트 전파
     */
    public void refreshZones(boolean isSendEvent) {
        if (isSendEvent) {
            stringRedisTemplate.convertAndSend(PubSubChannel.REFRESH.name(), Event.REFRESH_ZONES.name() + ":" + instanceIdProvider.getInstanceId());
        }

        int maxRetries = 3;
        for (int i = 0; i < maxRetries; i++) {
            try {
                this.cachedZones = this.getRefreshZonesSet();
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
     * 사용자 보유 도메인 단건 삭제 (유저·도메인 분산 락 적용)
     */
    public void deleteSubRecord(User user, FullDomain fullDomain) {
        String userLockKey = LOCK_KEY_PREFIX + "user:" + user.getId();
        String userLockValue = lockService.lock(userLockKey);

        try {
            User currentUser = userService.getUserById(user.getId());
            if (currentUser.getStatus() != UserStatus.ACTIVE) {
                throw new SecurityException("활성 상태의 사용자만 도메인을 삭제할 수 있습니다.");
            }

            String key = LockService.domainLockKey(fullDomain);
            String value = lockService.lock(key);

            try {
                UserDomain userDomain = userDomainService.getUserDomain(currentUser, fullDomain)
                        .orElseThrow(() -> new NoSuchElementException("삭제하려는 도메인 보유 기록 없음"));

                this.deleteUserDomains(List.of(userDomain));
            } finally {
                lockService.unlock(key, value);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }

    /**
     * 도메인의 레코드 등록 (존재시 달라진 부분만 골라서 반영)
     * @param desiredRecords 최종 유지할 타입별 레코드 값 (빠진 기존 타입은 삭제)
     */
    public void syncRecords(FullDomain fullDomain, Map<RecordType, String> desiredRecords, Long userId) {
        // 요청 기본 조건 확인 (빈 요청 차단, CNAME과 다른 타입 동시 요청 차단)
        if (desiredRecords.isEmpty()) {
            throw new IllegalArgumentException("최소 1개 이상의 레코드를 선택해야 합니다.");
        }
        if (desiredRecords.containsKey(RecordType.CNAME) && desiredRecords.size() > 1) {
            throw new IllegalArgumentException("CNAME 레코드는 다른 타입과 공존할 수 없습니다.");
        }

        // 동시 요청 막으려고 유저 단위 락 먼저 잡음 (최대 도메인 수 초과 방지)
        String userLockKey = LOCK_KEY_PREFIX + "user:" + userId;
        String userLockValue = lockService.lock(userLockKey);

        try {
            User user = userService.getUserById(userId);
            if (user.getStatus() != UserStatus.ACTIVE) {
                throw new SecurityException("활성 상태의 사용자만 도메인을 등록하거나 수정할 수 있습니다.");
            }

            // 같은 도메인 동시 수정 막으려고 도메인 단위 락 잡음
            String domainLockKey = LockService.domainLockKey(fullDomain);
            String domainLockValue = lockService.lock(domainLockKey);

            try {
                // 이 도메인에 작업해도 되는 상태인지 검증 (소유권, 삭제 대기 여부, 최대 도메인 수, 라벨·존)
                Optional<UserDomain> existingDomainOpt = userDomainService.getUserDomain(fullDomain);
                boolean isAdmin = checkAdminService.isAdmin(userId);
                boolean isNewDomain = existingDomainOpt.isEmpty();

                if (!isNewDomain && !userDomainService.isOwnerOfDomain(user, fullDomain)) {
                    throw new SecurityException("보유 도메인이 아님에도 수정하려는 절차가 진행중임");
                }
                if (!isNewDomain && existingDomainOpt.get().getStatus() == Status.DELETE_PENDING) {
                    throw new IllegalStateException("삭제 대기 중인 도메인에는 레코드를 추가하거나 수정할 수 없습니다.");
                }
                if (!isNewDomain) {
                    List<DomainRecord> deletePendingRecords = domainRecordService.getRecordsByDomainAndStatus(
                            existingDomainOpt.get(), Status.DELETE_PENDING
                    );
                    if (!deletePendingRecords.isEmpty()) {
                        throw new IllegalStateException("삭제 대기 중인 레코드가 처리 완료된 후 다시 시도해주세요.");
                    }
                }
                if (!isAdmin && isNewDomain && !isNotOverMaxDomains(user)) {
                    throw new IllegalStateException("최대 도메인 수 초과");
                }
                if (!isAdmin && isNewDomain && !PDNSRecordValidator.isValidLabel(fullDomain.label())) {
                    throw new IllegalArgumentException("옳바르지 않은 서브 도메인");
                }
                if (!this.isAllowZone(fullDomain.zone())) {
                    throw new IllegalArgumentException("옳바르지 않은 존");
                }

                // 각 type에 해당하는 내용 검증 실행 및 PDNS에 맞는 형태로 변경
                Map<RecordType, String> formattedDesired = new EnumMap<>(RecordType.class);
                for (Map.Entry<RecordType, String> entry : desiredRecords.entrySet()) {
                    RecordType type = entry.getKey();
                    String trimmedContent = entry.getValue().trim();
                    if (!PDNSRecordValidator.validate(type, trimmedContent, isAdmin)) {
                        throw new IllegalArgumentException("옳바르지 않은 파라미터: " + type.value());
                    }
                    formattedDesired.put(type, PDNSRecordValidator.formatContentByType(type, trimmedContent));
                }

                // 이미 존재하는 기존 내용들 파악
                Map<RecordType, DomainRecord> existingMap = new EnumMap<>(RecordType.class);
                if (!isNewDomain) {
                    for (DomainRecord record : domainRecordService.getActiveRecordsByDomain(fullDomain)) {
                        existingMap.put(record.getRecordType(), record);
                    }
                }

                // 최신껄 반영하기 위해 제거 대상 리스트에 담음
                List<DomainRecord> toDelete = new ArrayList<>();
                for (Map.Entry<RecordType, DomainRecord> entry : existingMap.entrySet()) {
                    if (!formattedDesired.containsKey(entry.getKey())) {
                        toDelete.add(entry.getValue());
                    }
                }

                // 새로 넣을 것(toCreate)과 값 바꿀 것(toUpdate) 분류 (실패 시 원복용으로 이전 값·상태도 보관)
                Map<RecordType, String> toCreate = new EnumMap<>(RecordType.class);
                List<DomainRecord> toUpdate = new ArrayList<>();
                Map<DomainRecord, String> previousContents = new IdentityHashMap<>();
                Map<DomainRecord, Status> previousStatuses = new IdentityHashMap<>();

                for (Map.Entry<RecordType, String> entry : formattedDesired.entrySet()) {
                    DomainRecord existing = existingMap.get(entry.getKey());
                    if (existing == null) {
                        toCreate.put(entry.getKey(), entry.getValue());
                    } else if (!entry.getValue().equals(existing.getContent()) || existing.getStatus() != Status.ACTIVE) {
                        previousContents.put(existing, existing.getContent());
                        previousStatuses.put(existing, existing.getStatus());
                        toUpdate.add(existing);
                    }
                }

                // 삭제·추가·수정할 게 하나도 없으면 그대로 끝냄
                if (!isNewDomain && toDelete.isEmpty() && toCreate.isEmpty() && toUpdate.isEmpty()) {
                    if (existingDomainOpt.get().getStatus() != Status.ACTIVE) {
                        userDomainService.setStatusActive(existingDomainOpt.get());
                    }
                    return;
                }

                // 요청에서 빠진 기존 레코드부터 먼저 삭제 (CNAME <-> 다른 타입 바꿀 때 충돌 방지)
                List<DomainRecord> backupDeleted = null;
                if (!toDelete.isEmpty()) {
                    Map<DomainRecord, Status> deleteOriginalStatuses = new IdentityHashMap<>();
                    for (DomainRecord record : toDelete) {
                        deleteOriginalStatuses.put(record, record.getStatus());
                    }
                    backupDeleted = new ArrayList<>(toDelete);

                    List<DomainRecord> deletedRecords = this.deleteDomainRecords(toDelete);
                    // 일부라도 삭제 실패했으면 안 지워진 건 원래 상태로, 지워진 건 다시 복원하고 중단
                    if (deletedRecords.size() != toDelete.size()) {
                        Set<DomainRecord> deletedSet = Collections.newSetFromMap(new IdentityHashMap<>());
                        deletedSet.addAll(deletedRecords);
                        for (DomainRecord record : toDelete) {
                            if (!deletedSet.contains(record)) {
                                Status orig = deleteOriginalStatuses.get(record);
                                domainRecordService.updateStatus(record, orig != null ? orig : Status.ACTIVE);
                            }
                        }
                        if (!deletedRecords.isEmpty()) {
                            this.restoreBackupRecords(existingDomainOpt.get(), deletedRecords);
                        }
                        throw new RuntimeException("기존 레코드 삭제에 실패하여 레코드 변경을 중단했습니다.");
                    }
                }

                // 처음 등록하는 도메인이면 만료일 계산해서 UserDomain 생성, 기존 도메인이면 그대로 사용
                UserDomain userDomain;
                if (isNewDomain) {
                    LocalDate expiryDate;
                    if (isAdmin) {
                        expiryDate = LocalDate.now().plusYears(999);
                    } else {
                        LocalDate maximumDomainDate = expirationDomainDateService.getDomainExpiryDate(fullDomain.zone());
                        LocalDate plus6Month = LocalDate.now().plusMonths(6);
                        expiryDate = plus6Month.isBefore(maximumDomainDate) ? plus6Month : maximumDomainDate;
                    }
                    userDomain = userDomainService.createUserDomain(user, fullDomain, expiryDate, Status.ADD_PENDING);
                } else {
                    userDomain = existingDomainOpt.get();
                }

                // 추가할 건 ADD_PENDING, 수정할 건 UPDATE_PENDING으로 DB에 먼저 기록
                List<DomainRecord> createdRecords = new ArrayList<>();
                List<DomainRecord> upsertRecords = new ArrayList<>();
                try {
                    for (Map.Entry<RecordType, String> entry : toCreate.entrySet()) {
                        DomainRecord created = domainRecordService.createRecord(
                                userDomain, entry.getKey(), entry.getValue(), 3600, Status.ADD_PENDING
                        );
                        createdRecords.add(created);
                        upsertRecords.add(created);
                    }
                    for (DomainRecord record : toUpdate) {
                        domainRecordService.updateContentAndStatus(
                                record, formattedDesired.get(record.getRecordType()), Status.UPDATE_PENDING
                        );
                        upsertRecords.add(record);
                    }
                } catch (RuntimeException e) {
                    // DB 저장 중 에러 나면 방금 만든 것·바꾼 것·신규 도메인·아까 지운 레코드까지 전부 원복
                    if (!createdRecords.isEmpty()) {
                        try { domainRecordService.deleteRecords(createdRecords); } catch (Exception ignored) {}
                    }
                    for (DomainRecord record : toUpdate) {
                        Status prevStatus = previousStatuses.get(record);
                        try {
                            domainRecordService.updateContentAndStatus(
                                    record, previousContents.get(record), prevStatus != null ? prevStatus : Status.ACTIVE
                            );
                        } catch (Exception ignored) {}
                    }
                    if (isNewDomain) {
                        try { userDomainService.deleteUserDomain(userDomain); } catch (Exception ignored) {}
                    }
                    if (backupDeleted != null && !backupDeleted.isEmpty()) {
                        try { this.restoreBackupRecords(userDomain, backupDeleted); } catch (Exception ignored) {}
                    }
                    throw e;
                }

                // DB에 기록한 추가·수정 레코드들을 PowerDNS에 한 번에 반영
                if (!upsertRecords.isEmpty()) {
                    List<DomainRecord> successRecords = this.actionSubRecordsInPDNS(upsertRecords, Action.REPLACE);
                    Set<DomainRecord> successSet = Collections.newSetFromMap(new IdentityHashMap<>());
                    successSet.addAll(successRecords);

                    // PDNS 반영 성공한 레코드만 ACTIVE로 확정
                    if (!successRecords.isEmpty()) {
                        domainRecordService.setStatusActive(successRecords);
                    }

                    // 일부라도 PDNS 반영 실패했으면 실패한 것만 골라서 원복 (추가 건은 삭제, 수정 건은 이전 값 복구)
                    if (successRecords.size() != upsertRecords.size()) {
                        List<DomainRecord> failedCreated = new ArrayList<>();
                        for (DomainRecord record : createdRecords) {
                            if (!successSet.contains(record)) {
                                failedCreated.add(record);
                            }
                        }
                        if (!failedCreated.isEmpty()) {
                            domainRecordService.deleteRecords(failedCreated);
                        }
                        for (DomainRecord record : toUpdate) {
                            if (!successSet.contains(record)) {
                                Status prevStatus = previousStatuses.get(record);
                                domainRecordService.updateContentAndStatus(
                                        record, previousContents.get(record), prevStatus != null ? prevStatus : Status.ACTIVE
                                );
                            }
                        }
                        // 신규 도메인인데 하나도 성공 못했으면 도메인도 삭제
                        if (isNewDomain && successRecords.isEmpty()) {
                            userDomainService.deleteUserDomain(userDomain);
                        }
                        // 아까 지웠던 레코드만 사라지고 도메인에 남은 레코드가 0개가 됐으면 지웠던 것 다시 복원
                        if (backupDeleted != null && !backupDeleted.isEmpty()
                                && domainRecordService.getActiveRecordsByDomain(fullDomain).isEmpty()) {
                            this.restoreBackupRecords(userDomain, backupDeleted);
                        }
                        throw new RuntimeException("PowerDNS 레코드 반영에 실패했습니다.");
                    }
                }

                // 모든 작업이 끝났으니 도메인 상태도 ACTIVE로 확정
                if (userDomain.getStatus() != Status.ACTIVE) {
                    userDomainService.setStatusActive(userDomain);
                }

                // 일일 운영 지표 누적 (신규 도메인 등록 / 레코드 변경)
                LocalDate today = LocalDate.now();
                if (isNewDomain) {
                    dailyMetricService.incrementNewDomain(today);
                }
                dailyMetricService.incrementRecordChange(today);
            } finally {
                lockService.unlock(domainLockKey, domainLockValue);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }

    /**
     * 보류(PENDING) 상태 레코드 일괄 PowerDNS 반영 및 DB 상태 정리
     * @param status 처리할 보류 상태 (DELETE_PENDING이면 삭제, 그 외 REPLACE)
     */
    public void modifyPendingRecords(List<DomainRecord> domainRecords, Status status) {
        Action action = status.equals(Status.DELETE_PENDING) ? Action.DELETE : Action.REPLACE;
        Map<String, String> keyAndValues = new HashMap<>();

        try {
            // 처리하기 전에 락 시작
            List<DomainRecord> canProcessRecords = new ArrayList<>();
            for (DomainRecord record : domainRecords) {
                UserDomain userDomain = record.getUserDomain();
                if (action.equals(Action.REPLACE) && userDomain.getStatus() == Status.DELETE_PENDING) {
                    log.warn("삭제 대기(DELETE_PENDING) 도메인의 보류 레코드 반영 스킵: {} ({})",
                            userDomain.toFullDomain(), record.getRecordType());
                    continue;
                }

                String key = LockService.domainLockKey(userDomain.toFullDomain());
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

            // 반영 성공분 DB 상태 확정 (REPLACE면 ACTIVE 전환, DELETE면 레코드·빈 도메인 정리)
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

    // 레코드 삭제 (단위 레코드 목록 기반, 삭제 성공한 레코드만 반환)
    private List<DomainRecord> deleteDomainRecords(List<DomainRecord> domainRecords) {
        domainRecordService.setDeletePending(domainRecords);
        List<DomainRecord> deleteSuccess = this.actionSubRecordsInPDNS(domainRecords, Action.DELETE);
        if (!deleteSuccess.isEmpty()) {
            domainRecordService.deleteRecords(deleteSuccess);
        }
        return deleteSuccess;
    }

    /**
     * 도메인 전체 및 속한 레코드 일괄 삭제
     * @return {@code List<UserDomain>} 삭제 완료된 도메인 목록
     */
    public List<UserDomain> deleteUserDomains(List<UserDomain> userDomains) {
        // 도메인 삭제 대기 전환 후 하위 레코드 일괄 수집
        userDomainService.setDeletePending(userDomains);

        Map<UserDomain, List<DomainRecord>> recordsByDomain = new LinkedHashMap<>();
        List<DomainRecord> allRecords = new ArrayList<>();
        for (UserDomain userDomain : userDomains) {
            List<DomainRecord> records = domainRecordService.getRecordsByDomain(userDomain);
            recordsByDomain.put(userDomain, records);
            allRecords.addAll(records);
        }

        // 하위 레코드 DELETE_PENDING 전환 후 PDNS 일괄 삭제
        Set<DomainRecord> successSet = Collections.newSetFromMap(new IdentityHashMap<>());
        if (!allRecords.isEmpty()) {
            domainRecordService.setDeletePending(allRecords);
            List<DomainRecord> deleteSuccess = this.actionSubRecordsInPDNS(allRecords, Action.DELETE);
            successSet.addAll(deleteSuccess);
        }

        // 레코드가 전부 지워진 도메인과 부분 실패 도메인 분리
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

        // 부분 실패 도메인은 PDNS 삭제 성공한 레코드만 먼저 DB 정리
        if (!recordsToDeleteForFailedDomains.isEmpty()) {
            domainRecordService.deleteRecords(recordsToDeleteForFailedDomains);
        }

        // 완전히 삭제된 도메인 DB 제거 및 삭제 지표 누적
        if (!fullyDeletedDomains.isEmpty()) {
            userDomainService.deleteUserDomains(fullyDeletedDomains);
            LocalDate today = LocalDate.now();
            for (int i = 0; i < fullyDeletedDomains.size(); i++) {
                dailyMetricService.incrementDeletedOrExpired(today);
            }
        }

        return fullyDeletedDomains;
    }

    /**
     * 유저 보유 도메인·레코드 전체 삭제 (일부라도 실패 시 예외 발생)
     */
    public void deleteSubRecordsByUserId(Long userId) {
        List<UserDomain> userDomains = userDomainService.getUserDomains(userId);
        if (userDomains.isEmpty()) {
            return;
        }

        // 보유 도메인 전체에 대해 분산 락 선점
        Map<String, String> domainLocks = new LinkedHashMap<>();
        try {
            for (UserDomain userDomain : userDomains) {
                String key = LockService.domainLockKey(userDomain.toFullDomain());
                if (!domainLocks.containsKey(key)) {
                    domainLocks.put(key, lockService.lock(key));
                }
            }

            // 일괄 삭제 실행 (일부라도 실패하면 계정 삭제 중단)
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
     * 관리자 정합성 점검용: 특정 존의 PowerDNS RRSet 목록 조회
     */
    public List<PDNSDto.ZoneRrset> getZoneRrsets(DomainZone zone) {
        PDNSDto.ZoneDetail detail = restClient.get()
                .uri("zones/{zone}", zone.toFqdn())
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = readErrorBody(res);
                    log.error("PowerDNS API 존 상세 조회 실패 [존: {}, 상태: {}]: {}", zone, res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 존 조회 실패: " + res.getStatusCode());
                })
                .body(PDNSDto.ZoneDetail.class);

        if (detail == null || detail.getRrsets() == null) {
            return List.of();
        }
        return detail.getRrsets();
    }

    /**
     * 관리자 정합성 동기화용: DB 레코드를 PowerDNS에 REPLACE 재등록
     * @return {@code List<DomainRecord>} PDNS 반영 성공한 레코드 목록
     */
    public List<DomainRecord> replaceDomainRecordsInPDNS(List<DomainRecord> domainRecords) {
        return this.actionSubRecordsInPDNS(domainRecords, Action.REPLACE);
    }

    /**
     * 관리자 TTL 수정용: 단건 레코드의 변경된 TTL을 PowerDNS RRSet에 즉시 동기화
     */
    public void syncRecordTtlInPDNS(DomainRecord record) {
        List<DomainRecord> applied = this.actionSubRecordsInPDNS(List.of(record), Action.REPLACE);
        if (applied.isEmpty()) {
            throw new IllegalStateException("PowerDNS 레코드 TTL 동기화에 실패했습니다.");
        }
        dailyMetricService.incrementRecordChange(LocalDate.now());
    }

    /**
     * 관리자 정합성 동기화용: DB에 없는 PowerDNS 전용 레코드를 PowerDNS에서 직접 삭제
     */
    public void deleteRrsetFromPDNS(FullDomain fullDomain, RecordType recordType) {
        PDNSDto.Rrset rrset = PDNSDto.Rrset.builder()
                .name(fullDomain.toFqdn())
                .type(recordType)
                .changeType(Action.DELETE.name())
                .build();
        this.patchModifyRecord(List.of(rrset), fullDomain.zone());
        try {
            this.notifyZone(fullDomain.zone());
        } catch (Exception e) {
            log.warn("존 {} 에 대한 PDNS 전용 레코드 삭제 후 NOTIFY 전송 중 예외 발생: {}", fullDomain.zone(), e.toString());
        }
    }

    /**
     * 존 생성 (생성 후 전체 서버 존 캐시 갱신 전파)
     */
    public void createZone(DomainZone zone) {
        String fqdn = zone.toFqdn();

        Map<String, Object> body = Map.of(
                "name", fqdn,
                "kind", "Master",
                "nameservers", List.of()
        );

        restClient.post()
                .uri("zones")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = readErrorBody(res);
                    log.error("PowerDNS API 존 생성 실패 [상태: {}]: {}", res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 존 생성 중 에러 발생: " + res.getStatusCode() + " - " + errorBody);
                })
                .toBodilessEntity();

        log.info("존 생성 완료: {}", fqdn);
        this.refreshZones(true);
    }

    /**
     * 존 삭제 (삭제 후 전체 서버 존 캐시 갱신 전파)
     */
    public void deleteZone(DomainZone zone) {
        restClient.delete()
                .uri("zones/{zone}", zone.toFqdn())
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = readErrorBody(res);
                    log.error("PowerDNS API 존 삭제 실패 [상태: {}]: {}", res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 존 삭제 중 에러 발생: " + res.getStatusCode() + " - " + errorBody);
                })
                .toBodilessEntity();
        log.info("존 삭제 완료: {}", zone.value());
        this.refreshZones(true);
    }

    // PowerDNS API 에러 응답 본문을 안전하게 문자열로 읽기
    private String readErrorBody(org.springframework.http.client.ClientHttpResponse res) {
        try {
            return new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    // PDNS에 레코드 반영하는 공통 메서드 (성공한 엔티티만 반환)
    private List<DomainRecord> actionSubRecordsInPDNS(List<DomainRecord> domainRecords, Action action) {
        // 성공한 엔티티만 담아서 반환함
        List<DomainRecord> successRecords = new ArrayList<>();

        boolean actionIsReplace = Action.REPLACE.equals(action);

        Map<DomainZone, List<DomainRecord>> zoneRecordsMap = new LinkedHashMap<>();   // 반환 용도
        Map<DomainZone, List<PDNSDto.Rrset>> zoneRrsetsMap = new LinkedHashMap<>();   // PDNS 요청 용도

        // 존 단위로 묶어서 PDNS 요청용 RRSet 구성
        for (DomainRecord domainRecord : domainRecords) {
            UserDomain userDomain = domainRecord.getUserDomain();
            FullDomain fullDomain = userDomain.toFullDomain();
            DomainZone zone = fullDomain.zone();

            PDNSDto.Rrset.RrsetBuilder builder = PDNSDto.Rrset.builder()
                    .name(fullDomain.toFqdn())
                    .type(domainRecord.getRecordType())
                    .changeType(action.name());

            if (actionIsReplace) {
                builder = builder
                        .ttl(domainRecord.getTtl())
                        .records(List.of(PDNSDto.Record.builder().content(domainRecord.getContent()).build()));
            }

            zoneRrsetsMap.computeIfAbsent(zone, k -> new ArrayList<>()).add(builder.build());
            zoneRecordsMap.computeIfAbsent(zone, k -> new ArrayList<>()).add(domainRecord);
        }

        // 존별로 PATCH 반영 후 보조 DNS에 NOTIFY 전송
        for (DomainZone zone : zoneRrsetsMap.keySet()) {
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

    // 레코드 수정/삭제 공통 패치 메서드
    private void patchModifyRecord(List<PDNSDto.Rrset> rrsets, DomainZone zone) {
        restClient.patch().uri("/zones/{zone}", zone.toFqdn())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("rrsets", rrsets))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    if (res.getStatusCode() == HttpStatus.NOT_FOUND) {
                        log.warn("{} 구역의 {} 데이터는 이미 삭제되었지만 요청이 들어옴", zone, rrsets.toString());
                        return;
                    }

                    String errorBody = readErrorBody(res);

                    log.error("PowerDNS API 통신 에러 [상태: {}]: {}", res.getStatusCode(), errorBody);
                    throw new IllegalStateException("PowerDNS API 통신 중 에러 발생: " + res.getStatusCode() + " - " + errorBody);
                })
                .body(Void.class);
    }

    // PowerDNS에서 전체 존 목록 조회 후 유효한 존만 정규화해서 반환
    private Set<DomainZone> getRefreshZonesSet() {
        List<PDNSDto.ZoneName> zones = restClient.get()
                .uri("zones")
                .retrieve()
                .body(new ParameterizedTypeReference<List<PDNSDto.ZoneName>>() {});

        if (zones == null || zones.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 zones가 비어있습니다");
        }

        Set<DomainZone> normalizedZones = new LinkedHashSet<>();
        for (PDNSDto.ZoneName zone : zones) {
            if (zone == null || zone.getName() == null) {
                continue;
            }
            try {
                normalizedZones.add(DomainZone.of(zone.getName()));
            } catch (IllegalArgumentException e) {
                log.warn("유효하지 않은 PowerDNS Zone 이름 무시: {}", zone.getName());
            }
        }

        if (normalizedZones.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 zones가 비어있습니다");
        }

        return Collections.unmodifiableSet(normalizedZones);
    }

    // 유저의 최대 도메인 수 초과 체크 (초과 전이면 true)
    private boolean isNotOverMaxDomains(User user) {
        int currentRecords = userDomainService.getOwnedDomainCount(user.getId());

        return currentRecords < user.getMaxDomains();
    }

    // 보조 DNS 서버에 변경 사항 알림
    private void notifyZone(DomainZone zone) {
        restClient.put().uri("/zones/{zone}/notify", zone.toFqdn())
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    String errorBody = readErrorBody(res);
                    log.error("{} 구역 NOTIFY 전송 실패 [상태: {}]: {}", zone, res.getStatusCode(), errorBody);
                })
                .toBodilessEntity();
    }

    /**
     * 등록 가능한 존인지 캐시 목록 기준 확인
     */
    public boolean isAllowZone(DomainZone zone) {
        return zone != null && this.cachedZones.contains(zone);
    }

    // CNAME 충돌 등으로 사전에 삭제되었던 기존 레코드들을 DB 및 PowerDNS에 원상 복구하는 메서드
    private void restoreBackupRecords(UserDomain userDomain, List<DomainRecord> backupRecords) {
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
            log.info("CNAME 등록 실패로 인한 기존 레코드 {}개 복원 완료: {}", restoredSuccess.size(), userDomain.toFullDomain());
        }
    }
}
