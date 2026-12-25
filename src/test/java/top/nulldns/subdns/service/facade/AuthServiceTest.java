package top.nulldns.subdns.service.facade;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.LockService;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private PDNSService pdnsService;
    @Mock
    private UserService userService;
    @Mock
    private CheckAdminService checkAdminService;
    @Mock
    private LockService lockService;

    @InjectMocks
    private AuthService authService;

    @Test
    @DisplayName("deleteUserAndData: 도메인 삭제 실패 시 사용자 상태를 ACTIVE로 원복하고 락을 해제한다")
    void deleteUserAndData_FailureRestoresActiveStatusAndUnlocks() {
        User user = User.builder().id(10L).provider("github").providerId("u10").build();
        given(lockService.lock("pdns:user:10")).willReturn("lock-token");
        given(userService.getUserById(10L)).willReturn(user);
        doThrow(new IllegalStateException("PDNS 삭제 실패"))
                .when(pdnsService).deleteSubRecordsByUserId(10L);

        assertThatThrownBy(() -> authService.deleteUserAndData(10L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PDNS 삭제 실패");

        verify(userService).deletePending(user);
        verify(userService).restoreActive(user);
        verify(userService, never()).delete(user);
        verify(lockService).unlock("pdns:user:10", "lock-token");
    }

    @Test
    @DisplayName("deleteUserAndData: 관리자 탈퇴 완료 후 Redis 캐시 전파가 실패해도 탈퇴 성공으로 완료하고 원복하지 않는다")
    void deleteUserAndData_RefreshAdminsFailureIsIsolatedAfterUserDeleted() {
        User admin = User.builder().id(20L).provider("github").providerId("adm").build();
        given(lockService.lock("pdns:user:20")).willReturn("lock-token");
        given(userService.getUserById(20L)).willReturn(admin);
        given(checkAdminService.removeAdminByUserId(20L)).willReturn(true);
        doThrow(new RuntimeException("redis down"))
                .when(checkAdminService).refreshAdmins(true);

        authService.deleteUserAndData(20L);

        verify(userService).delete(admin);
        verify(userService, never()).restoreActive(admin);
        verify(checkAdminService).refreshAdmins(true);
        verify(lockService).unlock("pdns:user:20", "lock-token");
    }

    @Test
    @DisplayName("signup: 신규 가입을 UserService.signup으로 위임해 사용자 생성 및 지표 누적을 수행한다")
    void signup_DelegatesToUserService() {
        User created = User.builder().id(30L).provider("github").providerId("newuser").build();
        given(userService.signup("github", "newuser")).willReturn(created);

        User result = authService.signup("github", "newuser");

        org.assertj.core.api.Assertions.assertThat(result).isSameAs(created);
        verify(userService).signup("github", "newuser");
    }
}
