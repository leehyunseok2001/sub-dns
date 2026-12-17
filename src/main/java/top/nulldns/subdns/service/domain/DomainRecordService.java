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

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Slf4j
public class DomainRecordService {

    private final DomainRecordRepository domainRecordRepository;

    public DomainRecord createRecord(UserDomain userDomain, RecordType recordType, String content, Integer ttl, Status status) {
        if (recordType == null) {
            throw new IllegalArgumentException("레코드 타입은 필수입니다.");
        }
        DomainRecord record = DomainRecord.builder()
                .userDomain(userDomain)
                .recordType(recordType)
                .content(content)
                .ttl(ttl != null ? ttl : 3600)
                .status(status)
                .build();
        DomainRecord saved = domainRecordRepository.save(record);
        if (Hibernate.isInitialized(userDomain) && Hibernate.isInitialized(userDomain.getRecords())) {
            userDomain.addRecord(saved);
        }
        return saved;
    }

    public DomainRecord createRecord(UserDomain userDomain, RecordType recordType, String content) {
        return createRecord(userDomain, recordType, content, 3600, Status.ADD_PENDING);
    }

    public void updateContent(DomainRecord record, String content) {
        record.updateContent(content);
        domainRecordRepository.save(record);
    }

    public void updateContentAndSetPending(DomainRecord record, String content) {
        record.changeToUpdatePending();
        record.updateContent(content);
        domainRecordRepository.save(record);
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

    public void setStatusActive(DomainRecord record) {
        record.changeToActive();
        domainRecordRepository.save(record);
    }

    public void setStatusActive(List<DomainRecord> records) {
        for (DomainRecord record : records) {
            record.changeToActive();
        }
        domainRecordRepository.saveAll(records);
    }

    public void setDeletePending(List<DomainRecord> records) {
        for (DomainRecord record : records) {
            record.changeToDeletePending();
        }
        domainRecordRepository.saveAll(records);
    }

    public void deleteRecord(DomainRecord record) {
        detachFromInitializedParent(record);
        domainRecordRepository.delete(record);
    }

    public void deleteRecords(List<DomainRecord> records) {
        if (records.isEmpty()) {
            return;
        }
        for (DomainRecord record : records) {
            detachFromInitializedParent(record);
        }
        domainRecordRepository.deleteAll(records);
    }

    private void detachFromInitializedParent(DomainRecord record) {
        UserDomain parent = record.getUserDomain();
        if (parent != null && Hibernate.isInitialized(parent) && Hibernate.isInitialized(parent.getRecords())) {
            parent.removeRecord(record);
        }
    }

    public Optional<DomainRecord> getRecord(UserDomain userDomain, RecordType recordType) {
        if (recordType == null) {
            throw new IllegalArgumentException("레코드 타입은 필수입니다.");
        }
        return domainRecordRepository.findByUserDomainAndRecordType(userDomain, recordType);
    }

    public Optional<DomainRecord> getRecord(User user, FullDomain fullDomain, RecordType recordType) {
        if (recordType == null) {
            throw new IllegalArgumentException("레코드 타입은 필수입니다.");
        }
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

    public Set<RecordType> getRecordTypes(FullDomain fullDomain) {
        List<DomainRecord> records = domainRecordRepository
                .findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(
                        fullDomain.labelValue(), fullDomain.zoneValue(), Status.DELETE_PENDING
                );
        Set<RecordType> types = EnumSet.noneOf(RecordType.class);
        for (DomainRecord record : records) {
            if (record.getRecordType() != null) {
                types.add(record.getRecordType());
            }
        }
        return types;
    }

    public List<SubDomainDto> getRecordDTOs(FullDomain fullDomain) {
        List<DomainRecord> records = domainRecordRepository
                .findByUserDomain_LabelAndUserDomain_ZoneAndStatusNot(
                        fullDomain.labelValue(), fullDomain.zoneValue(), Status.DELETE_PENDING
                );
        String fullDomainValue = fullDomain.value();
        return records.stream()
                .map(r -> new SubDomainDto(fullDomainValue, r.getRecordType(), r.getContent()))
                .toList();
    }

    public List<Object[]> getRecordTypeStats() {
        return domainRecordRepository.countByRecordType();
    }
}
