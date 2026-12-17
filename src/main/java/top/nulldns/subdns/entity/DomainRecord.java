package top.nulldns.subdns.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.base.BaseUpdatedDateEntity;

import java.util.Objects;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(
        name = "domain_record",
        uniqueConstraints = {
            @UniqueConstraint(
                    name = "uk_domain_record_unique",
                    columnNames = {"domain_id", "record_type"}
            )
        }
)
public class DomainRecord extends BaseUpdatedDateEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "domain_id", referencedColumnName = "id", nullable = false)
    private UserDomain userDomain;

    @Enumerated(EnumType.STRING)
    @Column(name = "record_type", nullable = false, length = 15)
    private RecordType recordType;

    @Column(name = "content", nullable = false)
    private String content;

    @Column(name = "ttl", nullable = false)
    @Builder.Default
    private Integer ttl = 3600;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 15)
    private Status status;

    public void updateContent(String content) {
        this.content = content;
    }

    public void updateTtl(Integer ttl) {
        this.ttl = ttl;
    }

    public void changeStatus(Status status) {
        this.status = status;
    }

    public void changeToActive() {
        this.status = Status.ACTIVE;
    }

    public void changeToUpdatePending() {
        this.status = Status.UPDATE_PENDING;
    }

    public void changeToDeletePending() {
        this.status = Status.DELETE_PENDING;
    }

    public void changeToAddPending() {
        this.status = Status.ADD_PENDING;
    }

    public void assignUserDomain(UserDomain userDomain) {
        this.userDomain = userDomain;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        DomainRecord that = (DomainRecord) o;
        return this.getId() != null && Objects.equals(this.getId(), that.getId());
    }

    @Override
    public int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
