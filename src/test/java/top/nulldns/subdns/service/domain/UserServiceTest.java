package top.nulldns.subdns.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.repository.UserRepository;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private CheckAdminService checkAdminService;

    @Mock
    private DailyMetricService dailyMetricService;

    @InjectMocks
    private UserService userService;

    @Test
    @DisplayName("findUser: 존재하는 provider, providerId로 조회 시 User를 반환한다")
    void findUser_WhenUserExists_ReturnsUser() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("12345")
                .build();
        given(userRepository.findByProviderAndProviderId("GITHUB", "12345"))
                .willReturn(Optional.of(user));

        // when
        User result = userService.findUser("GITHUB", "12345");

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getProvider()).isEqualTo("GITHUB");
        assertThat(result.getProviderId()).isEqualTo("12345");
        verify(userRepository).findByProviderAndProviderId("GITHUB", "12345");
    }

    @Test
    @DisplayName("findUser: 존재하지 않는 유저 조회 시 null을 반환한다")
    void findUser_WhenUserNotExists_ReturnsNull() {
        // given
        given(userRepository.findByProviderAndProviderId("GOOGLE", "99999"))
                .willReturn(Optional.empty());

        // when
        User result = userService.findUser("GOOGLE", "99999");

        // then
        assertThat(result).isNull();
        verify(userRepository).findByProviderAndProviderId("GOOGLE", "99999");
    }

    @Test
    @DisplayName("signup: 신규 유저를 생성하여 저장하고 반환한다")
    void signup_ValidInput_SavesAndReturnsUser() {
        // given
        User savedUser = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("test-id")
                .maxDomains(10)
                .status(UserStatus.ACTIVE)
                .build();
        given(userRepository.save(any(User.class))).willReturn(savedUser);

        // when
        User result = userService.signup("GITHUB", "test-id");

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getProvider()).isEqualTo("GITHUB");
        assertThat(result.getProviderId()).isEqualTo("test-id");
        assertThat(result.getMaxDomains()).isEqualTo(10);
        assertThat(result.getStatus()).isEqualTo(UserStatus.ACTIVE);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User captured = captor.getValue();
        assertThat(captured.getProvider()).isEqualTo("GITHUB");
        assertThat(captured.getProviderId()).isEqualTo("test-id");
        verify(dailyMetricService).incrementNewUser(any(java.time.LocalDate.class));
    }

    @Test
    @DisplayName("getUserById: 존재하는 userId 조회 시 User를 반환한다")
    void getUserById_ExistingId_ReturnsUser() {
        // given
        User user = User.builder()
                .id(10L)
                .provider("GITHUB")
                .providerId("dev10")
                .build();
        given(userRepository.findById(10L)).willReturn(Optional.of(user));

        // when
        User result = userService.getUserById(10L);

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(10L);
    }

    @Test
    @DisplayName("getUserById: 존재하지 않는 userId 조회 시 NoSuchElementException이 발생한다")
    void getUserById_NonExistingId_ThrowsNoSuchElementException() {
        // given
        given(userRepository.findById(999L)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> userService.getUserById(999L))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("비정상적인 접근");
    }

    @Test
    @DisplayName("deletePending: 회원의 상태를 DELETE_PENDING으로 변경 후 저장한다")
    void deletePending_ValidUser_UpdatesStatusAndDeletePending() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("user1")
                .status(UserStatus.ACTIVE)
                .build();

        // when
        userService.deletePending(user);

        // then
        assertThat(user.getStatus()).isEqualTo(UserStatus.DELETE_PENDING);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("delete: 회원을 영구 삭제한다")
    void delete_ValidUser_DeletesUser() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("user1")
                .build();

        // when
        userService.delete(user);

        // then
        verify(userRepository).delete(user);
    }

    @Test
    @DisplayName("getAllUsers: 전체 회원 목록을 조회한다")
    void getAllUsers_ReturnsList() {
        // given
        List<User> userList = List.of(
                User.builder().id(1L).provider("GITHUB").providerId("u1").build(),
                User.builder().id(2L).provider("GOOGLE").providerId("u2").build()
        );
        given(userRepository.findAll()).willReturn(userList);

        // when
        List<User> result = userService.getAllUsers();

        // then
        assertThat(result).hasSize(2);
        verify(userRepository).findAll();
    }

    @Test
    @DisplayName("searchUsers: 검색어가 포함된 providerId를 가진 회원 목록을 조회한다")
    void searchUsers_ReturnsMatchingList() {
        // given
        List<User> matched = List.of(
                User.builder().id(1L).provider("GITHUB").providerId("test_user_01").build()
        );
        given(userRepository.findByProviderIdContaining("test_user")).willReturn(matched);

        // when
        List<User> result = userService.searchUsers("test_user");

        // then
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getProviderId()).isEqualTo("test_user_01");
        verify(userRepository).findByProviderIdContaining("test_user");
    }

    @Test
    @DisplayName("setBanned: banned가 true이면 상태를 BANNED로 변경 후 저장한다")
    void setBanned_True_SetsStatusBanned() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("u1")
                .status(UserStatus.ACTIVE)
                .build();
        given(userRepository.findById(1L)).willReturn(Optional.of(user));
        given(checkAdminService.isAdmin(1L)).willReturn(false);

        // when
        userService.setBanned(1L, true);

        // then
        assertThat(user.getStatus()).isEqualTo(UserStatus.BANNED);
        assertThat(user.isBanned()).isTrue();
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("setBanned: banned가 false이면 상태를 ACTIVE로 변경 후 저장한다")
    void setBanned_False_SetsStatusActive() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("u1")
                .status(UserStatus.BANNED)
                .build();
        given(userRepository.findById(1L)).willReturn(Optional.of(user));

        // when
        userService.setBanned(1L, false);

        // then
        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.isBanned()).isFalse();
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("updateMaxDomains: 회원의 maxDomains 값을 갱신 후 저장한다")
    void updateMaxDomains_UpdatesMaxDomains() {
        // given
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("u1")
                .maxDomains(10)
                .build();
        given(userRepository.findById(1L)).willReturn(Optional.of(user));

        // when
        userService.updateMaxDomains(1L, 20);

        // then
        assertThat(user.getMaxDomains()).isEqualTo(20);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("getTotalCount: 전체 회원 수를 반환한다")
    void getTotalCount_ReturnsCount() {
        // given
        given(userRepository.count()).willReturn(42L);

        // when
        long totalCount = userService.getTotalCount();

        // then
        assertThat(totalCount).isEqualTo(42L);
        verify(userRepository).count();
    }

    @Test
    @DisplayName("setBanned: DELETE_PENDING 사용자의 상태 변경 시 IllegalStateException이 발생한다")
    void setBanned_DeletePendingUser_ThrowsIllegalState() {
        User user = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("u1")
                .status(UserStatus.DELETE_PENDING)
                .build();
        given(userRepository.findById(1L)).willReturn(Optional.of(user));

        assertThatThrownBy(() -> userService.setBanned(1L, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("탈퇴 진행 중");

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("setBanned: 관리자 계정을 정지하려 하면 IllegalStateException이 발생한다")
    void setBanned_AdminUser_ThrowsIllegalState() {
        User admin = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("admin")
                .status(UserStatus.ACTIVE)
                .build();
        given(userRepository.findById(1L)).willReturn(Optional.of(admin));
        given(checkAdminService.isAdmin(1L)).willReturn(true);

        assertThatThrownBy(() -> userService.setBanned(1L, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("관리자 계정");

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateMaxDomains: 음수 입력 시 IllegalArgumentException이 발생한다")
    void updateMaxDomains_Negative_ThrowsIllegalArgument() {
        assertThatThrownBy(() -> userService.updateMaxDomains(1L, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 이상");

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("getBannedCount: 정지된(BANNED) 회원 수를 countByStatus로 반환한다")
    void getBannedCount_ReturnsBannedCount() {
        // given
        given(userRepository.countByStatus(UserStatus.BANNED)).willReturn(2L);

        // when
        long bannedCount = userService.getBannedCount();

        // then
        assertThat(bannedCount).isEqualTo(2L);
        verify(userRepository).countByStatus(UserStatus.BANNED);
    }

    @Test
    @DisplayName("searchUsersPaged: 필터 정규화 및 domainCount/createdAt 정렬 라우팅 검증")
    void searchUsersPaged_RoutesSortingAndNormalizesFilters() {
        org.springframework.data.domain.Page<User> emptyPage = org.springframework.data.domain.Page.empty();
        given(userRepository.searchUsersAdminOrderByDomainCountDesc(
                "100\\%", UserStatus.ACTIVE, "github", "ADMIN",
                org.springframework.data.domain.PageRequest.of(0, 10)))
                .willReturn(emptyPage);

        userService.searchUsersPaged(" 100% ", "ACTIVE", "github", "ADMIN", 0, 10, "domainCount,desc");

        verify(userRepository).searchUsersAdminOrderByDomainCountDesc(
                "100\\%", UserStatus.ACTIVE, "github", "ADMIN",
                org.springframework.data.domain.PageRequest.of(0, 10));
    }

    @Test
    @DisplayName("searchUsersPaged: 잘못된 status 또는 role 입력 시 IllegalArgumentException 발생")
    void searchUsersPaged_InvalidFilter_ThrowsIllegalArgument() {
        assertThatThrownBy(() -> userService.searchUsersPaged(null, "UNKNOWN", "ALL", "ALL", 0, 10, "createdAt,desc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> userService.searchUsersPaged(null, "ALL", "ALL", "SUPERADMIN", 0, 10, "createdAt,desc"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
