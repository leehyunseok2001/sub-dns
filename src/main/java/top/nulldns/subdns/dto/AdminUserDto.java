package top.nulldns.subdns.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import top.nulldns.subdns.config.finalconfig.UserStatus;

import java.time.LocalDateTime;

public record AdminUserDto(
    Long id,
    String provider,
    String providerId,
    int maxDomains,
    boolean banned,
    UserStatus status,
    @JsonProperty("isAdmin") boolean isAdmin,
    long ownedDomainCount,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
}
