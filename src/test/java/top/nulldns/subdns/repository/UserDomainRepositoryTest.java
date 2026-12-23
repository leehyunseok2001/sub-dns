package top.nulldns.subdns.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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
        "spring.datasource.url=jdbc:h2:mem:testdb_userdomain;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class UserDomainRepositoryTest {

    @Autowired
    private UserDomainRepository userDomainRepository;

    @Autowired
    private TestEntityManager entityManager;

    private User testUser1;
    private User testUser2;

    @BeforeEach
    void setUp() {
        testUser1 = User.builder()
                .provider("GITHUB")
                .providerId("10001")
                .status(UserStatus.ACTIVE)
                .maxDomains(10)
                .build();
        entityManager.persist(testUser1);

        testUser2 = User.builder()
                .provider("GOOGLE")
                .providerId("20002")
                .status(UserStatus.ACTIVE)
                .maxDomains(5)
                .build();
        entityManager.persist(testUser2);

        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("UserDomain 생성, 저장 및 BaseCreatedDateEntity Auditing 검증")
    void saveUserDomain_WithAuditing_Success() {
        // given
        UserDomain userDomain = UserDomain.builder()
                .user(testUser1)
                .label("testsub")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();

        // when
        UserDomain saved = userDomainRepository.save(userDomain);
        entityManager.flush();
        entityManager.clear();

        // then
        Optional<UserDomain> found = userDomainRepository.findById(saved.getId());
        assertThat(found).isPresent();
        assertThat(found.get().getLabel()).isEqualTo("testsub");
        assertThat(found.get().getZone()).isEqualTo("nulldns.top");
        assertThat(found.get().getFullDomain()).isEqualTo("testsub.nulldns.top");
        assertThat(found.get().getStatus()).isEqualTo(Status.ACTIVE);
        assertThat(found.get().getCreatedAt()).isNotNull();
    }

    @Test
    @DisplayName("복합 유니크 제약(label, zone) 위반 시 DataIntegrityViolationException 발생")
    void uniqueConstraint_LabelAndZone_ThrowsException() {
        // given
        UserDomain domain1 = UserDomain.builder()
                .user(testUser1)
                .label("duplicate")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        userDomainRepository.saveAndFlush(domain1);

        UserDomain domain2 = UserDomain.builder()
                .user(testUser2)
                .label("duplicate")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();

        // when & then
        assertThatThrownBy(() -> userDomainRepository.saveAndFlush(domain2))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("UserDomain 도메인 메서드 검증: renewable, renewDate, status change 등")
    void domainMethods_Verification() {
        // given
        LocalDate now = LocalDate.now();
        UserDomain domain = UserDomain.builder()
                .user(testUser1)
                .label("methodtest")
                .zone("nulldns.top")
                .expiryDate(now.plusDays(10)) // 만료 1개월 이내 -> renewable == true
                .status(Status.ADD_PENDING)
                .build();

        // when & then
        assertThat(domain.isRenewable()).isTrue();
        assertThat(domain.getFullDomain()).isEqualTo("methodtest.nulldns.top");

        // 갱신 테스트
        LocalDate maxExpiry = now.plusYears(1);
        domain.renewDate(maxExpiry);
        assertThat(domain.getExpiryDate()).isEqualTo(now.plusDays(10).plusMonths(6));

        // 상태 전이 메서드 테스트
        domain.changeStatus(Status.ACTIVE);
        assertThat(domain.getStatus()).isEqualTo(Status.ACTIVE);

        domain.changeStatus(Status.DELETE_PENDING);
        assertThat(domain.getStatus()).isEqualTo(Status.DELETE_PENDING);

        domain.changeStatus(Status.UPDATE_PENDING);
        assertThat(domain.getStatus()).isEqualTo(Status.UPDATE_PENDING);

        // 소유권 이전 테스트
        domain.transferOwnership(testUser2);
        assertThat(domain.getUser().getId()).isEqualTo(testUser2.getId());

        // 레코드 편의 추가·중복 방지·양방향 동기화 및 제거
        DomainRecord record = DomainRecord.builder()
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        domain.addRecord(record);
        domain.addRecord(record);
        assertThat(domain.getRecords()).hasSize(1);
        assertThat(record.getUserDomain()).isSameAs(domain);

        domain.removeRecord(record);
        assertThat(domain.getRecords()).isEmpty();
    }

    @Test
    @DisplayName("쿼리 메서드 findByUserId, existsByLabelAndZone, countByUserId 등 검증")
    void queryMethods_Verification() {
        // given
        UserDomain d1 = UserDomain.builder()
                .user(testUser1)
                .label("sub1")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        UserDomain d2 = UserDomain.builder()
                .user(testUser1)
                .label("sub2")
                .zone("sub.nulldns.top")
                .expiryDate(LocalDate.now().minusDays(1)) // 만료됨
                .status(Status.ACTIVE)
                .build();
        UserDomain d3 = UserDomain.builder()
                .user(testUser2)
                .label("testsearch")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(3))
                .status(Status.DELETE_PENDING)
                .build();

        userDomainRepository.saveAllAndFlush(List.of(d1, d2, d3));
        entityManager.clear();

        // when & then
        assertThat(userDomainRepository.findByUserId(testUser1.getId())).hasSize(2);
        assertThat(userDomainRepository.countByUserId(testUser1.getId())).isEqualTo(2);

        Optional<UserDomain> foundByLabelAndZone = userDomainRepository.findByLabelAndZone("sub1", "nulldns.top");
        assertThat(foundByLabelAndZone).isPresent();

        Optional<UserDomain> foundByUserAndLabelAndZone = userDomainRepository.findByUserAndLabelAndZone(testUser1, "sub1", "nulldns.top");
        assertThat(foundByUserAndLabelAndZone).isPresent();

        assertThat(userDomainRepository.existsByLabelAndZone("sub1", "nulldns.top")).isTrue();
        assertThat(userDomainRepository.existsByLabelAndZone("nonexist", "nulldns.top")).isFalse();
        assertThat(userDomainRepository.existsByLabelAndZoneAndUser("sub1", "nulldns.top", testUser1)).isTrue();
        assertThat(userDomainRepository.existsByLabelAndZoneAndUser("sub1", "nulldns.top", testUser2)).isFalse();

        List<UserDomain> deletePendingList = userDomainRepository.findByStatus(Status.DELETE_PENDING);
        assertThat(deletePendingList).hasSize(1);
        assertThat(deletePendingList.get(0).getLabel()).isEqualTo("testsearch");

        List<UserDomain> zoneList = userDomainRepository.findByZone("nulldns.top");
        assertThat(zoneList).hasSize(2);

        // 만료 도메인 조회 (키셋 커서 페이징)
        List<UserDomain> expired = userDomainRepository.findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(
                LocalDate.now(), 0L, PageRequest.of(0, 10)
        );
        assertThat(expired).hasSize(1);
        assertThat(expired.get(0).getLabel()).isEqualTo("sub2");

        List<UserDomain> nextExpired = userDomainRepository.findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(
                LocalDate.now(), expired.get(0).getId(), PageRequest.of(0, 10)
        );
        assertThat(nextExpired).isEmpty();
    }

    @Test
    @DisplayName("searchByFullDomain: label, zone, fullDomain(label.zone) 대소문자 무관 검색 및 label 정렬 페이징 검증")
    void searchByFullDomain_MatchesLabelZoneAndFullDomain_WithLabelSort() {
        // given
        UserDomain d1 = UserDomain.builder()
                .user(testUser1)
                .label("beta")
                .zone("alpha.nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        UserDomain d2 = UserDomain.builder()
                .user(testUser2)
                .label("alpha")
                .zone("example.org")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        UserDomain d3 = UserDomain.builder()
                .user(testUser1)
                .label("gamma")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        userDomainRepository.saveAllAndFlush(List.of(d1, d2, d3));
        entityManager.clear();

        PageRequest sortedByLabel = PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "label"));

        // 1) label 검색 (대소문자 무관)
        Page<UserDomain> byLabel = userDomainRepository.searchByFullDomain("ALPHA", sortedByLabel);
        assertThat(byLabel.getContent()).extracting(UserDomain::getFullDomain)
                .containsExactly("alpha.example.org", "beta.alpha.nulldns.top");

        // 2) zone 검색
        Page<UserDomain> byZone = userDomainRepository.searchByFullDomain("EXAMPLE.ORG", sortedByLabel);
        assertThat(byZone.getContent()).extracting(UserDomain::getFullDomain)
                .containsExactly("alpha.example.org");

        // 3) fullDomain(label.zone) 검색 및 user Fetch 검증
        Page<UserDomain> byFull = userDomainRepository.searchByFullDomain("Gamma.NullDNS.top", sortedByLabel);
        assertThat(byFull.getContent()).extracting(UserDomain::getFullDomain)
                .containsExactly("gamma.nulldns.top");
        assertThat(byFull.getContent()).allSatisfy(d -> assertThat(d.getUser().getProviderId()).isNotBlank());

        // 4) ESCAPE '\' 기반 LIKE 와일드카드 리터럴 검색 검증
        Page<UserDomain> escapedPercent = userDomainRepository.searchByFullDomain("\\%", sortedByLabel);
        assertThat(escapedPercent.getContent()).isEmpty();
    }

    @Test
    @DisplayName("BUG-S1-02: UserDomain equals/hashCode는 Hibernate LAZY 프록시와 실제 엔티티 간에도 id 기준으로 동작한다")
    void equalsAndHashCode_ProxySafeAndIdBased() {
        UserDomain saved = userDomainRepository.saveAndFlush(UserDomain.builder()
                .user(testUser1)
                .label("proxycheck")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build());
        Long savedId = saved.getId();
        entityManager.clear();

        UserDomain proxy = entityManager.getEntityManager().getReference(UserDomain.class, savedId);
        UserDomain loaded = userDomainRepository.findById(savedId).orElseThrow();
        UserDomain unsaved1 = UserDomain.builder().user(testUser1).label("new1").zone("nulldns.top").build();
        UserDomain unsaved2 = UserDomain.builder().user(testUser1).label("new1").zone("nulldns.top").build();

        assertThat(loaded).isEqualTo(proxy);
        assertThat(proxy).isEqualTo(loaded);
        assertThat(loaded.hashCode()).isEqualTo(proxy.hashCode());
        assertThat(unsaved1).isNotEqualTo(unsaved2);
    }

    @Test
    @DisplayName("findByZone은 open-in-view=false 대비 user 연관을 함께 페치한다")
    void findByZone_FetchesUser() {
        userDomainRepository.saveAndFlush(UserDomain.builder()
                .user(testUser1)
                .label("zonefetch")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build());
        entityManager.clear();

        List<UserDomain> domains = userDomainRepository.findByZone("nulldns.top");
        assertThat(domains).isNotEmpty();
        assertThat(domains).allSatisfy(d -> {
            assertThat(org.hibernate.Hibernate.isInitialized(d.getUser())).isTrue();
            assertThat(d.getUser().getProviderId()).isNotBlank();
        });
    }
}
