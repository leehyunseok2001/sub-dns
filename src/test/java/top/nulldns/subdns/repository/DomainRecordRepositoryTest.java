package top.nulldns.subdns.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.JpaConfig;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb_domainrecord;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class DomainRecordRepositoryTest {

    @Autowired
    private DomainRecordRepository domainRecordRepository;

    @Autowired
    private UserDomainRepository userDomainRepository;

    @Autowired
    private TestEntityManager entityManager;

    private User testUser;
    private UserDomain testDomain;

    @BeforeEach
    void setUp() {
        testUser = User.builder()
                .provider("GITHUB")
                .providerId("rec_user_01")
                .status(UserStatus.ACTIVE)
                .build();
        entityManager.persist(testUser);

        testDomain = UserDomain.builder()
                .user(testUser)
                .label("recordtest")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        entityManager.persist(testDomain);

        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("DomainRecord 생성, 저장 및 BaseUpdatedDateEntity Auditing 검증")
    void saveDomainRecord_WithAuditing_Success() {
        // given
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord record = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("192.168.0.1")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();

        // when
        DomainRecord saved = domainRecordRepository.save(record);
        entityManager.flush();
        entityManager.clear();

        // then
        Optional<DomainRecord> found = domainRecordRepository.findById(saved.getId());
        assertThat(found).isPresent();
        assertThat(found.get().getRecordType()).isEqualTo(RecordType.A);
        assertThat(found.get().getContent()).isEqualTo("192.168.0.1");
        assertThat(found.get().getTtl()).isEqualTo(3600);
        assertThat(found.get().getStatus()).isEqualTo(Status.ACTIVE);
        assertThat(found.get().getUpdatedAt()).isNotNull();
    }

    @Test
    @DisplayName("복합 유니크 제약(domain_id, record_type) 위반 시 content가 달라도 예외 발생 검증")
    void uniqueConstraint_DomainRecord_ThrowsException() {
        // given
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();

        DomainRecord rec1 = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("1.1.1.1")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        domainRecordRepository.saveAndFlush(rec1);

        DomainRecord rec2 = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("2.2.2.2")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();

        // when & then
        assertThatThrownBy(() -> domainRecordRepository.saveAndFlush(rec2))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DomainRecord 도메인 메서드 검증: updateContent, changeStatus 등")
    void domainMethods_Verification() {
        // given
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord record = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.CNAME)
                .content("target.domain.com")
                .ttl(1800)
                .status(Status.ADD_PENDING)
                .build();

        // when & then
        record.updateContent("newtarget.domain.com");
        assertThat(record.getContent()).isEqualTo("newtarget.domain.com");

        record.updateTtl(300);
        assertThat(record.getTtl()).isEqualTo(300);

        record.changeStatus(Status.ACTIVE);
        assertThat(record.getStatus()).isEqualTo(Status.ACTIVE);

        record.changeStatus(Status.UPDATE_PENDING);
        assertThat(record.getStatus()).isEqualTo(Status.UPDATE_PENDING);

        record.changeStatus(Status.DELETE_PENDING);
        assertThat(record.getStatus()).isEqualTo(Status.DELETE_PENDING);
    }

    @Test
    @DisplayName("DomainRecordRepository 쿼리 메서드 및 집계 쿼리 검증")
    void queryMethods_Verification() {
        // given
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();

        DomainRecord recA = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("10.0.0.1")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();

        DomainRecord recAAAA = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.AAAA)
                .content("2001:db8::1")
                .ttl(3600)
                .status(Status.UPDATE_PENDING)
                .build();

        DomainRecord recTXT = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.TXT)
                .content("\"v=spf1 ~all\"")
                .ttl(3600)
                .status(Status.DELETE_PENDING)
                .build();

        domainRecordRepository.saveAllAndFlush(List.of(recA, recAAAA, recTXT));
        entityManager.clear();

        UserDomain domainForQuery = userDomainRepository.findById(testDomain.getId()).orElseThrow();

        // when & then
        List<DomainRecord> byDomain = domainRecordRepository.findByUserDomain(domainForQuery);
        assertThat(byDomain).hasSize(3);

        List<DomainRecord> byLabelAndZone = domainRecordRepository
                .findByUserDomain_LabelAndUserDomain_Zone("recordtest", "nulldns.top");
        assertThat(byLabelAndZone).hasSize(3);

        List<DomainRecord> activeOnlyByLabelAndZone = domainRecordRepository
                .findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("recordtest", "nulldns.top", Status.DELETE_PENDING);
        assertThat(activeOnlyByLabelAndZone).hasSize(2);
        assertThat(activeOnlyByLabelAndZone).extracting(DomainRecord::getRecordType)
                .containsExactlyInAnyOrder(RecordType.A, RecordType.AAAA);

        Optional<DomainRecord> foundA = domainRecordRepository
                .findByUserDomainAndRecordType(domainForQuery, RecordType.A);
        assertThat(foundA).isPresent();
        assertThat(foundA.get().getContent()).isEqualTo("10.0.0.1");

        List<DomainRecord> updatePending = domainRecordRepository.findByStatus(Status.UPDATE_PENDING);
        assertThat(updatePending).hasSize(1);
        assertThat(updatePending.get(0).getRecordType()).isEqualTo(RecordType.AAAA);

        List<DomainRecord> domainDeletePending = domainRecordRepository
                .findByUserDomainAndStatus(domainForQuery, Status.DELETE_PENDING);
        assertThat(domainDeletePending).hasSize(1);
        assertThat(domainDeletePending.get(0).getRecordType()).isEqualTo(RecordType.TXT);

        // 집계 쿼리 countByRecordType 검증
        List<Object[]> typeCounts = domainRecordRepository.countByRecordType();
        assertThat(typeCounts).isNotEmpty();
        assertThat(typeCounts).hasSize(3);
        assertThat(typeCounts).extracting(row -> row[0])
                .containsExactlyInAnyOrder(RecordType.A, RecordType.AAAA, RecordType.TXT);
        assertThat(typeCounts).extracting(row -> row[1])
                .containsOnly(1L);
    }

    @Test
    @DisplayName("findByUserAndLabelAndZoneAndRecordType: 사용자 소유 레코드를 userDomain JOIN FETCH로 조회한다")
    void findByUserAndLabelAndZoneAndRecordType_FiltersByUserAndFetchesDomain() {
        // given
        User otherUser = User.builder()
                .provider("GOOGLE")
                .providerId("other_user_01")
                .status(UserStatus.ACTIVE)
                .build();
        entityManager.persist(otherUser);

        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord recA = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("10.0.0.1")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        domainRecordRepository.saveAndFlush(recA);
        entityManager.clear();

        // when
        Optional<DomainRecord> ownerFound = domainRecordRepository
                .findByUserAndLabelAndZoneAndRecordType(testUser, "recordtest", "nulldns.top", RecordType.A);
        Optional<DomainRecord> otherFound = domainRecordRepository
                .findByUserAndLabelAndZoneAndRecordType(otherUser, "recordtest", "nulldns.top", RecordType.A);

        // then
        assertThat(ownerFound).isPresent();
        assertThat(ownerFound.get().getContent()).isEqualTo("10.0.0.1");
        assertThat(ownerFound.get().getUserDomain().getFullDomain()).isEqualTo("recordtest.nulldns.top");
        assertThat(otherFound).isEmpty();
    }

    @Test
    @DisplayName("findByUserDomainIdIn: 여러 도메인 ID에 속한 레코드를 일괄 조회한다")
    void findByUserDomainIdIn_BatchFetchesRecords() {
        // given
        UserDomain domain2 = UserDomain.builder()
                .user(testUser)
                .label("recordtest2")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        entityManager.persist(domain2);

        UserDomain reloadedDomain1 = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord rec1 = DomainRecord.builder()
                .userDomain(reloadedDomain1)
                .recordType(RecordType.A)
                .content("1.1.1.1")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        DomainRecord rec2 = DomainRecord.builder()
                .userDomain(domain2)
                .recordType(RecordType.TXT)
                .content("\"hello\"")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        domainRecordRepository.saveAllAndFlush(List.of(rec1, rec2));
        entityManager.clear();

        // when
        List<DomainRecord> found = domainRecordRepository
                .findByUserDomainIdIn(List.of(reloadedDomain1.getId(), domain2.getId()));

        // then
        assertThat(found).hasSize(2);
        assertThat(found).extracting(DomainRecord::getRecordType)
                .containsExactlyInAnyOrder(RecordType.A, RecordType.TXT);
    }

    @Test
    @DisplayName("@Transactional 컨텍스트 내 CascadeType.ALL/orphanRemoval=true 환경에서 도메인 및 레코드 삭제 flush 시 충돌 없음")
    void deleteRecordsAndDomain_InsideTransaction_CascadeSafe() {
        // given
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord recA = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("10.0.0.1")
                .ttl(3600)
                .status(Status.DELETE_PENDING)
                .build();
        DomainRecord recTxt = DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.TXT)
                .content("\"spf\"")
                .ttl(3600)
                .status(Status.DELETE_PENDING)
                .build();
        domainRecordRepository.saveAllAndFlush(List.of(recA, recTxt));
        entityManager.clear();

        // when: 동일 트랜잭션 내에서 조회 후 orphanRemoval=true 컬렉션 초기화 상태에서도 안전 삭제
        UserDomain managedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        List<DomainRecord> managedRecords = domainRecordRepository.findByUserDomain(managedDomain);
        assertThat(managedRecords).hasSize(2);

        managedDomain.getRecords().clear();
        domainRecordRepository.deleteAll(managedRecords);
        userDomainRepository.deleteAll(List.of(managedDomain));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(userDomainRepository.findById(testDomain.getId())).isEmpty();
        assertThat(domainRecordRepository.findByUserDomainIdIn(List.of(testDomain.getId()))).isEmpty();
    }

    @Test
    @DisplayName("BUG-S1-02: DomainRecord equals/hashCode는 Hibernate LAZY 프록시와 실제 엔티티 간에도 id 기준으로 동작한다")
    void equalsAndHashCode_ProxySafeAndIdBased() {
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord saved = domainRecordRepository.saveAndFlush(DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("10.10.10.10")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build());
        Long savedId = saved.getId();
        entityManager.clear();

        DomainRecord proxy = entityManager.getEntityManager().getReference(DomainRecord.class, savedId);
        DomainRecord loaded = domainRecordRepository.findById(savedId).orElseThrow();
        DomainRecord unsaved1 = DomainRecord.builder().userDomain(reloadedDomain).recordType(RecordType.A).content("1.1.1.1").build();
        DomainRecord unsaved2 = DomainRecord.builder().userDomain(reloadedDomain).recordType(RecordType.A).content("1.1.1.1").build();

        assertThat(loaded).isEqualTo(proxy);
        assertThat(proxy).isEqualTo(loaded);
        assertThat(loaded.hashCode()).isEqualTo(proxy.hashCode());
        assertThat(unsaved1).isNotEqualTo(unsaved2);
    }

    @Test
    @DisplayName("findById 및 findByUserDomainIdIn은 open-in-view=false 대비 userDomain과 user를 함께 페치한다")
    void findByIdAndFindByUserDomainIdIn_FetchUserDomainAndUser() {
        UserDomain reloadedDomain = userDomainRepository.findById(testDomain.getId()).orElseThrow();
        DomainRecord saved = domainRecordRepository.saveAndFlush(DomainRecord.builder()
                .userDomain(reloadedDomain)
                .recordType(RecordType.A)
                .content("10.20.30.40")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build());
        Long savedId = saved.getId();
        entityManager.clear();

        DomainRecord byId = domainRecordRepository.findById(savedId).orElseThrow();
        assertThat(org.hibernate.Hibernate.isInitialized(byId.getUserDomain())).isTrue();
        assertThat(org.hibernate.Hibernate.isInitialized(byId.getUserDomain().getUser())).isTrue();
        assertThat(byId.getUserDomain().getUser().getProviderId()).isNotBlank();

        entityManager.clear();

        List<DomainRecord> byIds = domainRecordRepository.findByUserDomainIdIn(List.of(testDomain.getId()));
        assertThat(byIds).hasSize(1);
        assertThat(org.hibernate.Hibernate.isInitialized(byIds.get(0).getUserDomain())).isTrue();
        assertThat(org.hibernate.Hibernate.isInitialized(byIds.get(0).getUserDomain().getUser())).isTrue();
    }
}
