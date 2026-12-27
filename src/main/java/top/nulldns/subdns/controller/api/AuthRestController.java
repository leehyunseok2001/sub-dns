package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import top.nulldns.subdns.dto.IdDto;
import top.nulldns.subdns.service.facade.AuthService;

import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api")
@AllArgsConstructor
@Slf4j
public class AuthRestController {
    private final AuthService authService;

    /**
     * 현재 로그인 사용자 ID 조회 (미로그인 시 401 반환)
     */
    @GetMapping("/me")
    public ResponseEntity<IdDto> me(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Long userId = (Long) session.getAttribute("userId");
        String id = (String) session.getAttribute("id");

        return (userId == null || id == null)
                ? ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
                : ResponseEntity.ok(new IdDto(id));
    }

    /**
     * 회원 탈퇴 처리 및 세션·보안 컨텍스트 초기화
     */
    @DeleteMapping("/leave")
    public ResponseEntity<Void> leave(HttpSession session) {
        Long userId = (Long) session.getAttribute("userId");
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            authService.deleteUserAndData(userId);
        } catch (NoSuchElementException e) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (Exception e) {
            log.error("회원 탈퇴 중 오류 발생: {}", e.toString());
            log.error("탈퇴 시도한 유저 ID: {}", userId);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        session.invalidate();
        SecurityContextHolder.clearContext();

        return ResponseEntity.ok().build();
    }
}
