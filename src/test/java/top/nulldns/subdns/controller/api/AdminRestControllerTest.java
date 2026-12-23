package top.nulldns.subdns.controller.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.service.facade.AdminService;

import java.util.NoSuchElementException;
import java.util.Set;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminRestControllerTest {

    private MockMvc mockMvc;

    @Mock
    private AdminService adminService;

    @InjectMocks
    private AdminRestController adminRestController;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(adminRestController).build();
    }

    @Test
    @DisplayName("getZones: 프론트엔드 계약대로 [{name: ...}] JSON을 반환한다")
    void getZones_ReturnsZoneNameJson() throws Exception {
        given(adminService.getZones()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));

        mockMvc.perform(get("/admin/zones"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 정상 존 입력 시 정규화된 DomainZone으로 서비스 호출 후 200 반환")
    void addZone_ValidZone_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", " NullDNS.Top. "))
                .andExpect(status().isOk());

        verify(adminService).addZone(DomainZone.of("nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 단일 라벨·하이픈 시작/끝·언더스코어 존도 200으로 허용한다")
    void addZone_ProtocolAllowedAdminZones_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", "localhost"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/admin/zones").param("zone", "-test.top"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/admin/zones").param("zone", "_sub.nulldns.top"))
                .andExpect(status().isOk());

        verify(adminService).addZone(DomainZone.of("localhost"));
        verify(adminService).addZone(DomainZone.of("-test.top"));
        verify(adminService).addZone(DomainZone.of("_sub.nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 유효하지 않은 존이면 400과 message JSON 반환")
    void addZone_InvalidZone_ReturnsBadRequestWithMessage() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", "bad@zone"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("addZone: 서비스가 메시지 없는 IllegalArgumentException을 던져도 400과 기본 message 반환")
    void addZone_NullMessageIllegalArgument_ReturnsBadRequestWithFallbackMessage() throws Exception {
        willThrow(new IllegalArgumentException()).given(adminService).addZone(DomainZone.of("nulldns.top"));

        mockMvc.perform(post("/admin/zones").param("zone", "nulldns.top"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("유효하지 않은 요청입니다."));
    }

    @Test
    @DisplayName("deleteZone: 정상 존과 DELETE 코드 시 200 반환")
    void deleteZone_ValidZoneAndCode_ReturnsOk() throws Exception {
        given(adminService.deleteEndsWithZone(DomainZone.of("nulldns.top"))).willReturn(true);

        mockMvc.perform(post("/admin/deleteZone/NullDNS.Top./DELETE"))
                .andExpect(status().isOk());

        verify(adminService).deleteEndsWithZone(DomainZone.of("nulldns.top"));
    }

    @Test
    @DisplayName("deleteZone: 확인 코드가 DELETE가 아니면 400 반환")
    void deleteZone_InvalidCode_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/admin/deleteZone/nulldns.top/WRONG"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("deleteZone: 유효하지 않은 존이면 500이 아닌 400과 message JSON 반환")
    void deleteZone_InvalidZone_ReturnsBadRequestWithMessage() throws Exception {
        mockMvc.perform(post("/admin/deleteZone/bad@zone/DELETE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("updateMaxDomains: /admin/users/{userId}/maxDomains 정상 호출 시 200 반환")
    void updateMaxDomains_Valid_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/users/1/maxDomains").param("maxDomains", "15"))
                .andExpect(status().isOk());

        verify(adminService).updateUserMaxDomains(1L, 15);
    }

    @Test
    @DisplayName("updateExpiry: 잘못된 날짜 형식이면 400과 message JSON 반환")
    void updateExpiry_InvalidDate_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/admin/domains/10/expiry").param("expiryDate", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("날짜 형식이 올바르지 않습니다 (YYYY-MM-DD)."));

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("예외 매핑: NoSuchElementException은 404, IllegalStateException·ConcurrencyFailureException은 409로 반환")
    void exceptionHandlers_Map404And409() throws Exception {
        willThrow(new NoSuchElementException("존재하지 않는 도메인입니다."))
                .given(adminService).transferDomainOwnership(999L, 2L);
        willThrow(new IllegalStateException("관리자 계정은 정지할 수 없습니다."))
                .given(adminService).setUserBanned(1L, true);
        willThrow(new ConcurrencyFailureException("해당 LOCK은 이미 작업중 ..."))
                .given(adminService).deleteDomainForce(10L);

        mockMvc.perform(post("/admin/domains/999/transfer").param("newUserId", "2"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("존재하지 않는 도메인입니다."));

        mockMvc.perform(post("/admin/users/1/ban").param("banned", "true"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("관리자 계정은 정지할 수 없습니다."));

        mockMvc.perform(delete("/admin/domains/10"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("해당 LOCK은 이미 작업중 ..."));
    }
}
