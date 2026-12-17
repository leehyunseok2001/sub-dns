package top.nulldns.subdns.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.dto.SubDomainDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DomainRecordRepository;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DomainRecordServiceTest {

    @Mock
    private DomainRecordRepository domainRecordRepository;

    @InjectMocks
    private DomainRecordService domainRecordService;

    @Test
    @DisplayName("createRecord(5개 파라미터): 지정된 정보로 DomainRecord 생성 및 저장")
    void createRecord_WithAllArgs_SavesAndReturns() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).label("sub").zone("nulldns.top").build();
        DomainRecord record = DomainRecord.builder()
                .id(10L)
                .userDomain(userDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(1800)
                .status(Status.ACTIVE)
                .build();
        given(domainRecordRepository.save(any(DomainRecord.class))).willReturn(record);

        // when
        DomainRecord result = domainRecordService.createRecord(userDomain, RecordType.A, "1.2.3.4", 1800, Status.ACTIVE);

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(10L);
        assertThat(result.getRecordType()).isEqualTo(RecordType.A);
        assertThat(result.getContent()).isEqualTo("1.2.3.4");
        assertThat(result.getTtl()).isEqualTo(1800);
        assertThat(result.getStatus()).isEqualTo(Status.ACTIVE);

        ArgumentCaptor<DomainRecord> captor = ArgumentCaptor.forClass(DomainRecord.class);
        verify(domainRecordRepository).save(captor.capture());
        DomainRecord captured = captor.getValue();
        assertThat(captured.getUserDomain()).isEqualTo(userDomain);
        assertThat(captured.getRecordType()).isEqualTo(RecordType.A);
        assertThat(captured.getContent()).isEqualTo("1.2.3.4");
        assertThat(captured.getTtl()).isEqualTo(1800);
        assertThat(captured.getStatus()).isEqualTo(Status.ACTIVE);
        assertThat(userDomain.getRecords()).containsExactly(record);
    }

    @Test
    @DisplayName("createRecord(3개 파라미터): ttl=3600, status=ADD_PENDING 기본값으로 생성 및 저장")
    void createRecord_WithDefaultArgs_SavesWithDefaults() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).build();
        DomainRecord record = DomainRecord.builder()
                .id(11L)
                .userDomain(userDomain)
                .recordType(RecordType.TXT)
                .content("sample-text")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordRepository.save(any(DomainRecord.class))).willReturn(record);

        // when
        DomainRecord result = domainRecordService.createRecord(userDomain, RecordType.TXT, "sample-text");

        // then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(11L);

        ArgumentCaptor<DomainRecord> captor = ArgumentCaptor.forClass(DomainRecord.class);
        verify(domainRecordRepository).save(captor.capture());
        DomainRecord captured = captor.getValue();
        assertThat(captured.getTtl()).isEqualTo(3600);
        assertThat(captured.getStatus()).isEqualTo(Status.ADD_PENDING);
    }

    @Test
    @DisplayName("updateContent: content 필드를 수정하고 저장한다")
    void updateContent_UpdatesContentAndSaves() {
        // given
        DomainRecord record = DomainRecord.builder().id(1L).content("old-ip").build();

        // when
        domainRecordService.updateContent(record, "new-ip");

        // then
        assertThat(record.getContent()).isEqualTo("new-ip");
        verify(domainRecordRepository).save(record);
    }

    @Test
    @DisplayName("updateContentAndSetPending: content 수정 및 status를 UPDATE_PENDING으로 변경 후 저장한다")
    void updateContentAndSetPending_UpdatesContentAndStatusAndSaves() {
        // given
        DomainRecord record = DomainRecord.builder()
                .id(1L)
                .content("old-ip")
                .status(Status.ACTIVE)
                .build();

        // when
        domainRecordService.updateContentAndSetPending(record, "new-ip");

        // then
        assertThat(record.getContent()).isEqualTo("new-ip");
        assertThat(record.getStatus()).isEqualTo(Status.UPDATE_PENDING);
        verify(domainRecordRepository).save(record);
    }

    @Test
    @DisplayName("setStatusActive(단건): status를 ACTIVE로 변경 후 저장한다")
    void setStatusActive_Single_UpdatesStatusToActive() {
        // given
        DomainRecord record = DomainRecord.builder().id(1L).status(Status.ADD_PENDING).build();

        // when
        domainRecordService.setStatusActive(record);

        // then
        assertThat(record.getStatus()).isEqualTo(Status.ACTIVE);
        verify(domainRecordRepository).save(record);
    }

    @Test
    @DisplayName("setStatusActive(다건): 레코드 목록의 status를 ACTIVE로 변경 후 saveAll 한다")
    void setStatusActive_List_UpdatesStatusToActiveForAll() {
        // given
        List<DomainRecord> records = List.of(
                DomainRecord.builder().id(1L).status(Status.ADD_PENDING).build(),
                DomainRecord.builder().id(2L).status(Status.UPDATE_PENDING).build()
        );

        // when
        domainRecordService.setStatusActive(records);

        // then
        assertThat(records.get(0).getStatus()).isEqualTo(Status.ACTIVE);
        assertThat(records.get(1).getStatus()).isEqualTo(Status.ACTIVE);
        verify(domainRecordRepository).saveAll(records);
    }

    @Test
    @DisplayName("setDeletePending: 레코드 목록의 status를 DELETE_PENDING으로 변경 후 saveAll 한다")
    void setDeletePending_UpdatesStatusToDeletePendingForAll() {
        // given
        List<DomainRecord> records = List.of(
                DomainRecord.builder().id(1L).status(Status.ACTIVE).build()
        );

        // when
        domainRecordService.setDeletePending(records);

        // then
        assertThat(records.get(0).getStatus()).isEqualTo(Status.DELETE_PENDING);
        verify(domainRecordRepository).saveAll(records);
    }

    @Test
    @DisplayName("deleteRecord: 레코드를 단건 삭제한다")
    void deleteRecord_DeletesRecord() {
        // given
        DomainRecord record = DomainRecord.builder().id(1L).build();

        // when
        domainRecordService.deleteRecord(record);

        // then
        verify(domainRecordRepository).delete(record);
    }

    @Test
    @DisplayName("deleteRecords: 레코드 목록을 일괄 삭제한다")
    void deleteRecords_DeletesAll() {
        // given
        List<DomainRecord> records = List.of(DomainRecord.builder().id(1L).build());

        // when
        domainRecordService.deleteRecords(records);

        // then
        verify(domainRecordRepository).deleteAll(records);
    }

    @Test
    @DisplayName("getRecord(userDomain, recordType): userDomain과 recordType으로 단건 조회한다")
    void getRecord_ByUserDomainAndType_ReturnsOptional() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).build();
        DomainRecord record = DomainRecord.builder().id(5L).recordType(RecordType.A).build();
        given(domainRecordRepository.findByUserDomainAndRecordType(userDomain, RecordType.A))
                .willReturn(Optional.of(record));

        // when
        Optional<DomainRecord> result = domainRecordService.getRecord(userDomain, RecordType.A);

        // then
        assertThat(result).isPresent();
        assertThat(result.get().getId()).isEqualTo(5L);
    }

    @Test
    @DisplayName("getRecord(user, label, zone, recordType): user, label, zone, recordType으로 단건 조회한다")
    void getRecord_ByUserAndDomainAndType_ReturnsMatchingRecord() {
        // given
        User user = User.builder().id(1L).build();
        User otherUser = User.builder().id(2L).build();
        UserDomain myDomain = UserDomain.builder().id(10L).user(user).label("sub").zone("nulldns.top").build();
        UserDomain otherDomain = UserDomain.builder().id(20L).user(otherUser).label("sub").zone("nulldns.top").build();

        DomainRecord target = DomainRecord.builder().id(1L).userDomain(myDomain).recordType(RecordType.A).content("1.1.1.1").build();
        DomainRecord other = DomainRecord.builder().id(2L).userDomain(otherDomain).recordType(RecordType.A).content("2.2.2.2").build();

        given(domainRecordRepository.findByUserAndLabelAndZoneAndRecordType(user, "sub", "nulldns.top", RecordType.A))
                .willReturn(Optional.of(target));

        // when
        Optional<DomainRecord> result = domainRecordService.getRecord(user, FullDomain.of("sub", "nulldns.top"), RecordType.A);

        // then
        assertThat(result).isPresent();
        assertThat(result.get().getId()).isEqualTo(1L);
        assertThat(result.get().getContent()).isEqualTo("1.1.1.1");
        verify(domainRecordRepository).findByUserAndLabelAndZoneAndRecordType(user, "sub", "nulldns.top", RecordType.A);
    }

    @Test
    @DisplayName("getRecordsByDomain(userDomain): 도메인 엔티티로 레코드 목록을 조회한다")
    void getRecordsByDomain_ByUserDomain_ReturnsList() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).build();
        List<DomainRecord> list = List.of(DomainRecord.builder().id(1L).recordType(RecordType.A).build());
        given(domainRecordRepository.findByUserDomain(userDomain)).willReturn(list);

        // when
        List<DomainRecord> result = domainRecordService.getRecordsByDomain(userDomain);

        // then
        assertThat(result).hasSize(1);
        verify(domainRecordRepository).findByUserDomain(userDomain);
    }

    @Test
    @DisplayName("getRecordsByDomain(fullDomain): DELETE_PENDING을 포함한 모든 상태의 레코드 목록을 조회한다")
    void getRecordsByDomain_ByFullDomain_ReturnsAllRecordsIncludingDeletePending() {
        // given
        List<DomainRecord> list = List.of(
                DomainRecord.builder().id(1L).recordType(RecordType.A).status(Status.ACTIVE).build(),
                DomainRecord.builder().id(2L).recordType(RecordType.TXT).status(Status.DELETE_PENDING).build()
        );
        given(domainRecordRepository.findByUserDomain_LabelAndUserDomain_Zone("sub", "nulldns.top"))
                .willReturn(list);

        // when
        List<DomainRecord> result = domainRecordService.getRecordsByDomain(FullDomain.of("sub", "nulldns.top"));

        // then
        assertThat(result).hasSize(2);
        verify(domainRecordRepository).findByUserDomain_LabelAndUserDomain_Zone("sub", "nulldns.top");
    }

    @Test
    @DisplayName("getActiveRecordsByDomain(label, zone): DELETE_PENDING을 제외한 레코드 목록을 조회한다")
    void getActiveRecordsByDomain_ReturnsNonDeletePendingList() {
        // given
        List<DomainRecord> list = List.of(DomainRecord.builder().id(1L).recordType(RecordType.AAAA).build());
        given(domainRecordRepository.findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("sub", "nulldns.top", Status.DELETE_PENDING))
                .willReturn(list);

        // when
        List<DomainRecord> result = domainRecordService.getActiveRecordsByDomain(FullDomain.of("sub", "nulldns.top"));

        // then
        assertThat(result).hasSize(1);
        verify(domainRecordRepository).findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("sub", "nulldns.top", Status.DELETE_PENDING);
    }

    @Test
    @DisplayName("getRecordsByDomainAndStatus: 도메인 엔티티와 상태로 레코드 목록을 조회한다")
    void getRecordsByDomainAndStatus_ReturnsList() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).build();
        List<DomainRecord> list = List.of(DomainRecord.builder().id(1L).status(Status.DELETE_PENDING).build());
        given(domainRecordRepository.findByUserDomainAndStatus(userDomain, Status.DELETE_PENDING))
                .willReturn(list);

        // when
        List<DomainRecord> result = domainRecordService.getRecordsByDomainAndStatus(userDomain, Status.DELETE_PENDING);

        // then
        assertThat(result).hasSize(1);
        verify(domainRecordRepository).findByUserDomainAndStatus(userDomain, Status.DELETE_PENDING);
    }

    @Test
    @DisplayName("getRecordsByStatus: status로 레코드 목록을 조회한다")
    void getRecordsByStatus_ReturnsList() {
        // given
        List<DomainRecord> list = List.of(DomainRecord.builder().id(1L).status(Status.ADD_PENDING).build());
        given(domainRecordRepository.findByStatus(Status.ADD_PENDING)).willReturn(list);

        // when
        List<DomainRecord> result = domainRecordService.getRecordsByStatus(Status.ADD_PENDING);

        // then
        assertThat(result).hasSize(1);
        verify(domainRecordRepository).findByStatus(Status.ADD_PENDING);
    }

    @Test
    @DisplayName("getRecordTypes: 도메인에 등록된 recordType Set을 반환한다")
    void getRecordTypes_ReturnsSetOfTypes() {
        // given
        List<DomainRecord> list = List.of(
                DomainRecord.builder().id(1L).recordType(RecordType.A).build(),
                DomainRecord.builder().id(2L).recordType(RecordType.TXT).build(),
                DomainRecord.builder().id(3L).recordType(RecordType.A).build()
        );
        given(domainRecordRepository.findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("sub", "nulldns.top", Status.DELETE_PENDING))
                .willReturn(list);

        // when
        Set<RecordType> types = domainRecordService.getRecordTypes(FullDomain.of("sub", "nulldns.top"));

        // then
        assertThat(types).containsExactlyInAnyOrder(RecordType.A, RecordType.TXT);
        verify(domainRecordRepository).findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("sub", "nulldns.top", Status.DELETE_PENDING);
    }

    @Test
    @DisplayName("createRecord 및 getRecord: recordType이 null이면 IllegalArgumentException을 던지고 리포지토리를 호출하지 않는다")
    void nullRecordType_ThrowsIllegalArgumentException() {
        User user = User.builder().id(1L).build();
        UserDomain userDomain = UserDomain.builder().id(1L).build();
        FullDomain fullDomain = FullDomain.of("sub", "nulldns.top");

        assertThatThrownBy(() -> domainRecordService.createRecord(userDomain, null, "1.2.3.4", 3600, Status.ADD_PENDING))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> domainRecordService.createRecord(userDomain, null, "1.2.3.4"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> domainRecordService.getRecord(userDomain, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> domainRecordService.getRecord(user, fullDomain, null))
                .isInstanceOf(IllegalArgumentException.class);

        verify(domainRecordRepository, never()).save(any());
        verify(domainRecordRepository, never()).findByUserDomainAndRecordType(any(), any());
        verify(domainRecordRepository, never()).findByUserAndLabelAndZoneAndRecordType(any(), any(), any(), any());
    }

    @Test
    @DisplayName("getRecordDTOs: label과 zone의 레코드들을 SubDomainDto 목록으로 변환하여 반환한다")
    void getRecordDTOs_ReturnsDtoList() {
        // given
        List<DomainRecord> list = List.of(
                DomainRecord.builder().id(1L).recordType(RecordType.A).content("1.2.3.4").build(),
                DomainRecord.builder().id(2L).recordType(RecordType.CNAME).content("target.com.").build()
        );
        given(domainRecordRepository.findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("myhost", "nulldns.top", Status.DELETE_PENDING))
                .willReturn(list);

        // when
        List<SubDomainDto> dtos = domainRecordService.getRecordDTOs(FullDomain.of("myhost", "nulldns.top"));

        // then
        verify(domainRecordRepository).findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot("myhost", "nulldns.top", Status.DELETE_PENDING);
        assertThat(dtos).hasSize(2);
        assertThat(dtos.get(0).fullDomain()).isEqualTo("myhost.nulldns.top");
        assertThat(dtos.get(0).type()).isEqualTo(RecordType.A);
        assertThat(dtos.get(0).content()).isEqualTo("1.2.3.4");
        assertThat(dtos.get(1).fullDomain()).isEqualTo("myhost.nulldns.top");
        assertThat(dtos.get(1).type()).isEqualTo(RecordType.CNAME);
        assertThat(dtos.get(1).content()).isEqualTo("target.com.");
    }

    @Test
    @DisplayName("getRecordTypeStats: 각 레코드 타입별 개수 통계를 반환한다")
    void getRecordTypeStats_ReturnsStats() {
        // given
        List<Object[]> stats = List.of(
                new Object[]{RecordType.A, 10L},
                new Object[]{RecordType.TXT, 5L}
        );
        given(domainRecordRepository.countByRecordType()).willReturn(stats);

        // when
        List<Object[]> result = domainRecordService.getRecordTypeStats();

        // then
        assertThat(result).hasSize(2);
        assertThat(result.get(0)[0]).isEqualTo(RecordType.A);
        assertThat(result.get(0)[1]).isEqualTo(10L);
        verify(domainRecordRepository).countByRecordType();
    }

    @Test
    @DisplayName("BUG-S1-02: deleteRecord 시 초기화된 부모 UserDomain 컬렉션에서도 레코드를 제거한다")
    void deleteRecord_DetachesFromInitializedParent() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).label("sub").zone("nulldns.top").build();
        DomainRecord record = DomainRecord.builder().id(10L).recordType(RecordType.A).content("1.2.3.4").build();
        userDomain.addRecord(record);

        // when
        domainRecordService.deleteRecord(record);

        // then
        assertThat(userDomain.getRecords()).isEmpty();
        verify(domainRecordRepository).delete(record);
    }

    @Test
    @DisplayName("BUG-S1-02: deleteRecords 시 초기화된 부모 컬렉션에서 제거하고 빈 리스트는 건너뛴다")
    void deleteRecords_DetachesFromInitializedParentAndSkipsEmpty() {
        // given
        UserDomain userDomain = UserDomain.builder().id(1L).label("sub").zone("nulldns.top").build();
        DomainRecord r1 = DomainRecord.builder().id(10L).recordType(RecordType.A).content("1.2.3.4").build();
        DomainRecord r2 = DomainRecord.builder().id(11L).recordType(RecordType.TXT).content("\"ok\"").build();
        userDomain.addRecord(r1);
        userDomain.addRecord(r2);

        // when
        domainRecordService.deleteRecords(List.of());
        verify(domainRecordRepository, never()).deleteAll(anyList());

        domainRecordService.deleteRecords(List.of(r1, r2));

        // then
        assertThat(userDomain.getRecords()).isEmpty();
        verify(domainRecordRepository).deleteAll(List.of(r1, r2));
    }
}
