package top.nulldns.subdns.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface UserDomainRepository extends JpaRepository<UserDomain, Long> {

    List<UserDomain> findByUser(User user);

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT u FROM UserDomain u WHERE u.user.id = :userId")
    List<UserDomain> findByUserId(@Param("userId") Long userId);

    Optional<UserDomain> findByLabelAndZone(String label, String zone);

    Optional<UserDomain> findByUserAndLabelAndZone(User user, String label, String zone);

    boolean existsByLabelAndZone(String label, String zone);

    boolean existsByLabelAndZoneAndUser(String label, String zone, User user);

    @Query("SELECT count(u) FROM UserDomain u WHERE u.user.id = :userId")
    int countByUserId(@Param("userId") Long userId);

    List<UserDomain> findByStatus(Status status);

    List<UserDomain> findByZone(String zone);

    List<UserDomain> findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(LocalDate now, Long lastId, Pageable pageable);

    Page<UserDomain> findByLabelContaining(String label, Pageable pageable);

    List<UserDomain> findByLabelContaining(String label);

    @Override
    @EntityGraph(attributePaths = {"user"})
    Optional<UserDomain> findById(Long id);

    @Override
    @EntityGraph(attributePaths = {"user"})
    List<UserDomain> findAll();

    @Override
    @EntityGraph(attributePaths = {"user"})
    Page<UserDomain> findAll(Pageable pageable);

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT u FROM UserDomain u WHERE LOWER(CONCAT(u.label, '.', u.zone)) LIKE LOWER(CONCAT('%', :query, '%'))")
    Page<UserDomain> searchByFullDomain(@Param("query") String query, Pageable pageable);

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT u FROM UserDomain u WHERE LOWER(CONCAT(u.label, '.', u.zone)) LIKE LOWER(CONCAT('%', :query, '%'))")
    List<UserDomain> searchByFullDomain(@Param("query") String query);
}
