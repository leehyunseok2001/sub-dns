package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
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

@Service
@RequiredArgsConstructor
@Slf4j
public class DomainRecordService {

    private final DomainRecordRepository domainRecordRepository;

    /**
     * 레코드 저장 (부모 도메인 컬렉션이 이미 초기화된 경우 양방향 동기화 포함)
     */
    public DomainRecord createRecord(UserDomain userDomain, RecordType recordType, String content, Integer ttl, Status status) {
        DomainRecord record = DomainRecord.builder()
                .userDomain(userDomain)
                .recordType(recordType)
                .content(content)
                .ttl(ttl)
                .status(status)
                .build();
        DomainRecord saved = domainRecordRepository.save(record);
        if (Hibernate.isInitialized(userDomain) && Hibernate.isInitialized(userDomain.getRecords())) {
            userDomain.addRecord(saved);
        }
        return saved;
    }

    public void updateStatus(DomainRecord record, Status status) {
        record.changeStatus(status);
        domainRecordRepository.save(record);
    }

    public void updateContentAndStatus(DomainRecord record, String content, Status status) {
        record.updateContent(content);
        record.changeStatus(status);
        domainRecordRepository.save(record);
    }

    /**
     * 레코드 ID 단건 조회 (관리자 TTL 수정용)
     */
    public Optional<DomainRecord> getRecordById(Long recordId) {
        return domainRecordRepository.findById(recordId);
    }

    /**
     * 레코드 TTL 변경 후 DB 저장
     */
    public void updateTtl(DomainRecord record, int ttl) {
        record.updateTtl(ttl);
        domainRecordRepository.save(record);
    }

    public void setStatusActive(List<DomainRecord> records) {
        for (DomainRecord record : records) {
            record.changeStatus(Status.ACTIVE);
        }
        domainRecordRepository.saveAll(records);
    }

    public void setDeletePending(List<DomainRecord> records) {
        for (DomainRecord record : records) {
            record.changeStatus(Status.DELETE_PENDING);
        }
        domainRecordRepository.saveAll(records);
    }

    /**
     * 레코드 일괄 삭제 (초기화된 부모 도메인 컬렉션에서도 함께 제거)
     */
    public void deleteRecords(List<DomainRecord> records) {
        for (DomainRecord record : records) {
            detachFromInitializedParent(record);
        }
        domainRecordRepository.deleteAll(records);
    }

    // 부모 records 컬렉션이 이미 로드된 경우에만 지연 로딩 안 타게 연관 제거
    private void detachFromInitializedParent(DomainRecord record) {
        UserDomain parent = record.getUserDomain();
        if (parent != null && Hibernate.isInitialized(parent) && Hibernate.isInitialized(parent.getRecords())) {
            parent.removeRecord(record);
        }
    }

    public Optional<DomainRecord> getRecord(UserDomain userDomain, RecordType recordType) {
        return domainRecordRepository.findByUserDomainAndRecordType(userDomain, recordType);
    }

    public Optional<DomainRecord> getRecord(User user, FullDomain fullDomain, RecordType recordType) {
        return domainRecordRepository.findByUserAndLabelAndZoneAndRecordType(
                user, fullDomain.labelValue(), fullDomain.zoneValue(), recordType
        );
    }

    public List<DomainRecord> getRecordsByDomain(UserDomain userDomain) {
        return domainRecordRepository.findByUserDomain(userDomain);
    }

    public List<DomainRecord> getRecordsByDomain(FullDomain fullDomain) {
        return domainRecordRepository.findByUserDomain_LabelAndUserDomain_Zone(
                fullDomain.labelValue(), fullDomain.zoneValue()
        );
    }

    /**
     * 도메인의 유효 레코드 조회 (DELETE_PENDING만 제외)
     */
    public List<DomainRecord> getActiveRecordsByDomain(FullDomain fullDomain) {
        return domainRecordRepository.findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(
                fullDomain.labelValue(), fullDomain.zoneValue(), Status.DELETE_PENDING
        );
    }

    public List<DomainRecord> getRecordsByDomainAndStatus(UserDomain userDomain, Status status) {
        return domainRecordRepository.findByUserDomainAndStatus(userDomain, status);
    }

    public List<DomainRecord> getRecordsByStatus(Status status) {
        return domainRecordRepository.findByStatus(status);
    }

    /**
     * 도메인의 유효 레코드를 DTO 목록으로 조회 (DELETE_PENDING 제외)
     */
    public List<SubDomainDto> getRecordDTOs(FullDomain fullDomain) {
        List<DomainRecord> records = domainRecordRepository
                .findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(
                        fullDomain.labelValue(), fullDomain.zoneValue(), Status.DELETE_PENDING
                );
        String fullDomainValue = fullDomain.value();
        return records.stream()
                .map(r -> new SubDomainDto(fullDomainValue, r.getRecordType(), r.getContent(), r.getTtl(), r.getStatus()))
                .toList();
    }

    /**
     * 레코드 타입별 건수 집계 조회
     * @return {@code List<Object[]>} [RecordType, 건수] 배열 목록
     */
    public List<Object[]> getRecordTypeStats() {
        return domainRecordRepository.countByRecordType();
    }
}
