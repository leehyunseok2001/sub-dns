package top.nulldns.subdns.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.util.List;
import java.util.Optional;

public interface DomainRecordRepository extends JpaRepository<DomainRecord, Long> {

    @Override
    @EntityGraph(attributePaths = {"userDomain", "userDomain.user"})
    Optional<DomainRecord> findById(Long id);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain(UserDomain userDomain);

    @EntityGraph(attributePaths = {"userDomain", "userDomain.user"})
    List<DomainRecord> findByUserDomainIdIn(List<Long> domainIds);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain_LabelAndUserDomain_Zone(String label, String zone);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(String label, String zone, Status status);

    Optional<DomainRecord> findByUserDomainAndRecordType(UserDomain userDomain, RecordType recordType);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByStatus(Status status);

    List<DomainRecord> findByUserDomainAndStatus(UserDomain userDomain, Status status);

    /**
     * 소유자·라벨·존·레코드 타입으로 단건 조회 (userDomain 페치 조인)
     */
    @Query("SELECT d FROM DomainRecord d JOIN FETCH d.userDomain ud WHERE ud.user = :user AND ud.label = :label AND ud.zone = :zone AND d.recordType = :recordType")
    Optional<DomainRecord> findByUserAndLabelAndZoneAndRecordType(
            @Param("user") User user,
            @Param("label") String label,
            @Param("zone") String zone,
            @Param("recordType") RecordType recordType
    );

    /**
     * 레코드 타입별 건수 집계 ([RecordType, count] 배열 목록)
     */
    @Query("SELECT d.recordType, COUNT(d) FROM DomainRecord d GROUP BY d.recordType")
    List<Object[]> countByRecordType();
}
