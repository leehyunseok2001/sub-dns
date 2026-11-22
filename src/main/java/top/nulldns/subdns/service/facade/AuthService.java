package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.UserService;

@Service
@RequiredArgsConstructor
public class AuthService {
    private final PDNSService pdnsService;
    private final UserService userService;

    public void deleteUserAndData(Long userId) {
        User user = userService.getUserById(userId);
        userService.deletePending(user);
        pdnsService.deleteSubRecordsByUserId(userId);
        userService.delete(user);
    }
}
