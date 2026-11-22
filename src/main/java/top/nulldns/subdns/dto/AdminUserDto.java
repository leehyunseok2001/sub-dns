package top.nulldns.subdns.dto;

import top.nulldns.subdns.config.finalconfig.UserStatus;

import java.time.LocalDateTime;

public record AdminUserDto(
    Long id,
    String provider,
    String providerId,
    int maxDomains,
    boolean banned,
    UserStatus status,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
}
