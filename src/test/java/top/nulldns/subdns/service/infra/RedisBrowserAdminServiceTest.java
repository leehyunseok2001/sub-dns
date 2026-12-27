package top.nulldns.subdns.service.infra;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisHashCommands;
import org.springframework.data.redis.connection.RedisKeyCommands;
import org.springframework.data.redis.connection.RedisListCommands;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.connection.RedisSetCommands;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.connection.RedisZSetCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.types.Expiration;
import top.nulldns.subdns.dto.AdminSystemDto;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisBrowserAdminServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ObjectProvider<MaintenanceModeService> maintenanceModeServiceProvider;

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Mock
    private RedisConnection redisConnection;

    @Mock
    private RedisKeyCommands keyCommands;

    @Mock
    private RedisStringCommands stringCommands;

    @Mock
    private RedisHashCommands hashCommands;

    @Mock
    private RedisSetCommands setCommands;

    @Mock
    private RedisListCommands listCommands;

    @Mock
    private RedisZSetCommands zSetCommands;

    @Mock
    private RedisServerCommands serverCommands;

    private RedisBrowserAdminService service;

    @BeforeEach
    void setUp() {
        service = new RedisBrowserAdminService(stringRedisTemplate, maintenanceModeServiceProvider);
        lenient().when(maintenanceModeServiceProvider.getIfAvailable()).thenReturn(maintenanceModeService);
        lenient().when(redisConnection.keyCommands()).thenReturn(keyCommands);
        lenient().when(redisConnection.stringCommands()).thenReturn(stringCommands);
        lenient().when(redisConnection.hashCommands()).thenReturn(hashCommands);
        lenient().when(redisConnection.setCommands()).thenReturn(setCommands);
        lenient().when(redisConnection.listCommands()).thenReturn(listCommands);
        lenient().when(redisConnection.zSetCommands()).thenReturn(zSetCommands);
        lenient().when(redisConnection.serverCommands()).thenReturn(serverCommands);
        lenient().when(stringRedisTemplate.execute(any(RedisCallback.class))).thenAnswer(inv -> {
            RedisCallback<?> cb = inv.getArgument(0);
            return cb.doInRedis(redisConnection);
        });
    }

    @Test
    @DisplayName("getSummary: DBSIZE, INFO memory, CONFIG GET을 조합하고 CONFIG 제한 시 안전 폴백한다")
    void getSummary_CombinesMetricsAndFallsBackOnConfigError() {
        when(serverCommands.dbSize()).thenReturn(42L);
        Properties mem = new Properties();
        mem.setProperty("used_memory", "1048576");
        mem.setProperty("used_memory_human", "1.00M");
        mem.setProperty("maxmemory", "10485760");
        mem.setProperty("maxmemory_human", "10.00M");
        mem.setProperty("maxmemory_policy", "noeviction");
        when(serverCommands.info("memory")).thenReturn(mem);
        when(serverCommands.getConfig("save")).thenThrow(new RuntimeException("ERR unknown command CONFIG"));
        when(serverCommands.getConfig("appendonly")).thenThrow(new RuntimeException("ERR unknown command CONFIG"));

        AdminSystemDto.RedisSummaryResponse summary = service.getSummary();

        assertThat(summary.getDbSize()).isEqualTo(42L);
        assertThat(summary.getUsedMemoryBytes()).isEqualTo(1048576L);
        assertThat(summary.getUsedMemoryHuman()).isEqualTo("1.00M");
        assertThat(summary.getMaxMemoryBytes()).isEqualTo(10485760L);
        assertThat(summary.getUsedRatioPercent()).isEqualTo(10.0);
        assertThat(summary.getMaxMemoryPolicy()).isEqualTo("noeviction");
        assertThat(summary.getRdbSave()).isEqualTo("확인 불가");
        assertThat(summary.getAofEnabled()).isEqualTo("확인 불가");
    }

    @Test
    @DisplayName("scanKeys: Lettuce 네이티브 RedisKeyAsyncCommands로 stateless 커서 SCAN을 수행하고 빈 페이지 시 루프 수집한다")
    @SuppressWarnings("unchecked")
    void scanKeys_UsesLettuceNativeAsyncScanAndHandlesEmptyRound() throws Exception {
        RedisClusterAsyncCommands<byte[], byte[]> nativeAsync = mock(RedisClusterAsyncCommands.class);
        when(redisConnection.getNativeConnection()).thenReturn(nativeAsync);

        KeyScanCursor<byte[]> round1 = new KeyScanCursor<>();
        round1.setCursor("12");
        round1.setFinished(false);

        KeyScanCursor<byte[]> round2 = new KeyScanCursor<>();
        round2.setCursor("0");
        round2.setFinished(true);
        round2.getKeys().add("system:maintenance".getBytes(StandardCharsets.UTF_8));
        round2.getKeys().add("spring:session:sessions:abc".getBytes(StandardCharsets.UTF_8));

        RedisFuture<KeyScanCursor<byte[]>> f1 = mock(RedisFuture.class);
        RedisFuture<KeyScanCursor<byte[]>> f2 = mock(RedisFuture.class);
        when(f1.get(anyLong(), any(TimeUnit.class))).thenReturn(round1);
        when(f2.get(anyLong(), any(TimeUnit.class))).thenReturn(round2);
        when(nativeAsync.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(f1, f2);

        when(keyCommands.type("system:maintenance".getBytes(StandardCharsets.UTF_8))).thenReturn(DataType.HASH);
        when(keyCommands.ttl("system:maintenance".getBytes(StandardCharsets.UTF_8))).thenReturn(-1L);
        when(hashCommands.hLen("system:maintenance".getBytes(StandardCharsets.UTF_8))).thenReturn(3L);

        when(keyCommands.type("spring:session:sessions:abc".getBytes(StandardCharsets.UTF_8))).thenReturn(DataType.HASH);
        when(keyCommands.ttl("spring:session:sessions:abc".getBytes(StandardCharsets.UTF_8))).thenReturn(1800L);
        when(hashCommands.hLen("spring:session:sessions:abc".getBytes(StandardCharsets.UTF_8))).thenReturn(5L);

        AdminSystemDto.RedisScanResponse resp = service.scanKeys("*", "0", 50);

        assertThat(resp.getNextCursor()).isEqualTo("0");
        assertThat(resp.isFinished()).isTrue();
        assertThat(resp.getItems()).hasSize(2);
        assertThat(resp.getItems().get(0).isProtectedKey()).isTrue();
        assertThat(resp.getItems().get(0).isReadOnly()).isFalse();
        assertThat(resp.getItems().get(1).isProtectedKey()).isTrue();
        assertThat(resp.getItems().get(1).isReadOnly()).isTrue();
        assertThat(resp.getItems().get(1).getPreview()).contains("바이너리");
    }

    @Test
    @DisplayName("getKeyDetail: spring:session:sessions:*의 Java 직렬화 바이너리를 역직렬화 없이 안전하게 표시하고 MEMORY USAGE를 조회한다")
    @SuppressWarnings("unchecked")
    void getKeyDetail_SessionHashFormatsJavaBinarySafely() throws Exception {
        byte[] keyBytes = "spring:session:sessions:abc".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(keyBytes)).thenReturn(DataType.HASH);
        when(keyCommands.ttl(keyBytes)).thenReturn(1200L);

        RedisClusterAsyncCommands<byte[], byte[]> nativeAsync = mock(RedisClusterAsyncCommands.class);
        RedisFuture<Long> memFuture = mock(RedisFuture.class);
        when(memFuture.get(anyLong(), any(TimeUnit.class))).thenReturn(512L);
        when(nativeAsync.memoryUsage(keyBytes)).thenReturn(memFuture);
        when(redisConnection.getNativeConnection()).thenReturn(nativeAsync);

        Map<byte[], byte[]> rawHash = new LinkedHashMap<>();
        rawHash.put("sessionAttr:userId".getBytes(StandardCharsets.UTF_8),
                new byte[]{(byte) 0xAC, (byte) 0xED, 0x00, 0x05, 0x73, 0x72});
        when(hashCommands.hGetAll(keyBytes)).thenReturn(rawHash);

        AdminSystemDto.RedisKeyDetailResponse detail = service.getKeyDetail("spring:session:sessions:abc");

        assertThat(detail.getType()).isEqualTo("HASH");
        assertThat(detail.getMemoryBytes()).isEqualTo(512L);
        assertThat(detail.isReadOnly()).isTrue();
        assertThat(detail.isProtectedKey()).isTrue();
        assertThat(detail.getHashEntries()).hasSize(1);
        assertThat(detail.getHashEntries().get(0).isBinary()).isTrue();
        assertThat(detail.getHashEntries().get(0).getValue()).isEqualTo("[Java 직렬화 바이너리 · 6 B]");
    }

    @Test
    @DisplayName("getKeyDetail: 존재하지 않는 키는 NoSuchElementException을 던진다")
    void getKeyDetail_MissingKey_ThrowsNoSuchElement() {
        byte[] keyBytes = "missing:key".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(keyBytes)).thenReturn(DataType.NONE);

        assertThatThrownBy(() -> service.getKeyDetail("missing:key"))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    @DisplayName("updateString: Expiration.keepTtl() + SetOption.UPSERT로 기존 TTL을 유지하며 저장한다")
    void updateString_UsesKeepTtl() {
        byte[] keyBytes = "app:greeting".getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = "hello".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(keyBytes)).thenReturn(DataType.STRING);

        service.updateString("app:greeting", "hello");

        verify(stringCommands).set(eq(keyBytes), eq(valBytes), eq(Expiration.keepTtl()), eq(RedisStringCommands.SetOption.UPSERT));
    }

    @Test
    @DisplayName("보호 규칙: spring:session:* 값 수정/이름 변경은 차단되지만 TTL 변경과 삭제(UNLINK)는 허용된다")
    void protection_SessionKeyBlocksWriteAndRenameButAllowsTtlAndDelete() {
        String sessionKey = "spring:session:sessions:abc";
        byte[] keyBytes = sessionKey.getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.putHashField(sessionKey, "f", "v"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.renameKey(sessionKey, "other:key"))
                .isInstanceOf(IllegalStateException.class);

        when(keyCommands.exists(keyBytes)).thenReturn(true);
        service.updateTtl(sessionKey, 600L);
        verify(keyCommands).expire(keyBytes, 600L);

        when(keyCommands.unlink(keyBytes)).thenReturn(1L);
        AdminSystemDto.DeleteKeyResponse del = service.deleteKey(sessionKey);
        assertThat(del.isDeleted()).isTrue();
    }

    @Test
    @DisplayName("보호 규칙: lock:*/system:*/status:*는 RENAMENX를 차단하고, system:maintenance 수정 시 refreshMaintenance(true)를 호출한다")
    void protection_SystemKeyBlocksRenameAndRefreshesMaintenance() {
        assertThatThrownBy(() -> service.renameKey("lock:pdns:a.nulldns.top", "other:key"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.renameKey("system:maintenance", "other:key"))
                .isInstanceOf(IllegalStateException.class);

        byte[] maintBytes = "system:maintenance".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(maintBytes)).thenReturn(DataType.HASH);
        service.putHashField("system:maintenance", "enabled", "true");

        verify(hashCommands).hSet(maintBytes, "enabled".getBytes(StandardCharsets.UTF_8), "true".getBytes(StandardCharsets.UTF_8));
        verify(maintenanceModeService).refreshMaintenance(true);
    }

    @Test
    @DisplayName("updateTtl: -1이면 PERSIST, >=1이면 EXPIRE, 0 이하면 IllegalArgumentException")
    void updateTtl_ValidatesAndCallsPersistOrExpire() {
        byte[] keyBytes = "app:k".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.exists(keyBytes)).thenReturn(true);

        service.updateTtl("app:k", -1L);
        verify(keyCommands).persist(keyBytes);

        service.updateTtl("app:k", 120L);
        verify(keyCommands).expire(keyBytes, 120L);

        assertThatThrownBy(() -> service.updateTtl("app:k", 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateTtl("app:k", -2L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("deleteHashField: 마지막 필드 삭제 후 키가 사라지면 keyDeleted=true를 반환한다")
    void deleteHashField_ReturnsKeyDeletedWhenKeyVanishes() {
        byte[] keyBytes = "app:h".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(keyBytes)).thenReturn(DataType.HASH);
        when(keyCommands.exists(keyBytes)).thenReturn(false);

        AdminSystemDto.KeyDeletedResponse resp = service.deleteHashField("app:h", "onlyField");

        assertThat(resp.isKeyDeleted()).isTrue();
        verify(maintenanceModeService, never()).refreshMaintenance(true);
    }

    @Test
    @DisplayName("setListItem: 인덱스가 리스트 길이를 벗어나면 IllegalArgumentException을 던진다")
    void setListItem_OutOfBoundsThrowsBadRequest() {
        byte[] keyBytes = "app:list".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(keyBytes)).thenReturn(DataType.LIST);
        when(listCommands.lLen(keyBytes)).thenReturn(2L);

        assertThatThrownBy(() -> service.setListItem("app:list", 2L, "val"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(listCommands, never()).lSet(any(), anyLong(), any());
    }

    @Test
    @DisplayName("바이너리 방어: 바이너리 STRING 상세는 readOnly=true를 반환하고, 바이너리 STRING/LIST 수정은 차단한다")
    void binaryDefense_BlocksOverwriteOnBinaryStringAndList() {
        byte[] binBytes = new byte[]{(byte) 0xAC, (byte) 0xED, 0x00, 0x05};

        byte[] strKey = "app:bin-str".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(strKey)).thenReturn(DataType.STRING);
        when(keyCommands.ttl(strKey)).thenReturn(-1L);
        when(stringCommands.get(strKey)).thenReturn(binBytes);

        AdminSystemDto.RedisKeyDetailResponse detail = service.getKeyDetail("app:bin-str");
        assertThat(detail.isReadOnly()).isTrue();
        assertThat(detail.getStringValue()).contains("바이너리");

        assertThatThrownBy(() -> service.updateString("app:bin-str", "[Java 직렬화 바이너리 · 4 B]"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("바이너리");
        verify(stringCommands, never()).set(any(), any(), any(), any());

        byte[] listKey = "app:bin-list".getBytes(StandardCharsets.UTF_8);
        when(keyCommands.type(listKey)).thenReturn(DataType.LIST);
        when(listCommands.lLen(listKey)).thenReturn(1L);
        when(listCommands.lRange(listKey, 0L, 0L)).thenReturn(List.of(binBytes));

        assertThatThrownBy(() -> service.setListItem("app:bin-list", 0L, "overwrite"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("바이너리");
        verify(listCommands, never()).lSet(any(), anyLong(), any());
    }

    @Test
    @DisplayName("renameKey: 대상 키가 보호 네임스페이스(system:/lock:/status:/spring:session:)로 시작하면 차단한다")
    void renameKey_ProtectedTargetPrefix_ThrowsConflict() {
        assertThatThrownBy(() -> service.renameKey("app:normal", "system:maintenance"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.renameKey("app:normal", "lock:pdns:test"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.renameKey("app:normal", "status:ready"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.renameKey("app:normal", "spring:session:sessions:x"))
                .isInstanceOf(IllegalStateException.class);
    }
}
