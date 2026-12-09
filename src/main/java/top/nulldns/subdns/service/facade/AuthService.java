package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.LockService;

@Service
@RequiredArgsConstructor
public class AuthService {
    private static final String USER_LOCK_KEY_PREFIX = "pdns:user:";

    private final PDNSService pdnsService;
    private final UserService userService;
    private final CheckAdminService checkAdminService;
    private final LockService lockService;

    public void deleteUserAndData(Long userId) {
        String userLockKey = USER_LOCK_KEY_PREFIX + userId;
        String userLockValue = lockService.lock(userLockKey);

        try {
            User user = userService.getUserById(userId);
            userService.deletePending(user);
            pdnsService.deleteSubRecordsByUserId(userId);
            boolean wasAdmin = checkAdminService.removeAdminByUserId(userId);
            userService.delete(user);
            if (wasAdmin) {
                checkAdminService.refreshAdmins(true);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }
}
