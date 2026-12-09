package top.nulldns.subdns;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.service.infra.LockService;
import top.nulldns.subdns.service.infra.StatusRegistryService;

import java.time.LocalDate;
import java.util.*;

@Component
@AllArgsConstructor
@Slf4j
public class SubDNSScheduler {
    private final UserDomainService userDomainService;
    private final DomainRecordService domainRecordService;
    private final PDNSService pdnsService;
    private final LockService lockService;
    private final StatusRegistryService statusRegistryService;
    
    private static final Status[] STATUSES = { Status.ADD_PENDING, Status.UPDATE_PENDING, Status.DELETE_PENDING };

    private static final String LOCK_KEY_PREFIX = "scheduler:";
    private static final String STATUS_IDX = "scheduler:statusIdx";
    private static final int EXPIRY_BATCH_SIZE = 50;

    @Scheduled(cron = "0 5 0 * * *")
    public void deleteExpiryDomain() {
        log.info("Processing expired domain delete");
        String lockKey = LOCK_KEY_PREFIX + "expiry";
        String value = null;
        try {
            value = lockService.lock(lockKey);
        } catch (ConcurrencyFailureException e) {
            // 다른 서버가 이미 처리 중이므로 스킵
            return;
        }

        try {
            runDeleteExpiryDomain();
        } catch (Exception e) {
            log.error("만료 도메인 제거 에러: {}", e.toString());
        } finally {
            if (value != null) {
                lockService.unlock(lockKey, value);
            }
        }
    }

    @Scheduled(cron = "*/30 * * * * *")
    public void pendingDomain() {
        String lockKey = LOCK_KEY_PREFIX + "pending";
        String lockValue = null;
        try {
            lockValue = lockService.lock(lockKey);
        } catch (ConcurrencyFailureException e) {   // 다른 VM or 이전 작업 점유중
            return;
        }

        int idx = 0;
        try {
            // 매 회차마다 다음 PENDING 작업 진행 (인덱스 조회/검증을 try 내부로 이동해 락 누수 차단)
            statusRegistryService.newOrKeepStatus(STATUS_IDX, "0");
            String value = statusRegistryService.getStatus(STATUS_IDX);

            try {
                if (value != null) {
                    idx = Integer.parseInt(value.trim());
                }
            } catch (NumberFormatException ignored) {
                idx = 0;
            }
            if (idx < 0 || idx >= STATUSES.length) {
                idx = 0;
            }

            Status status = STATUSES[idx];

            List<DomainRecord> targetRecords = domainRecordService.getRecordsByStatus(status);
            if (!targetRecords.isEmpty()) {
                pdnsService.modifyPendingRecords(targetRecords, status);
            }

            if (status == Status.ADD_PENDING) {
                cleanupOrphanAddPendingDomains();
            } else if (status == Status.DELETE_PENDING) {
                cleanupDeletePendingDomains();
            }
        } finally {
            // 비숫자 값에서도 안전하게 다음 인덱스로 덮어쓰고, 갱신 예외를 격리해 unlock을 항상 보장
            try {
                int nextIdx = (idx + 1) % STATUSES.length;
                statusRegistryService.setStatus(STATUS_IDX, String.valueOf(nextIdx));
            } catch (Exception e) {
                log.error("PENDING 스케줄러 STATUS_IDX 갱신 실패: {}", e.toString());
            }

            if (lockValue != null) {
                lockService.unlock(lockKey, lockValue);
            }
        }
    }

    private void runDeleteExpiryDomain() {
        log.info("만료된 서브도메인 삭제 시작");

        LocalDate localDate = LocalDate.now();
        int deleted = 0;
        long lastId = 0L;

        while (true) {
            List<UserDomain> deleteDomains = userDomainService.getExpiredDomains(localDate, lastId, EXPIRY_BATCH_SIZE);
            if (deleteDomains.isEmpty()) {
                break;
            }

            Long batchLastId = deleteDomains.get(deleteDomains.size() - 1).getId();
            if (batchLastId == null || batchLastId <= lastId) {
                break;
            }
            lastId = batchLastId;

            List<UserDomain> processable = new ArrayList<>();
            Map<String, String> locks = new LinkedHashMap<>();
            acquireDomainLocks(deleteDomains, processable, locks);

            if (processable.isEmpty()) {
                continue; // 현재 소배치만 잠겨 있으므로 다음 커서(lastId 이후) 배치를 계속 처리
            }

            try {
                List<UserDomain> successList = pdnsService.deleteUserDomains(processable);
                deleted += successList.size();
            } finally {
                releaseDomainLocks(locks);
            }
        }

        log.info("만료된 서브도메인 삭제 완료: {}개", deleted);
    }

    private void cleanupOrphanAddPendingDomains() {
        List<UserDomain> addPendingDomains = userDomainService.getDomainsByStatus(Status.ADD_PENDING);
        if (addPendingDomains.isEmpty()) {
            return;
        }

        List<UserDomain> processable = new ArrayList<>();
        Map<String, String> locks = new LinkedHashMap<>();
        acquireDomainLocks(addPendingDomains, processable, locks);

        if (processable.isEmpty()) {
            return;
        }

        try {
            for (UserDomain domain : processable) {
                UserDomain latest = userDomainService.getUserDomainById(domain.getId());
                if (latest != null
                        && latest.getStatus() == Status.ADD_PENDING
                        && domainRecordService.getRecordsByDomain(latest).isEmpty()) {
                    userDomainService.deleteUserDomain(latest);
                    log.warn("레코드 없는 고아 ADD_PENDING 도메인 정리: {}", latest.getFullDomain());
                }
            }
        } finally {
            releaseDomainLocks(locks);
        }
    }

    private void cleanupDeletePendingDomains() {
        List<UserDomain> deletePendingDomains = userDomainService.getDomainsByStatus(Status.DELETE_PENDING);
        if (deletePendingDomains.isEmpty()) {
            return;
        }

        List<UserDomain> processable = new ArrayList<>();
        Map<String, String> locks = new LinkedHashMap<>();
        acquireDomainLocks(deletePendingDomains, processable, locks);

        if (processable.isEmpty()) {
            return;
        }

        try {
            pdnsService.deleteUserDomains(processable);
        } finally {
            releaseDomainLocks(locks);
        }
    }

    private void acquireDomainLocks(List<UserDomain> domains, List<UserDomain> processable, Map<String, String> locks) {
        for (UserDomain domain : domains) {
            String lockKey = "pdns:" + domain.getLabel().trim().toLowerCase() + "." + domain.getZone().trim().toLowerCase();
            if (locks.containsKey(lockKey)) {
                processable.add(domain);
                continue;
            }
            try {
                String val = lockService.lock(lockKey);
                locks.put(lockKey, val);
                processable.add(domain);
            } catch (ConcurrencyFailureException e) {
                // 잠겨있다면 이번 스케줄에서는 스킵 (다음에 다시 처리됨)
            }
        }
    }

    private void releaseDomainLocks(Map<String, String> locks) {
        for (Map.Entry<String, String> entry : locks.entrySet()) {
            try {
                lockService.unlock(entry.getKey(), entry.getValue());
            } catch (Exception e) {
                log.error("도메인 락 해제 실패 [{}]: {}", entry.getKey(), e.toString());
            }
        }
    }
}
