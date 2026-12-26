package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.LockService;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {
    private static final String USER_LOCK_KEY_PREFIX = "pdns:user:";

    private final PDNSService pdnsService;
    private final UserService userService;
    private final CheckAdminService checkAdminService;
    private final LockService lockService;

    /**
     * 신규 회원 가입 처리 위임
     */
    public User signup(String provider, String providerId) {
        return userService.signup(provider, providerId);
    }

    /**
     * 회원 탈퇴 및 보유 도메인·레코드·관리자 권한 일괄 삭제 (실패 시 사용자 상태 원복)
     */
    public void deleteUserAndData(Long userId) {
        // 탈퇴 중 동시 요청 막으려고 유저 단위 락 잡음
        String userLockKey = USER_LOCK_KEY_PREFIX + userId;
        String userLockValue = lockService.lock(userLockKey);

        try {
            // DELETE_PENDING 전환 후 보유 도메인·관리자 권한·계정 순차 삭제
            User user = userService.getUserById(userId);
            userService.deletePending(user);

            boolean wasAdmin;
            try {
                pdnsService.deleteSubRecordsByUserId(userId);
                wasAdmin = checkAdminService.removeAdminByUserId(userId);
                userService.delete(user);
            } catch (RuntimeException e) {
                // 도메인·계정 삭제 중 실패 시 DELETE_PENDING 고착을 막기 위해 ACTIVE로 원복
                try {
                    userService.restoreActive(user);
                } catch (Exception restoreEx) {
                    log.error("탈퇴 실패 후 사용자 상태 원복 실패 (userId={}): {}", userId, restoreEx.toString());
                }
                throw e;
            }

            // 관리자 계정이었다면 다른 서버에도 관리자 캐시 갱신 전파
            if (wasAdmin) {
                try {
                    checkAdminService.refreshAdmins(true);
                } catch (Exception e) {
                    log.warn("관리자 탈퇴 후 관리자 캐시 전파 실패 (userId={}): {}", userId, e.toString());
                }
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }
}
