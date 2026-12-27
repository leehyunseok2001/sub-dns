package top.nulldns.subdns.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface UserDomainRepository extends JpaRepository<UserDomain, Long> {

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT u FROM UserDomain u WHERE u.user.id = :userId")
    List<UserDomain> findByUserId(@Param("userId") Long userId);

    Optional<UserDomain> findByLabelAndZone(String label, String zone);

    Optional<UserDomain> findByUserAndLabelAndZone(User user, String label, String zone);

    boolean existsByLabelAndZone(String label, String zone);

    boolean existsByLabelAndZoneAndUser(String label, String zone, User user);

    @Query("SELECT count(u) FROM UserDomain u WHERE u.user.id = :userId")
    int countByUserId(@Param("userId") Long userId);

    /**
     * 여러 사용자의 보유 도메인 수 일괄 집계 ([userId, count] 배열 목록)
     */
    @Query("SELECT d.user.id, COUNT(d) FROM UserDomain d WHERE d.user.id IN :userIds GROUP BY d.user.id")
    List<Object[]> countDomainsByUserIds(@Param("userIds") List<Long> userIds);

    List<UserDomain> findByStatus(Status status);

    @EntityGraph(attributePaths = {"user"})
    List<UserDomain> findByZone(String zone);

    List<UserDomain> findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(LocalDate now, Long lastId, Pageable pageable);

    @Override
    @EntityGraph(attributePaths = {"user"})
    Optional<UserDomain> findById(Long id);

    @Override
    @EntityGraph(attributePaths = {"user"})
    List<UserDomain> findAll();

    @Override
    @EntityGraph(attributePaths = {"user"})
    Page<UserDomain> findAll(Pageable pageable);

    /**
     * 전체 도메인명(label.zone) 부분 일치 검색 (대소문자 무시)
     */
    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT u FROM UserDomain u WHERE LOWER(CONCAT(u.label, '.', u.zone)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\'")
    Page<UserDomain> searchByFullDomain(@Param("query") String query, Pageable pageable);

    long countByExpiryDateBetween(LocalDate start, LocalDate end);

    /**
     * 관리자 도메인 목록 복합 필터 검색 (도메인·소유자·레코드 내용 통합 검색)
     * @param quick    ACTIVE, SOON30, PENDING, EXPIRED (null이면 전체)
     * @param soonDate SOON30 만료 임박 기준 상한일
     */
    @EntityGraph(attributePaths = {"user"})
    @Query("""
            SELECT u FROM UserDomain u
            WHERE (:query IS NULL OR
                   LOWER(CONCAT(u.label, '.', u.zone)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   LOWER(CAST(u.user.id AS string)) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   LOWER(u.user.provider) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   LOWER(u.user.providerId) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR
                   EXISTS (SELECT 1 FROM DomainRecord r WHERE r.userDomain = u AND LOWER(r.content) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\'))
              AND (:zone IS NULL OR LOWER(u.zone) = LOWER(:zone))
              AND (:recordType IS NULL OR EXISTS (SELECT 1 FROM DomainRecord r WHERE r.userDomain = u AND r.recordType = :recordType))
              AND (:ownerId IS NULL OR u.user.id = :ownerId)
              AND (:quick IS NULL OR
                   (:quick = 'ACTIVE' AND u.status = top.nulldns.subdns.config.finalconfig.Status.ACTIVE AND (u.expiryDate IS NULL OR u.expiryDate >= :today)) OR
                   (:quick = 'SOON30' AND u.expiryDate >= :today AND u.expiryDate <= :soonDate) OR
                   (:quick = 'PENDING' AND u.status IN (top.nulldns.subdns.config.finalconfig.Status.ADD_PENDING, top.nulldns.subdns.config.finalconfig.Status.UPDATE_PENDING, top.nulldns.subdns.config.finalconfig.Status.DELETE_PENDING)) OR
                   (:quick = 'EXPIRED' AND u.expiryDate < :today))
            """)
    Page<UserDomain> searchDomainsAdmin(
            @Param("query") String query,
            @Param("quick") String quick,
            @Param("zone") String zone,
            @Param("recordType") RecordType recordType,
            @Param("ownerId") Long ownerId,
            @Param("today") LocalDate today,
            @Param("soonDate") LocalDate soonDate,
            Pageable pageable
    );

    /**
     * 관리자 빠른 필터별 도메인 건수 1회 집계 (ownerId null이면 전체)
     * @return {@code List<Object[]>} [전체, ACTIVE, SOON30, PENDING, EXPIRED] 순서의 단일 행
     */
    @Query("""
            SELECT COUNT(u),
                   COALESCE(SUM(CASE WHEN u.status = top.nulldns.subdns.config.finalconfig.Status.ACTIVE AND (u.expiryDate IS NULL OR u.expiryDate >= :today) THEN 1 ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN u.expiryDate >= :today AND u.expiryDate <= :soonDate THEN 1 ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN u.status IN (top.nulldns.subdns.config.finalconfig.Status.ADD_PENDING, top.nulldns.subdns.config.finalconfig.Status.UPDATE_PENDING, top.nulldns.subdns.config.finalconfig.Status.DELETE_PENDING) THEN 1 ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN u.expiryDate < :today THEN 1 ELSE 0 END), 0)
            FROM UserDomain u
            WHERE (:ownerId IS NULL OR u.user.id = :ownerId)
            """)
    List<Object[]> countDomainsByQuickStatus(
            @Param("ownerId") Long ownerId,
            @Param("today") LocalDate today,
            @Param("soonDate") LocalDate soonDate
    );
}
