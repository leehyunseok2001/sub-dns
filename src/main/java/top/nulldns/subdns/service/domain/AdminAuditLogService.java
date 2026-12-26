package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.dto.AdminAuditLogDto;
import top.nulldns.subdns.entity.AdminAuditLog;
import top.nulldns.subdns.repository.AdminAuditLogRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminAuditLogService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 200;
    private static final int MAX_ADMIN_LABEL_LENGTH = 100;
    private static final int MAX_ACTION_TYPE_LENGTH = 50;
    private static final int MAX_TARGET_LENGTH = 255;
    private static final int MAX_DETAIL_LENGTH = 1000;

    private final AdminAuditLogRepository adminAuditLogRepository;

    /**
     * 관리자 쓰기 작업 이력 저장 (저장 실패해도 본 작업은 그대로 진행)
     */
    public void record(Long adminUserId, String adminLabel, String actionType, String target, String detail) {
        try {
            String safeLabel = resolveAdminLabel(adminUserId, adminLabel);
            String safeActionType = normalizeRequired(actionType, "UNKNOWN", MAX_ACTION_TYPE_LENGTH);
            String safeTarget = normalizeRequired(target, "-", MAX_TARGET_LENGTH);
            String safeDetail = normalizeOptional(detail, MAX_DETAIL_LENGTH);

            AdminAuditLog auditLog = AdminAuditLog.builder()
                    .adminUserId(adminUserId)
                    .adminLabel(safeLabel)
                    .actionType(safeActionType)
                    .target(safeTarget)
                    .detail(safeDetail)
                    .build();

            adminAuditLogRepository.save(auditLog);
        } catch (Exception e) {
            log.warn("관리자 감사 로그 저장 실패 (adminUserId={}, actionType={}, target={}): {}",
                    adminUserId, actionType, target, e.getMessage());
        }
    }

    /**
     * 최근 관리자 작업 이력 최신순 조회 (1~200건 제한)
     * @param limit 조회 건수 (0 이하면 기본 20건, 최대 200건)
     */
    public List<AdminAuditLogDto> getRecentLogs(int limit) {
        int effectiveLimit = (limit <= 0) ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        return adminAuditLogRepository.findAllByOrderByCreatedAtDescIdDesc(PageRequest.of(0, effectiveLimit))
                .stream()
                .map(AdminAuditLogDto::from)
                .toList();
    }

    // 관리자 표시명 비어있으면 ID 또는 system으로 보정
    private String resolveAdminLabel(Long adminUserId, String adminLabel) {
        if (adminLabel != null && !adminLabel.isBlank()) {
            return truncate(adminLabel.trim(), MAX_ADMIN_LABEL_LENGTH);
        }
        if (adminUserId != null) {
            return "admin (ID:" + adminUserId + ")";
        }
        return "system";
    }

    // 필수 문자열 trim 및 길이 제한 적용 (비면 fallback 사용)
    private String normalizeRequired(String value, String fallback, int maxLength) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return truncate(value.trim(), maxLength);
    }

    // 선택 문자열 trim 및 길이 제한 적용 (null이면 빈 문자열)
    private String normalizeOptional(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return truncate(value.trim(), maxLength);
    }

    private String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
