package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.UserDomainRepository;
import top.nulldns.subdns.service.facade.ExpirationDomainDateService;
import top.nulldns.subdns.service.infra.LockService;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserDomainService {

    private final UserDomainRepository userDomainRepository;
    private final ExpirationDomainDateService expirationDomainDateService;
    private final LockService lockService;

    public void renewDate(User user, FullDomain fullDomain) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "활성 상태의 사용자만 도메인을 갱신할 수 있습니다.");
        }

        String lockKey = LockService.domainLockKey(fullDomain);
        String lockToken = lockService.lock(lockKey);
        try {
            UserDomain userDomain = userDomainRepository.findByUserAndLabelAndZone(user, fullDomain.labelValue(), fullDomain.zoneValue())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "도메인 소유자가 아닙니다."));

            if (userDomain.getStatus() != Status.ACTIVE) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "활성 상태의 도메인만 갱신할 수 있습니다.");
            }

            if (!userDomain.isRenewable()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "도메인을 갱신할 수 없습니다. 갱신 가능 날짜가 아직 도래하지 않았습니다.");
            }

            LocalDate maximumExpiryDate = expirationDomainDateService.getDomainExpiryDate(fullDomain.zone());
            userDomain.renewDate(maximumExpiryDate);
            userDomainRepository.save(userDomain);
        } finally {
            try {
                lockService.unlock(lockKey, lockToken);
            } catch (Exception e) {
                log.error("도메인 갱신 락 해제 실패 ({}): {}", fullDomain, e.toString());
            }
        }
    }

    public UserDomain createUserDomain(User user, FullDomain fullDomain, LocalDate expiryDate, Status status) {
        UserDomain userDomain = UserDomain.builder()
                .user(user)
                .label(fullDomain.labelValue())
                .zone(fullDomain.zoneValue())
                .expiryDate(expiryDate)
                .status(status)
                .build();
        return userDomainRepository.save(userDomain);
    }

    public Optional<UserDomain> getUserDomain(User user, FullDomain fullDomain) {
        return userDomainRepository.findByUserAndLabelAndZone(user, fullDomain.labelValue(), fullDomain.zoneValue());
    }

    public Optional<UserDomain> getUserDomain(FullDomain fullDomain) {
        return userDomainRepository.findByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue());
    }

    public UserDomain getUserDomainById(Long id) {
        return userDomainRepository.findById(id).orElse(null);
    }

    public List<UserDomain> getUserDomains(Long userId) {
        return userDomainRepository.findByUserId(userId);
    }

    public int getOwnedDomainCount(Long userId) {
        return userDomainRepository.countByUserId(userId);
    }

    public boolean isOwnerOfDomain(User user, FullDomain fullDomain) {
        return userDomainRepository.existsByLabelAndZoneAndUser(fullDomain.labelValue(), fullDomain.zoneValue(), user);
    }

    public boolean canAddSubDomain(FullDomain fullDomain) {
        return !userDomainRepository.existsByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue());
    }

    public List<UserDomain> getDomainsByStatus(Status status) {
        return userDomainRepository.findByStatus(status);
    }

    public List<UserDomain> getDomainsByZone(DomainZone zone) {
        return userDomainRepository.findByZone(zone.value());
    }

    public List<UserDomain> getExpiredDomains(LocalDate date, Long lastId, int limit) {
        long cursor = (lastId == null) ? 0L : lastId;
        return userDomainRepository.findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(
                date, cursor, PageRequest.of(0, limit)
        );
    }

    public Page<UserDomain> searchDomainsPaged(String query, Pageable pageable) {
        if (query == null || query.isBlank()) {
            return userDomainRepository.findAll(pageable);
        }
        return userDomainRepository.searchByFullDomain(escapeLikeQuery(query.trim()), pageable);
    }

    // SQL LIKE 와일드카드 문자(\, %, _)를 리터럴로 검색되도록 이스케이프
    private String escapeLikeQuery(String query) {
        return query
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    public void transferOwnership(FullDomain fullDomain, User newOwner) {
        UserDomain domain = userDomainRepository.findByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue())
                .orElseThrow(() -> new NoSuchElementException("존재하지 않는 도메인입니다."));
        domain.transferOwnership(newOwner);
        userDomainRepository.save(domain);
    }

    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        if (newExpiryDate == null) {
            throw new IllegalArgumentException("만료일은 필수입니다.");
        }
        UserDomain domain = userDomainRepository.findById(domainId)
                .orElseThrow(() -> new NoSuchElementException("존재하지 않는 도메인입니다."));
        domain.updateExpiryDate(newExpiryDate);
        userDomainRepository.save(domain);
    }

    public void setStatusActive(UserDomain domain) {
        domain.changeStatus(Status.ACTIVE);
        userDomainRepository.save(domain);
    }

    public void setDeletePending(List<UserDomain> domains) {
        for (UserDomain domain : domains) {
            domain.changeStatus(Status.DELETE_PENDING);
        }
        userDomainRepository.saveAll(domains);
    }

    public void deleteUserDomain(UserDomain domain) {
        userDomainRepository.delete(domain);
    }

    public void deleteUserDomains(List<UserDomain> domains) {
        userDomainRepository.deleteAll(domains);
    }

    public long getTotalDomainCount() {
        return userDomainRepository.count();
    }
}
