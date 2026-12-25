package top.nulldns.subdns.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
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
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserDomainServiceTest {

    @Mock
    private UserDomainRepository userDomainRepository;

    @Mock
    private ExpirationDomainDateService expirationDomainDateService;

    @Mock
    private LockService lockService;

    @InjectMocks
    private UserDomainService userDomainService;

    @Test
    @DisplayName("renewDate: 정상적인 갱신 요청 시 6개월 연장(최대 만료일 이내) 후 저장한다")
    void renewDate_ValidRequest_ExtendsExpiryDateAndSaves() {
        // given
        User user = User.builder().id(1L).build();
        LocalDate now = LocalDate.now();
        // 만료일이 현재로부터 15일 뒤 (1개월 이내이므로 isRenewable == true)
        LocalDate currentExpiry = now.plusDays(15);
        UserDomain userDomain = UserDomain.builder()
                .id(10L)
                .user(user)
                .label("test")
                .zone("nulldns.top")
                .expiryDate(currentExpiry)
                .status(Status.ACTIVE)
                .build();

        LocalDate maxDate = now.plusYears(1);
        given(lockService.lock("pdns:test.nulldns.top")).willReturn("lock-token");
        given(userDomainRepository.findByUserAndLabelAndZone(user, "test", "nulldns.top"))
                .willReturn(Optional.of(userDomain));
        given(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("nulldns.top")))
                .willReturn(maxDate);

        // when
        userDomainService.renewDate(user, FullDomain.of("test", "nulldns.top"));

        // then
        assertThat(userDomain.getExpiryDate()).isEqualTo(currentExpiry.plusMonths(6));
        verify(userDomainRepository).save(userDomain);
        verify(lockService).unlock("pdns:test.nulldns.top", "lock-token");
    }

    @Test
    @DisplayName("renewDate: 도메인 소유자가 아니거나 존재하지 않는 도메인 갱신 시 FORBIDDEN 예외 발생")
    void renewDate_NotOwnerOrNotFound_ThrowsForbidden() {
        // given
        User user = User.builder().id(1L).build();
        given(lockService.lock("pdns:test.nulldns.top")).willReturn("lock-token");
        given(userDomainRepository.findByUserAndLabelAndZone(user, "test", "nulldns.top"))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> userDomainService.renewDate(user, FullDomain.of("test", "nulldns.top")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(e -> ((ResponseStatusException) e).getStatusCode() == HttpStatus.FORBIDDEN)
                .hasMessageContaining("도메인 소유자가 아닙니다.");
        verify(userDomainRepository, never()).save(any());
        verify(lockService).unlock("pdns:test.nulldns.top", "lock-token");
    }

    @Test
    @DisplayName("renewDate: 갱신 가능 시기가 도래하지 않은 경우 BAD_REQUEST 예외 발생")
    void renewDate_NotRenewable_ThrowsBadRequest() {
        // given
        User user = User.builder().id(1L).build();
        LocalDate now = LocalDate.now();
        // 만료일이 3개월 뒤 (1개월 전 이전이므로 isRenewable == false)
        LocalDate currentExpiry = now.plusMonths(3);
        UserDomain userDomain = UserDomain.builder()
                .id(10L)
                .user(user)
                .label("test")
                .zone("nulldns.top")
                .expiryDate(currentExpiry)
                .status(Status.ACTIVE)
                .build();

        given(lockService.lock("pdns:test.nulldns.top")).willReturn("lock-token");
        given(userDomainRepository.findByUserAndLabelAndZone(user, "test", "nulldns.top"))
                .willReturn(Optional.of(userDomain));

        // when & then
        assertThatThrownBy(() -> userDomainService.renewDate(user, FullDomain.of("test", "nulldns.top")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(e -> ((ResponseStatusException) e).getStatusCode() == HttpStatus.BAD_REQUEST)
                .hasMessageContaining("갱신 가능 날짜가 아직 도래하지 않았습니다.");
        verify(userDomainRepository, never()).save(any());
        verify(lockService).unlock("pdns:test.nulldns.top", "lock-token");
    }

    @Test
    @DisplayName("createUserDomain: 신규 UserDomain 엔티티를 생성하고 저장한다")
    void createUserDomain_Valid_SavesAndReturns() {
        // given
        User user = User.builder().id(1L).build();
        LocalDate expiry = LocalDate.now().plusMonths(6);
        UserDomain createdDomain = UserDomain.builder()
                .id(100L)
                .user(user)
                .label("myhost")
                .zone("nulldns.top")
                .expiryDate(expiry)
                .status(Status.ADD_PENDING)
                .build();

        given(userDomainRepository.save(any(UserDomain.class))).willReturn(createdDomain);

        // when
        UserDomain result = userDomainService.createUserDomain(user, FullDomain.of("myhost", "nulldns.top"), expiry, Status.ADD_PENDING);

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(100L);
        assertThat(result.getLabel()).isEqualTo("myhost");
        assertThat(result.getZone()).isEqualTo("nulldns.top");
        assertThat(result.getStatus()).isEqualTo(Status.ADD_PENDING);

        ArgumentCaptor<UserDomain> captor = ArgumentCaptor.forClass(UserDomain.class);
        verify(userDomainRepository).save(captor.capture());
        UserDomain captured = captor.getValue();
        assertThat(captured.getLabel()).isEqualTo("myhost");
        assertThat(captured.getZone()).isEqualTo("nulldns.top");
        assertThat(captured.getUser()).isEqualTo(user);
        assertThat(captured.getExpiryDate()).isEqualTo(expiry);
        assertThat(captured.getStatus()).isEqualTo(Status.ADD_PENDING);
    }

    @Test
    @DisplayName("getUserDomain: User와 label, zone으로 단건 조회한다")
    void getUserDomain_ByUserAndLabelAndZone_ReturnsOptional() {
        // given
        User user = User.builder().id(1L).build();
        UserDomain domain = UserDomain.builder().id(1L).label("sub").zone("nulldns.top").build();
        given(userDomainRepository.findByUserAndLabelAndZone(user, "sub", "nulldns.top"))
                .willReturn(Optional.of(domain));

        // when
        Optional<UserDomain> result = userDomainService.getUserDomain(user, FullDomain.of("sub", "nulldns.top"));

        // then
        assertThat(result).isPresent();
        assertThat(result.get().getId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("getUserDomain: label과 zone으로 단건 조회한다")
    void getUserDomain_ByLabelAndZone_ReturnsOptional() {
        // given
        UserDomain domain = UserDomain.builder().id(2L).label("sub2").zone("nulldns.top").build();
        given(userDomainRepository.findByLabelAndZone("sub2", "nulldns.top"))
                .willReturn(Optional.of(domain));

        // when
        Optional<UserDomain> result = userDomainService.getUserDomain(FullDomain.of("sub2", "nulldns.top"));

        // then
        assertThat(result).isPresent();
        assertThat(result.get().getId()).isEqualTo(2L);
    }

    @Test
    @DisplayName("getUserDomainById: id로 도메인을 조회한다")
    void getUserDomainById_ExistingId_ReturnsDomain() {
        // given
        UserDomain domain = UserDomain.builder().id(5L).label("host").zone("nulldns.top").build();
        given(userDomainRepository.findById(5L)).willReturn(Optional.of(domain));

        // when
        UserDomain result = userDomainService.getUserDomainById(5L);

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(5L);
    }

    @Test
    @DisplayName("getUserDomainById: 존재하지 않는 id 조회 시 null을 반환한다")
    void getUserDomainById_NonExistingId_ReturnsNull() {
        // given
        given(userDomainRepository.findById(999L)).willReturn(Optional.empty());

        // when
        UserDomain result = userDomainService.getUserDomainById(999L);

        // then
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("getUserDomains: userId로 해당 유저의 모든 도메인 목록을 조회한다")
    void getUserDomains_ByUserId_ReturnsList() {
        // given
        List<UserDomain> list = List.of(
                UserDomain.builder().id(1L).label("a").zone("nulldns.top").build(),
                UserDomain.builder().id(2L).label("b").zone("nulldns.top").build()
        );
        given(userDomainRepository.findByUserId(1L)).willReturn(list);

        // when
        List<UserDomain> result = userDomainService.getUserDomains(1L);

        // then
        assertThat(result).hasSize(2);
        verify(userDomainRepository).findByUserId(1L);
    }

    @Test
    @DisplayName("getOwnedDomainCount: userId로 보유 도메인 수를 반환한다")
    void getOwnedDomainCount_ReturnsCount() {
        // given
        given(userDomainRepository.countByUserId(1L)).willReturn(3);

        // when
        int count = userDomainService.getOwnedDomainCount(1L);

        // then
        assertThat(count).isEqualTo(3);
        verify(userDomainRepository).countByUserId(1L);
    }

    @Test
    @DisplayName("isOwnerOfDomain: 유저가 해당 도메인의 소유자인지 확인한다")
    void isOwnerOfDomain_ReturnsBoolean() {
        // given
        User user = User.builder().id(1L).build();
        given(userDomainRepository.existsByLabelAndZoneAndUser("test", "nulldns.top", user)).willReturn(true);

        // when
        boolean isOwner = userDomainService.isOwnerOfDomain(user, FullDomain.of("test", "nulldns.top"));

        // then
        assertThat(isOwner).isTrue();
    }

    @Test
    @DisplayName("canAddSubDomain: 도메인이 존재하지 않으면 true, 이미 존재하면 false를 반환한다")
    void canAddSubDomain_ReturnsBoolean() {
        // given
        given(userDomainRepository.existsByLabelAndZone("test", "nulldns.top")).willReturn(false);
        given(userDomainRepository.existsByLabelAndZone("dup", "nulldns.top")).willReturn(true);

        // when & then
        assertThat(userDomainService.canAddSubDomain(FullDomain.of("test", "nulldns.top"))).isTrue();
        assertThat(userDomainService.canAddSubDomain(FullDomain.of("dup", "nulldns.top"))).isFalse();
    }

    @Test
    @DisplayName("getDomainsByStatus: 특정 Status의 도메인 목록을 조회한다")
    void getDomainsByStatus_ReturnsList() {
        // given
        List<UserDomain> domains = List.of(UserDomain.builder().id(1L).status(Status.ADD_PENDING).build());
        given(userDomainRepository.findByStatus(Status.ADD_PENDING)).willReturn(domains);

        // when
        List<UserDomain> result = userDomainService.getDomainsByStatus(Status.ADD_PENDING);

        // then
        assertThat(result).hasSize(1);
        verify(userDomainRepository).findByStatus(Status.ADD_PENDING);
    }

    @Test
    @DisplayName("getDomainsByZone: 특정 zone의 도메인 목록을 조회한다")
    void getDomainsByZone_ReturnsList() {
        // given
        List<UserDomain> domains = List.of(UserDomain.builder().id(1L).zone("nulldns.top").build());
        given(userDomainRepository.findByZone("nulldns.top")).willReturn(domains);

        // when
        List<UserDomain> result = userDomainService.getDomainsByZone(DomainZone.of("nulldns.top"));

        // then
        assertThat(result).hasSize(1);
        verify(userDomainRepository).findByZone("nulldns.top");
    }

    @Test
    @DisplayName("getExpiredDomains: 특정 날짜 이전 만료 도메인을 커서(lastId) 이후 limit 개수만큼 조회한다")
    void getExpiredDomains_ReturnsList() {
        // given
        LocalDate target = LocalDate.now();
        List<UserDomain> expired = List.of(UserDomain.builder().id(1L).build());
        given(userDomainRepository.findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(target, 0L, PageRequest.of(0, 50)))
                .willReturn(expired);

        // when
        List<UserDomain> result = userDomainService.getExpiredDomains(target, 0L, 50);

        // then
        assertThat(result).hasSize(1);
        verify(userDomainRepository).findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(target, 0L, PageRequest.of(0, 50));
    }

    @Test
    @DisplayName("searchDomainsPaged: 검색어가 포함된 도메인을 searchByFullDomain으로 페이징 조회한다")
    void searchDomainsPaged_ReturnsPage() {
        // given
        Pageable pageable = PageRequest.of(0, 10);
        Page<UserDomain> page = new PageImpl<>(List.of(UserDomain.builder().id(1L).build()), pageable, 1);
        given(userDomainRepository.searchByFullDomain("test", pageable)).willReturn(page);

        // when
        Page<UserDomain> result = userDomainService.searchDomainsPaged("test", pageable);

        // then
        assertThat(result.getContent()).hasSize(1);
        verify(userDomainRepository).searchByFullDomain("test", pageable);
    }

    @Test
    @DisplayName("searchDomainsPaged: LIKE 와일드카드 문자(%, _, \\)를 이스케이프하고 null/blank는 전체 조회로 위임한다")
    void searchDomainsPaged_EscapesLikeWildcardsAndHandlesBlank() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<UserDomain> emptyPage = Page.empty(pageable);
        given(userDomainRepository.searchByFullDomain("100\\%\\_a\\\\b", pageable)).willReturn(emptyPage);
        given(userDomainRepository.findAll(pageable)).willReturn(emptyPage);

        userDomainService.searchDomainsPaged(" 100%_a\\b ", pageable);
        userDomainService.searchDomainsPaged("   ", pageable);
        userDomainService.searchDomainsPaged(null, pageable);

        verify(userDomainRepository).searchByFullDomain("100\\%\\_a\\\\b", pageable);
        verify(userDomainRepository, times(2)).findAll(pageable);
    }

    @Test
    @DisplayName("transferOwnership: 도메인 소유자를 변경하고 저장한다")
    void transferOwnership_UpdatesOwnerAndSaves() {
        // given
        User oldOwner = User.builder().id(1L).build();
        User newOwner = User.builder().id(2L).build();
        UserDomain domain = UserDomain.builder()
                .id(1L)
                .user(oldOwner)
                .label("test")
                .zone("nulldns.top")
                .build();
        given(userDomainRepository.findByLabelAndZone("test", "nulldns.top"))
                .willReturn(Optional.of(domain));

        // when
        userDomainService.transferOwnership(FullDomain.of("test", "nulldns.top"), newOwner);

        // then
        assertThat(domain.getUser()).isEqualTo(newOwner);
        verify(userDomainRepository).save(domain);
    }

    @Test
    @DisplayName("transferOwnership: 미존재 도메인 시 NoSuchElementException을 던진다")
    void transferOwnership_MissingDomain_ThrowsNoSuchElement() {
        User newOwner = User.builder().id(2L).build();
        given(userDomainRepository.findByLabelAndZone("missing", "nulldns.top"))
                .willReturn(Optional.empty());

        assertThatThrownBy(() -> userDomainService.transferOwnership(FullDomain.of("missing", "nulldns.top"), newOwner))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(userDomainRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateExpiryDate: domainId로 조회 후 만료일을 변경하고 저장한다")
    void updateExpiryDate_UpdatesDateAndSaves() {
        // given
        LocalDate newExpiry = LocalDate.of(2027, 1, 1);
        UserDomain domain = UserDomain.builder().id(1L).expiryDate(LocalDate.now()).build();
        given(userDomainRepository.findById(1L)).willReturn(Optional.of(domain));

        // when
        userDomainService.updateExpiryDate(1L, newExpiry);

        // then
        assertThat(domain.getExpiryDate()).isEqualTo(newExpiry);
        verify(userDomainRepository).save(domain);
    }

    @Test
    @DisplayName("updateExpiryDate: 미존재 domainId면 NoSuchElementException을 던진다")
    void updateExpiryDate_MissingDomain_ThrowsNoSuchElement() {
        given(userDomainRepository.findById(999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> userDomainService.updateExpiryDate(999L, LocalDate.of(2027, 1, 1)))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(userDomainRepository, never()).save(any());
    }

    @Test
    @DisplayName("setStatusActive(단건): 상태를 ACTIVE로 변경 후 저장한다")
    void setStatusActive_Single_UpdatesStatusAndSaves() {
        // given
        UserDomain domain = UserDomain.builder().id(1L).status(Status.ADD_PENDING).build();

        // when
        userDomainService.setStatusActive(domain);

        // then
        assertThat(domain.getStatus()).isEqualTo(Status.ACTIVE);
        verify(userDomainRepository).save(domain);
    }

    @Test
    @DisplayName("setDeletePending: 여러 도메인의 상태를 DELETE_PENDING으로 변경 후 saveAll 한다")
    void setDeletePending_UpdatesStatusAndSavesAll() {
        // given
        List<UserDomain> domains = List.of(
                UserDomain.builder().id(1L).status(Status.ACTIVE).build()
        );

        // when
        userDomainService.setDeletePending(domains);

        // then
        assertThat(domains.get(0).getStatus()).isEqualTo(Status.DELETE_PENDING);
        verify(userDomainRepository).saveAll(domains);
    }

    @Test
    @DisplayName("deleteUserDomain: 도메인을 단건 삭제한다")
    void deleteUserDomain_DeletesEntity() {
        // given
        UserDomain domain = UserDomain.builder().id(1L).build();

        // when
        userDomainService.deleteUserDomain(domain);

        // then
        verify(userDomainRepository).delete(domain);
    }

    @Test
    @DisplayName("deleteUserDomains: 도메인 목록을 일괄 삭제한다")
    void deleteUserDomains_DeletesList() {
        // given
        List<UserDomain> domains = List.of(UserDomain.builder().id(1L).build());

        // when
        userDomainService.deleteUserDomains(domains);

        // then
        verify(userDomainRepository).deleteAll(domains);
    }

    @Test
    @DisplayName("getTotalDomainCount: 전체 도메인 수를 반환한다")
    void getTotalDomainCount_ReturnsCount() {
        // given
        given(userDomainRepository.count()).willReturn(150L);

        // when
        long count = userDomainService.getTotalDomainCount();

        // then
        assertThat(count).isEqualTo(150L);
        verify(userDomainRepository).count();
    }

    @Test
    @DisplayName("NEW-08: 비활성(BANNED/DELETE_PENDING) 사용자의 renewDate 요청 시 FORBIDDEN 예외가 발생한다")
    void renewDate_InactiveUser_ThrowsForbidden() {
        User bannedUser = User.builder().id(1L).status(UserStatus.BANNED).build();
        User deletingUser = User.builder().id(2L).status(UserStatus.DELETE_PENDING).build();

        assertThatThrownBy(() -> userDomainService.renewDate(bannedUser, FullDomain.of("test", "nulldns.top")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(e -> ((ResponseStatusException) e).getStatusCode() == HttpStatus.FORBIDDEN);

        assertThatThrownBy(() -> userDomainService.renewDate(deletingUser, FullDomain.of("test", "nulldns.top")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(e -> ((ResponseStatusException) e).getStatusCode() == HttpStatus.FORBIDDEN);

        verify(userDomainRepository, never()).findByUserAndLabelAndZone(any(), any(), any());
        verify(lockService, never()).lock(any());
    }

    @Test
    @DisplayName("renewDate: ACTIVE가 아닌 상태(DELETE_PENDING/ADD_PENDING) 도메인 갱신 시 CONFLICT 예외 발생 후 락 해제")
    void renewDate_NonActiveDomainStatus_ThrowsConflictAndUnlocks() {
        User user = User.builder().id(1L).build();
        UserDomain deletingDomain = UserDomain.builder()
                .id(10L)
                .user(user)
                .label("test")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusDays(10))
                .status(Status.DELETE_PENDING)
                .build();

        given(lockService.lock("pdns:test.nulldns.top")).willReturn("lock-token");
        given(userDomainRepository.findByUserAndLabelAndZone(user, "test", "nulldns.top"))
                .willReturn(Optional.of(deletingDomain));

        assertThatThrownBy(() -> userDomainService.renewDate(user, FullDomain.of("test", "nulldns.top")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(e -> ((ResponseStatusException) e).getStatusCode() == HttpStatus.CONFLICT);

        verify(userDomainRepository, never()).save(any());
        verify(lockService).unlock("pdns:test.nulldns.top", "lock-token");
    }

    @Test
    @DisplayName("UserDomain: expiryDate null 시 갱신 불가 판정 및 만료일 단축 방지")
    void userDomain_NullAndShorteningProtection() {
        UserDomain nullExpiry = UserDomain.builder()
                .id(1L).label("nulltest").zone("nulldns.top").expiryDate(null).status(Status.ACTIVE).build();
        assertThat(nullExpiry.isRenewable()).isFalse();

        LocalDate currentExpiry = LocalDate.now().plusDays(15);
        UserDomain domain = UserDomain.builder()
                .id(2L).label("shorttest").zone("nulldns.top").expiryDate(currentExpiry).status(Status.ACTIVE).build();
        domain.renewDate(currentExpiry.minusDays(5));
        assertThat(domain.getExpiryDate()).isEqualTo(currentExpiry);
    }

    @Test
    @DisplayName("searchDomainsAdmin: expiryDate/createdAt/fullDomain 정렬 매핑 및 필터 검증")
    void searchDomainsAdmin_MapsSortAndValidatesFilters() {
        given(userDomainRepository.searchDomainsAdmin(
                any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
                .willReturn(Page.empty());

        userDomainService.searchDomainsAdmin(" test ", "SOON30", "nulldns.top", "A", 1L, 0, 8, "expiryDate,desc");

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(userDomainRepository).searchDomainsAdmin(
                org.mockito.ArgumentMatchers.eq("test"),
                org.mockito.ArgumentMatchers.eq("SOON30"),
                org.mockito.ArgumentMatchers.eq("nulldns.top"),
                org.mockito.ArgumentMatchers.eq(top.nulldns.subdns.common.vo.RecordType.A),
                org.mockito.ArgumentMatchers.eq(1L),
                any(LocalDate.class),
                any(LocalDate.class),
                pageableCaptor.capture()
        );
        Pageable captured = pageableCaptor.getValue();
        assertThat(captured.getPageNumber()).isEqualTo(0);
        assertThat(captured.getPageSize()).isEqualTo(8);
        assertThat(captured.getSort().getOrderFor("expiryDate").getDirection())
                .isEqualTo(org.springframework.data.domain.Sort.Direction.DESC);
        assertThat(captured.getSort().getOrderFor("id").getDirection())
                .isEqualTo(org.springframework.data.domain.Sort.Direction.ASC);

        assertThatThrownBy(() -> userDomainService.searchDomainsAdmin(null, "BAD_QUICK", "ALL", "ALL", null, 0, 8, "expiryDate,asc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> userDomainService.searchDomainsAdmin(null, "ALL", "ALL", "MX", null, 0, 8, "expiryDate,asc"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("getDomainQuickCounts: 집계 배열을 all/active/soon30/pending/expired 맵으로 변환한다")
    void getDomainQuickCounts_MapsRowToMap() {
        Object[] row = new Object[]{10L, 6L, 2L, 1L, 3L};
        given(userDomainRepository.countDomainsByQuickStatus(
                org.mockito.ArgumentMatchers.eq(1L), any(LocalDate.class), any(LocalDate.class)))
                .willReturn(List.<Object[]>of(row));

        java.util.Map<String, Long> counts = userDomainService.getDomainQuickCounts(1L);

        assertThat(counts).containsEntry("all", 10L)
                .containsEntry("active", 6L)
                .containsEntry("soon30", 2L)
                .containsEntry("pending", 1L)
                .containsEntry("expired", 3L);
    }
}
