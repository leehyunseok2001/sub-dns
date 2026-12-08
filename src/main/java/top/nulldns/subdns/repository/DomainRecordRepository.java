package top.nulldns.subdns.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.util.List;
import java.util.Optional;

public interface DomainRecordRepository extends JpaRepository<DomainRecord, Long> {

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain(UserDomain userDomain);

    @Query("SELECT d FROM DomainRecord d WHERE d.userDomain.id = :domainId")
    List<DomainRecord> findByUserDomainId(@Param("domainId") Long domainId);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomainIdIn(List<Long> domainIds);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain_LabelAndUserDomain_Zone(String label, String zone);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(String label, String zone, Status status);

    Optional<DomainRecord> findByUserDomainAndRecordType(UserDomain userDomain, String recordType);

    Optional<DomainRecord> findByUserDomainAndRecordTypeAndContent(UserDomain userDomain, String recordType, String content);

    @EntityGraph(attributePaths = {"userDomain"})
    List<DomainRecord> findByStatus(Status status);

    List<DomainRecord> findByUserDomainAndStatus(UserDomain userDomain, Status status);

    @Query("SELECT d FROM DomainRecord d JOIN FETCH d.userDomain ud WHERE ud.user = :user AND ud.label = :label AND ud.zone = :zone AND d.recordType = :recordType")
    Optional<DomainRecord> findByUserAndLabelAndZoneAndRecordType(
            @Param("user") User user,
            @Param("label") String label,
            @Param("zone") String zone,
            @Param("recordType") String recordType
    );

    @Query("SELECT d.recordType, COUNT(d) FROM DomainRecord d GROUP BY d.recordType")
    List<Object[]> countByRecordType();
}
