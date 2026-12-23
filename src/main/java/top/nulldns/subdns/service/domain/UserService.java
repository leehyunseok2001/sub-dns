package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.repository.UserRepository;

import java.util.List;
import java.util.NoSuchElementException;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {
    private final UserRepository userRepository;
    private final CheckAdminService checkAdminService;

    public User findUser(String provider, String providerId) {
        return userRepository.findByProviderAndProviderId(provider, providerId).orElse(null);
    }

    public User signup(String provider, String providerId) {
        User newUser = User.builder()
                .provider(provider)
                .providerId(providerId)
                .build();
        return userRepository.save(newUser);
    }

    public User getUserById(Long userId) {
        return userRepository.findById(userId).orElseThrow(
                () -> new NoSuchElementException("비정상적인 접근 (없는 계정입니다)")
        );
    }

    public void deletePending(User user) {
        user.setDeletePending();
        userRepository.save(user);
    }

    // 탈퇴 실패 시 DELETE_PENDING 상태를 ACTIVE로 원복
    public void restoreActive(User user) {
        user.updateStatus(UserStatus.ACTIVE);
        userRepository.save(user);
    }

    public void delete(User user) {
        userRepository.delete(user);
    }

    public List<User> getAllUsers() {
        return userRepository.findAll();
    }

    public List<User> searchUsers(String query) {
        return userRepository.findByProviderIdContaining(query);
    }

    public void setBanned(Long userId, boolean banned) {
        User user = getUserById(userId);
        if (user.getStatus() == UserStatus.DELETE_PENDING) {
            throw new IllegalStateException("탈퇴 진행 중인 사용자의 상태는 변경할 수 없습니다.");
        }
        if (banned && checkAdminService.isAdmin(userId)) {
            throw new IllegalStateException("관리자 계정은 정지할 수 없습니다.");
        }
        user.updateStatus(banned ? UserStatus.BANNED : UserStatus.ACTIVE);
        userRepository.save(user);
    }

    public void updateMaxDomains(Long userId, int maxDomains) {
        if (maxDomains < 0) {
            throw new IllegalArgumentException("최대 도메인 수는 0 이상이어야 합니다.");
        }
        User user = getUserById(userId);
        user.updateMaxDomains(maxDomains);
        userRepository.save(user);
    }

    public long getTotalCount() {
        return userRepository.count();
    }

    public long getBannedCount() {
        return userRepository.countByStatus(UserStatus.BANNED);
    }
}
