package top.nulldns.subdns.dto;

import top.nulldns.subdns.entity.AdminAuditLog;

import java.time.LocalDateTime;

public record AdminAuditLogDto(
        Long id,
        LocalDateTime createdAt,
        Long adminUserId,
        String adminLabel,
        String actionType,
        String target,
        String detail
) {
    public static AdminAuditLogDto from(AdminAuditLog log) {
        return new AdminAuditLogDto(
                log.getId(),
                log.getCreatedAt(),
                log.getAdminUserId(),
                log.getAdminLabel(),
                log.getActionType(),
                log.getTarget(),
                log.getDetail()
        );
    }
}
