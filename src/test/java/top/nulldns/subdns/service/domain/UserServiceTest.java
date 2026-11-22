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
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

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
    @DisplayName("addUser: 신규 유저를 생성하여 저장하고 반환한다")
    void addUser_ValidInput_SavesAndReturnsUser() {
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
        User result = userService.addUser("GITHUB", "test-id");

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
    }

    @Test
    @DisplayName("signup: addUser를 통해 신규 유저를 가입 처리한다")
    void signup_DelegatesToAddUser() {
        // given
        User savedUser = User.builder()
                .id(2L)
                .provider("GOOGLE")
                .providerId("google-sub")
                .build();
        given(userRepository.save(any(User.class))).willReturn(savedUser);

        // when
        User result = userService.signup("GOOGLE", "google-sub");

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(2L);
        assertThat(result.getProvider()).isEqualTo("GOOGLE");
        verify(userRepository).save(any(User.class));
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
    @DisplayName("getBannedCount: 정지된(BANNED) 회원 수를 반환한다")
    void getBannedCount_ReturnsBannedCount() {
        // given
        List<User> bannedUsers = List.of(
                User.builder().id(1L).status(UserStatus.BANNED).build(),
                User.builder().id(2L).status(UserStatus.BANNED).build()
        );
        given(userRepository.findByStatus(UserStatus.BANNED)).willReturn(bannedUsers);

        // when
        long bannedCount = userService.getBannedCount();

        // then
        assertThat(bannedCount).isEqualTo(2L);
        verify(userRepository).findByStatus(UserStatus.BANNED);
    }
}
