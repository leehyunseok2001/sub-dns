package top.nulldns.subdns.common.vo;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.infra.LockService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DomainVoTest {

    @Nested
    @DisplayName("DomainLabel")
    class DomainLabelTest {

        @Test
        @DisplayName("정상 입력(단일·다단계·와일드카드·하이픈 시작/끝·언더스코어)을 trim 및 소문자 정규화한다")
        void validLabels_Normalized() {
            assertThat(DomainLabel.of("myhost").value()).isEqualTo("myhost");
            assertThat(DomainLabel.of("  My-Host_01  ").value()).isEqualTo("my-host_01");
            assertThat(DomainLabel.of("a").value()).isEqualTo("a");
            assertThat(DomainLabel.of("a".repeat(63)).value()).hasSize(63);
            assertThat(DomainLabel.of("_acme-challenge").value()).isEqualTo("_acme-challenge");
            assertThat(DomainLabel.of("-start").value()).isEqualTo("-start");
            assertThat(DomainLabel.of("end-").value()).isEqualTo("end-");
            assertThat(DomainLabel.of("sub.domain").value()).isEqualTo("sub.domain");
            assertThat(DomainLabel.of("  _DMARC.Mail  ").value()).isEqualTo("_dmarc.mail");
            assertThat(DomainLabel.of("*").value()).isEqualTo("*");
            assertThat(DomainLabel.of("*.Sub.Host").value()).isEqualTo("*.sub.host");
            assertThat(DomainLabel.of("  MyHost ").toString()).isEqualTo("myhost");
        }

        @Test
        @DisplayName("동일 정규화 값이면 동등하다")
        void equality_Normalized() {
            assertThat(DomainLabel.of("Sub")).isEqualTo(DomainLabel.of(" sub "));
            assertThat(DomainLabel.of("Sub").hashCode()).isEqualTo(DomainLabel.of(" sub ").hashCode());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {
                "   ", ".", "..", ".sub", "sub.", "a..b",
                "a.*", "*a", "a*", "a*b", "**",
                "my host", "my@host", "한글", "bad!@#", "a/b"
        })
        @DisplayName("null, 공백, 선행/후행/연속 점, 잘못된 와일드카드, 특수문자 포함 라벨은 예외가 발생한다")
        void invalidLabels_ThrowIllegalArgumentException(String input) {
            assertThatThrownBy(() -> DomainLabel.of(input))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("64자 이상 라벨은 예외가 발생한다")
        void tooLongLabel_ThrowsIllegalArgumentException() {
            String sixtyFour = "a".repeat(64);
            assertThatThrownBy(() -> DomainLabel.of(sixtyFour))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("DomainZone")
    class DomainZoneTest {

        @Test
        @DisplayName("정상 존(다단계·단일 라벨·하이픈 시작/끝·언더스코어·Punycode)을 정규화하고 toFqdn과 toString을 제공한다")
        void validZones_Normalized() {
            DomainZone simple = DomainZone.of("nulldns.top");
            assertThat(simple.value()).isEqualTo("nulldns.top");
            assertThat(simple.toFqdn()).isEqualTo("nulldns.top.");
            assertThat(simple.toString()).isEqualTo("nulldns.top");

            assertThat(DomainZone.of("  NullDNS.Top.. ").value()).isEqualTo("nulldns.top");
            assertThat(DomainZone.of("sub.nulldns.top.").value()).isEqualTo("sub.nulldns.top");
            assertThat(DomainZone.of("xn--bcher-kva.example").value()).isEqualTo("xn--bcher-kva.example");
            assertThat(DomainZone.of("localhost").value()).isEqualTo("localhost");
            assertThat(DomainZone.of("localhost.").toFqdn()).isEqualTo("localhost.");
            assertThat(DomainZone.of("-null.top").value()).isEqualTo("-null.top");
            assertThat(DomainZone.of("null-.top").value()).isEqualTo("null-.top");
            assertThat(DomainZone.of("null.-top").value()).isEqualTo("null.-top");
            assertThat(DomainZone.of("null.top-").value()).isEqualTo("null.top-");
            assertThat(DomainZone.of("_sub.nulldns.top").value()).isEqualTo("_sub.nulldns.top");
        }

        @Test
        @DisplayName("동일 정규화 존이면 동등하다")
        void equality_Normalized() {
            assertThat(DomainZone.of("NullDNS.Top.")).isEqualTo(DomainZone.of("nulldns.top"));
            assertThat(DomainZone.of("NullDNS.Top.").hashCode()).isEqualTo(DomainZone.of("nulldns.top").hashCode());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {
                "   ", "...", ".nulldns.top", "null..top", "*.nulldns.top",
                "null dns.top", "null@dns.top", "한글.top", "null/top"
        })
        @DisplayName("프로토콜/URL 불가 존 형식은 예외가 발생한다")
        void invalidZones_ThrowIllegalArgumentException(String input) {
            assertThatThrownBy(() -> DomainZone.of(input))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("단일 세그먼트가 64자 이상인 존은 예외가 발생한다")
        void tooLongZoneSegment_ThrowsIllegalArgumentException() {
            String badSegment = "a".repeat(64) + ".top";
            assertThatThrownBy(() -> DomainZone.of(badSegment))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("254자 이상 존은 예외가 발생한다")
        void tooLongZone_ThrowsIllegalArgumentException() {
            String longZone = "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(62);
            assertThat(longZone).hasSize(254);
            assertThatThrownBy(() -> DomainZone.of(longZone))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("FullDomain")
    class FullDomainTest {

        @Test
        @DisplayName("label과 zone을 정규화하여 조합하고 value/toFqdn/labelValue/zoneValue/toString을 제공한다")
        void validFullDomain_Normalized() {
            FullDomain fullDomain = FullDomain.of("  Sub ", " NullDNS.Top. ");

            assertThat(fullDomain.value()).isEqualTo("sub.nulldns.top");
            assertThat(fullDomain.toFqdn()).isEqualTo("sub.nulldns.top.");
            assertThat(fullDomain.labelValue()).isEqualTo("sub");
            assertThat(fullDomain.zoneValue()).isEqualTo("nulldns.top");
            assertThat(fullDomain.toString()).isEqualTo("sub.nulldns.top");
            assertThat(FullDomain.of(DomainLabel.of("sub"), DomainZone.of("nulldns.top"))).isEqualTo(fullDomain);
        }

        @Test
        @DisplayName("label 또는 zone이 null이면 예외가 발생한다")
        void nullComponents_ThrowIllegalArgumentException() {
            DomainLabel label = DomainLabel.of("sub");
            DomainZone zone = DomainZone.of("nulldns.top");

            assertThatThrownBy(() -> FullDomain.of((DomainLabel) null, zone))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> FullDomain.of(label, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("전체 도메인 길이가 253자이면 허용되고 254자이면 예외가 발생한다")
        void totalLengthBoundary_253Allowed_254Throws() {
            String label63 = "a".repeat(63);
            String zone189 = "b".repeat(62) + "." + "c".repeat(62) + "." + "d".repeat(63);
            assertThat(zone189).hasSize(189);
            assertThat(label63.length() + 1 + zone189.length()).isEqualTo(253);

            FullDomain ok = FullDomain.of(label63, zone189);
            assertThat(ok.value()).hasSize(253);

            String zone190 = "b".repeat(63) + "." + "c".repeat(62) + "." + "d".repeat(63);
            assertThat(zone190).hasSize(190);
            assertThat(label63.length() + 1 + zone190.length()).isEqualTo(254);

            assertThatThrownBy(() -> FullDomain.of(label63, zone190))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("UserDomain VO 변환 및 LockService.domainLockKey")
    class IntegrationHelpersTest {

        @Test
        @DisplayName("UserDomain은 대소문자·공백이 섞여 있어도 정규화된 VO로 변환한다")
        void userDomain_ToVoMethods_ReturnNormalizedVo() {
            UserDomain entity = UserDomain.builder()
                    .label("  MyHost ")
                    .zone(" NullDNS.Top. ")
                    .build();

            assertThat(entity.toDomainLabel()).isEqualTo(DomainLabel.of("myhost"));
            assertThat(entity.toDomainZone()).isEqualTo(DomainZone.of("nulldns.top"));
            assertThat(entity.toFullDomain()).isEqualTo(FullDomain.of("myhost", "nulldns.top"));
        }

        @Test
        @DisplayName("LockService.domainLockKey는 pdns:{fullDomain}을 반환하고 null이면 예외를 던진다")
        void lockService_DomainLockKey_FormatsAndValidatesNull() {
            FullDomain domain = FullDomain.of("Sub", "NullDNS.Top");
            assertThat(LockService.domainLockKey(domain)).isEqualTo("pdns:sub.nulldns.top");

            assertThatThrownBy(() -> LockService.domainLockKey(null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("RecordType")
    class RecordTypeTest {

        @Test
        @DisplayName("지원 타입(A, AAAA, CNAME, TXT)을 대소문자·공백 정규화하여 반환한다")
        void validRecordTypes_Normalized() {
            assertThat(RecordType.of("A")).isEqualTo(RecordType.A);
            assertThat(RecordType.of(" a ")).isEqualTo(RecordType.A);
            assertThat(RecordType.of("aaaa")).isEqualTo(RecordType.AAAA);
            assertThat(RecordType.of("  Cname ")).isEqualTo(RecordType.CNAME);
            assertThat(RecordType.of(" Txt ")).isEqualTo(RecordType.TXT);

            assertThat(RecordType.A.value()).isEqualTo("A");
            assertThat(RecordType.AAAA.value()).isEqualTo("AAAA");
            assertThat(RecordType.CNAME.value()).isEqualTo("CNAME");
            assertThat(RecordType.TXT.value()).isEqualTo("TXT");
            assertThat(RecordType.CNAME.toString()).isEqualTo("CNAME");

            assertThat(RecordType.CNAME.isCname()).isTrue();
            assertThat(RecordType.A.isCname()).isFalse();
            assertThat(RecordType.AAAA.isCname()).isFalse();
            assertThat(RecordType.TXT.isCname()).isFalse();

            assertThat(RecordType.A.description()).isEqualTo("IPv4 주소");
            assertThat(RecordType.AAAA.description()).isEqualTo("IPv6 주소");
            assertThat(RecordType.CNAME.description()).isEqualTo("별칭");
            assertThat(RecordType.TXT.description()).isEqualTo("텍스트");
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "MX", "NS", "A B", "INVALID"})
        @DisplayName("null, 공백, 미지원 레코드 타입은 of()에서 IllegalArgumentException이 발생한다")
        void invalidRecordTypes_ThrowIllegalArgumentException(String input) {
            assertThatThrownBy(() -> RecordType.of(input))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
