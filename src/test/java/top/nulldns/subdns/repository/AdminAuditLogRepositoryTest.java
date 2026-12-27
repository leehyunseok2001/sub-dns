package top.nulldns.subdns.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import top.nulldns.subdns.config.JpaConfig;
import top.nulldns.subdns.entity.AdminAuditLog;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb_auditlog;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class AdminAuditLogRepositoryTest {

    @Autowired
    private AdminAuditLogRepository adminAuditLogRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    @DisplayName("AdminAuditLog 저장 시 BaseCreatedDateEntity Auditing으로 createdAt이 자동 설정된다")
    void saveAuditLog_WithAuditing_PopulatesCreatedAt() {
        AdminAuditLog saved = adminAuditLogRepository.saveAndFlush(AdminAuditLog.builder()
                .adminUserId(1L)
                .adminLabel("admin (ID:1)")
                .actionType("TTL 변경")
                .target("app.nulldns.top")
                .detail("3600 -> 300")
                .build());
        entityManager.clear();

        AdminAuditLog found = adminAuditLogRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getId()).isNotNull();
        assertThat(found.getCreatedAt()).isNotNull();
        assertThat(found.getAdminUserId()).isEqualTo(1L);
        assertThat(found.getAdminLabel()).isEqualTo("admin (ID:1)");
        assertThat(found.getActionType()).isEqualTo("TTL 변경");
        assertThat(found.getTarget()).isEqualTo("app.nulldns.top");
        assertThat(found.getDetail()).isEqualTo("3600 -> 300");
    }

    @Test
    @DisplayName("findAllByOrderByCreatedAtDescIdDesc: 최신순으로 limit 개수만큼 조회한다")
    void findAllByOrderByCreatedAtDescIdDesc_ReturnsLatestLogs() {
        AdminAuditLog first = adminAuditLogRepository.saveAndFlush(AdminAuditLog.builder()
                .adminUserId(1L)
                .adminLabel("admin (ID:1)")
                .actionType("유저 정지")
                .target("ID:10")
                .detail("ACTIVE -> BANNED")
                .build());
        AdminAuditLog second = adminAuditLogRepository.saveAndFlush(AdminAuditLog.builder()
                .adminUserId(1L)
                .adminLabel("admin (ID:1)")
                .actionType("만료일 변경")
                .target("a.nulldns.top")
                .detail("2026-12-31 -> 2027-06-30")
                .build());
        AdminAuditLog third = adminAuditLogRepository.saveAndFlush(AdminAuditLog.builder()
                .adminUserId(null)
                .adminLabel("system")
                .actionType("존 추가")
                .target("new.top")
                .detail("신규 Master Zone 생성")
                .build());
        entityManager.clear();

        List<AdminAuditLog> recent = adminAuditLogRepository
                .findAllByOrderByCreatedAtDescIdDesc(PageRequest.of(0, 2));

        assertThat(recent).hasSize(2);
        assertThat(recent).extracting(AdminAuditLog::getId)
                .containsExactly(third.getId(), second.getId());
        assertThat(recent.get(0).getAdminUserId()).isNull();
        assertThat(first.getId()).isLessThan(second.getId());
    }
}
