package top.nulldns.subdns.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.config.finalconfig.UserStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByProviderAndProviderId(String provider, String providerId);

    List<User> findByStatus(UserStatus status);

    long countByStatus(UserStatus status);

    long countByCreatedAtGreaterThanEqual(LocalDateTime start);

    List<User> findByProviderIdContaining(String providerId);

    @Query("""
            SELECT u FROM User u
            WHERE (:query IS NULL OR
                   LOWER(CAST(u.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   LOWER(u.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   LOWER(u.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\')
              AND (:status IS NULL OR u.status = :status)
              AND (:provider IS NULL OR LOWER(u.provider) = LOWER(:provider))
              AND (:role IS NULL OR
                   (:role = 'ADMIN' AND EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)) OR
                   (:role = 'USER' AND NOT EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)))
            """)
    Page<User> searchUsersAdmin(
            @Param("query") String query,
            @Param("status") UserStatus status,
            @Param("provider") String provider,
            @Param("role") String role,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT u FROM User u
                    WHERE (:query IS NULL OR
                           LOWER(CAST(u.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\')
                      AND (:status IS NULL OR u.status = :status)
                      AND (:provider IS NULL OR LOWER(u.provider) = LOWER(:provider))
                      AND (:role IS NULL OR
                           (:role = 'ADMIN' AND EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)) OR
                           (:role = 'USER' AND NOT EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)))
                    ORDER BY (SELECT COUNT(d.id) FROM UserDomain d WHERE d.user = u) ASC, u.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(u) FROM User u
                    WHERE (:query IS NULL OR
                           LOWER(CAST(u.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\')
                      AND (:status IS NULL OR u.status = :status)
                      AND (:provider IS NULL OR LOWER(u.provider) = LOWER(:provider))
                      AND (:role IS NULL OR
                           (:role = 'ADMIN' AND EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)) OR
                           (:role = 'USER' AND NOT EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)))
                    """
    )
    Page<User> searchUsersAdminOrderByDomainCountAsc(
            @Param("query") String query,
            @Param("status") UserStatus status,
            @Param("provider") String provider,
            @Param("role") String role,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT u FROM User u
                    WHERE (:query IS NULL OR
                           LOWER(CAST(u.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\')
                      AND (:status IS NULL OR u.status = :status)
                      AND (:provider IS NULL OR LOWER(u.provider) = LOWER(:provider))
                      AND (:role IS NULL OR
                           (:role = 'ADMIN' AND EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)) OR
                           (:role = 'USER' AND NOT EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)))
                    ORDER BY (SELECT COUNT(d.id) FROM UserDomain d WHERE d.user = u) DESC, u.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(u) FROM User u
                    WHERE (:query IS NULL OR
                           LOWER(CAST(u.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                           LOWER(u.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\')
                      AND (:status IS NULL OR u.status = :status)
                      AND (:provider IS NULL OR LOWER(u.provider) = LOWER(:provider))
                      AND (:role IS NULL OR
                           (:role = 'ADMIN' AND EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)) OR
                           (:role = 'USER' AND NOT EXISTS (SELECT 1 FROM Admin a WHERE a.user = u)))
                    """
    )
    Page<User> searchUsersAdminOrderByDomainCountDesc(
            @Param("query") String query,
            @Param("status") UserStatus status,
            @Param("provider") String provider,
            @Param("role") String role,
            Pageable pageable
    );
}
