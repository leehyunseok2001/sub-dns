package top.nulldns.subdns.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import top.nulldns.subdns.dto.AdminAuditLogDto;
import top.nulldns.subdns.entity.AdminAuditLog;
import top.nulldns.subdns.repository.AdminAuditLogRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AdminAuditLogServiceTest {

    @Mock
    private AdminAuditLogRepository adminAuditLogRepository;

    @InjectMocks
    private AdminAuditLogService adminAuditLogService;

    @Test
    @DisplayName("record: 정상 입력 시 AdminAuditLog 엔티티를 저장한다")
    void record_ValidInput_SavesAuditLog() {
        adminAuditLogService.record(1L, "admin (ID:1)", "TTL 변경", "app.nulldns.top", "3600 -> 300");

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(adminAuditLogRepository).save(captor.capture());

        AdminAuditLog saved = captor.getValue();
        assertThat(saved.getAdminUserId()).isEqualTo(1L);
        assertThat(saved.getAdminLabel()).isEqualTo("admin (ID:1)");
        assertThat(saved.getActionType()).isEqualTo("TTL 변경");
        assertThat(saved.getTarget()).isEqualTo("app.nulldns.top");
        assertThat(saved.getDetail()).isEqualTo("3600 -> 300");
    }

    @Test
    @DisplayName("record: null 또는 공백 입력 시 안전한 기본값으로 보정해 저장한다")
    void record_NullOrBlankFields_NormalizesSafely() {
        adminAuditLogService.record(null, "  ", null, "", null);

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(adminAuditLogRepository).save(captor.capture());

        AdminAuditLog saved = captor.getValue();
        assertThat(saved.getAdminUserId()).isNull();
        assertThat(saved.getAdminLabel()).isEqualTo("system");
        assertThat(saved.getActionType()).isEqualTo("UNKNOWN");
        assertThat(saved.getTarget()).isEqualTo("-");
        assertThat(saved.getDetail()).isEmpty();
    }

    @Test
    @DisplayName("record: 저장 중 예외가 발생해도 본 작업을 깨뜨리지 않고 fail-open 처리한다")
    void record_WhenRepositoryFails_DoesNotPropagateException() {
        given(adminAuditLogRepository.save(any(AdminAuditLog.class)))
                .willThrow(new RuntimeException("DB connection error"));

        assertThatCode(() -> adminAuditLogService.record(1L, "admin", "존 삭제", "old.top", "삭제"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("getRecentLogs: 최신순으로 limit 건수만큼 DTO로 변환해 반환한다")
    void getRecentLogs_ReturnsMappedDtosInOrder() {
        AdminAuditLog log1 = AdminAuditLog.builder()
                .id(10L)
                .adminUserId(1L)
                .adminLabel("admin (ID:1)")
                .actionType("만료일 변경")
                .target("sub.nulldns.top")
                .detail("2026-12-31 -> 2027-12-31")
                .build();
        AdminAuditLog log2 = AdminAuditLog.builder()
                .id(9L)
                .adminUserId(2L)
                .adminLabel("admin2 (ID:2)")
                .actionType("유저 정지")
                .target("ID:15")
                .detail("ACTIVE -> BANNED")
                .build();

        given(adminAuditLogRepository.findAllByOrderByCreatedAtDescIdDesc(any(Pageable.class)))
                .willReturn(List.of(log1, log2));

        List<AdminAuditLogDto> result = adminAuditLogService.getRecentLogs(20);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(adminAuditLogRepository).findAllByOrderByCreatedAtDescIdDesc(pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(20);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).id()).isEqualTo(10L);
        assertThat(result.get(0).actionType()).isEqualTo("만료일 변경");
        assertThat(result.get(1).id()).isEqualTo(9L);
        assertThat(result.get(1).adminLabel()).isEqualTo("admin2 (ID:2)");
    }

    @Test
    @DisplayName("getRecentLogs: 비정상 limit(0 이하 / 200 초과)은 안전 범위로 보정된다")
    void getRecentLogs_ClampsLimitSafely() {
        given(adminAuditLogRepository.findAllByOrderByCreatedAtDescIdDesc(any(Pageable.class)))
                .willReturn(List.of());

        adminAuditLogService.getRecentLogs(0);
        adminAuditLogService.getRecentLogs(999);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(adminAuditLogRepository, org.mockito.Mockito.times(2))
                .findAllByOrderByCreatedAtDescIdDesc(captor.capture());
        assertThat(captor.getAllValues().get(0).getPageSize()).isEqualTo(20);
        assertThat(captor.getAllValues().get(1).getPageSize()).isEqualTo(200);
    }
}
