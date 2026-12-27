package top.nulldns.subdns.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.TestPropertySource;
import top.nulldns.subdns.config.JpaConfig;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.Admin;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb_userrepo;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class UserRepositoryTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserDomainRepository userDomainRepository;

    @Autowired
    private TestEntityManager entityManager;

    private User adminUser;
    private User activeGoogleUser;
    private User bannedGithubUser;
    private User deletePendingUser;

    @BeforeEach
    void setUp() {
        adminUser = User.builder()
                .provider("github")
                .providerId("admin_01")
                .status(UserStatus.ACTIVE)
                .maxDomains(50)
                .build();
        entityManager.persist(adminUser);

        activeGoogleUser = User.builder()
                .provider("GOOGLE")
                .providerId("google_100")
                .status(UserStatus.ACTIVE)
                .maxDomains(20)
                .build();
        entityManager.persist(activeGoogleUser);

        bannedGithubUser = User.builder()
                .provider("GITHUB")
                .providerId("bad_user")
                .status(UserStatus.BANNED)
                .maxDomains(10)
                .build();
        entityManager.persist(bannedGithubUser);

        deletePendingUser = User.builder()
                .provider("google")
                .providerId("leaving_user")
                .status(UserStatus.DELETE_PENDING)
                .maxDomains(5)
                .build();
        entityManager.persist(deletePendingUser);

        entityManager.persist(Admin.builder().user(adminUser).build());

        // 도메인 보유 수: adminUser=1, activeGoogleUser=3, bannedGithubUser=0, deletePendingUser=2
        entityManager.persist(UserDomain.builder()
                .user(adminUser).label("adm1").zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6)).status(Status.ACTIVE).build());

        for (int i = 1; i <= 3; i++) {
            entityManager.persist(UserDomain.builder()
                    .user(activeGoogleUser).label("g" + i).zone("nulldns.top")
                    .expiryDate(LocalDate.now().plusMonths(6)).status(Status.ACTIVE).build());
        }

        for (int i = 1; i <= 2; i++) {
            entityManager.persist(UserDomain.builder()
                    .user(deletePendingUser).label("dp" + i).zone("nulldns.top")
                    .expiryDate(LocalDate.now().plusMonths(6)).status(Status.DELETE_PENDING).build());
        }

        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("searchUsersAdmin: query(id/provider/providerId), status, provider(대소문자 무관), role(ADMIN/USER) 필터 검증")
    void searchUsersAdmin_FiltersProperly() {
        PageRequest pageable = PageRequest.of(0, 10, Sort.by(Sort.Order.asc("id")));

        // 1) id 문자열 부분일치
        Page<User> byId = userRepository.searchUsersAdmin(
                String.valueOf(activeGoogleUser.getId()), null, null, null, pageable);
        assertThat(byId.getContent()).extracting(User::getId).contains(activeGoogleUser.getId());

        // 2) provider 필터 (대소문자 무관: github -> github, GITHUB 모두 포함)
        Page<User> byGithub = userRepository.searchUsersAdmin(null, null, "github", null, pageable);
        assertThat(byGithub.getContent()).extracting(User::getProviderId)
                .containsExactly("admin_01", "bad_user");

        // 3) status 필터
        Page<User> byBanned = userRepository.searchUsersAdmin(null, UserStatus.BANNED, null, null, pageable);
        assertThat(byBanned.getContent()).extracting(User::getProviderId)
                .containsExactly("bad_user");

        // 4) role=ADMIN / role=USER 필터
        Page<User> admins = userRepository.searchUsersAdmin(null, null, null, "ADMIN", pageable);
        assertThat(admins.getContent()).extracting(User::getProviderId)
                .containsExactly("admin_01");

        Page<User> normalUsers = userRepository.searchUsersAdmin(null, null, null, "USER", pageable);
        assertThat(normalUsers.getContent()).extracting(User::getProviderId)
                .containsExactly("google_100", "bad_user", "leaving_user");

        // 5) maxDomains 내림차순 정렬
        Page<User> byMaxDomainsDesc = userRepository.searchUsersAdmin(
                null, null, null, null,
                PageRequest.of(0, 10, Sort.by(Sort.Order.desc("maxDomains"), Sort.Order.asc("id"))));
        assertThat(byMaxDomainsDesc.getContent()).extracting(User::getMaxDomains)
                .containsExactly(50, 20, 10, 5);
    }

    @Test
    @DisplayName("searchUsersAdminOrderByDomainCountAsc/Desc: 보유 도메인 수 오름/내림차순 정렬 + 페이징 검증")
    void searchUsersAdmin_OrderByDomainCountAscAndDesc() {
        Page<User> desc = userRepository.searchUsersAdminOrderByDomainCountDesc(
                null, null, null, null, PageRequest.of(0, 10));
        assertThat(desc.getContent()).extracting(User::getProviderId)
                .containsExactly("google_100", "leaving_user", "admin_01", "bad_user");

        Page<User> asc = userRepository.searchUsersAdminOrderByDomainCountAsc(
                null, null, null, null, PageRequest.of(0, 10));
        assertThat(asc.getContent()).extracting(User::getProviderId)
                .containsExactly("bad_user", "admin_01", "leaving_user", "google_100");

        // 페이징 검증 (size=2, page=1)
        Page<User> page1 = userRepository.searchUsersAdminOrderByDomainCountDesc(
                null, null, null, null, PageRequest.of(1, 2));
        assertThat(page1.getTotalElements()).isEqualTo(4);
        assertThat(page1.getContent()).extracting(User::getProviderId)
                .containsExactly("admin_01", "bad_user");
    }

    @Test
    @DisplayName("countByCreatedAtGreaterThanEqual 및 countDomainsByUserIds 배치 집계 검증")
    void countTodayNewUsersAndOwnedDomainsBatch() {
        long todayCount = userRepository.countByCreatedAtGreaterThanEqual(LocalDate.now().atStartOfDay());
        assertThat(todayCount).isEqualTo(4L);

        long futureCount = userRepository.countByCreatedAtGreaterThanEqual(LocalDateTime.now().plusDays(1));
        assertThat(futureCount).isEqualTo(0L);

        List<Object[]> counts = userDomainRepository.countDomainsByUserIds(
                List.of(adminUser.getId(), activeGoogleUser.getId(), bannedGithubUser.getId()));
        assertThat(counts).hasSize(2);
    }

    @Test
    @DisplayName("findByProvider 및 countByProvider: test_provider 고아 계정 조회·건수 집계 검증")
    void findAndCountByProvider_ReturnsMatchingUsersAndCount() {
        entityManager.persist(User.builder()
                .provider("test_provider")
                .providerId("it-orphan-1")
                .status(UserStatus.ACTIVE)
                .maxDomains(10)
                .build());
        entityManager.persist(User.builder()
                .provider("test_provider")
                .providerId("it-orphan-2")
                .status(UserStatus.ACTIVE)
                .maxDomains(10)
                .build());
        entityManager.flush();
        entityManager.clear();

        List<User> orphans = userRepository.findByProvider("test_provider");
        long orphanCount = userRepository.countByProvider("test_provider");

        assertThat(orphanCount).isEqualTo(2L);
        assertThat(orphans).extracting(User::getProviderId)
                .containsExactlyInAnyOrder("it-orphan-1", "it-orphan-2");
        assertThat(userRepository.countByProvider("non_existent")).isEqualTo(0L);
    }
}
