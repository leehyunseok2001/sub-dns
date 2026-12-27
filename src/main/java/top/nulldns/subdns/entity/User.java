package top.nulldns.subdns.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.base.BaseTimeEntity;

@Entity
@Getter
@Builder(toBuilder = true)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(
        name = "users",
        uniqueConstraints = {
            @UniqueConstraint(
                    name = "uk_users_provider_provider_id",
                    columnNames = {"provider", "provider_id"}
            )
        }
)
public class User extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String provider;

    @Column(name = "provider_id", nullable = false)
    private String providerId;

    @Builder.Default
    @Column(name = "max_domains", nullable = false)
    private int maxDomains = 10;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserStatus status = UserStatus.ACTIVE;

    /**
     * 탈퇴 대기(DELETE_PENDING) 상태로 전환
     */
    public void setDeletePending() {
        this.status = UserStatus.DELETE_PENDING;
    }

    /**
     * 계정 정지(BANNED) 상태 여부
     */
    public boolean isBanned() {
        return this.status == UserStatus.BANNED;
    }

    public void updateStatus(UserStatus status) {
        this.status = status;
    }

    public void updateMaxDomains(int maxDomains) {
        this.maxDomains = maxDomains;
    }
}
