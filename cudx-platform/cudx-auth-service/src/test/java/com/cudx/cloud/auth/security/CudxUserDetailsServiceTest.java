package com.cudx.cloud.auth.security;

import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * {@link CudxUserDetailsService} 与 {@link CudxUserDetails} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class CudxUserDetailsServiceTest {

    @Mock
    private SystemAuthClient systemAuthClient;

    private CudxUserDetailsService service;

    @BeforeEach
    void setUp() {
        service = new CudxUserDetailsService(systemAuthClient);
    }

    @Test
    void loadUserByUsername_mapsActiveUserAndAuthorities() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        SystemUserAuthDTO dto = new SystemUserAuthDTO(
                userId, "tenant-1", "alice", "爱丽丝", "alice@cudx.io",
                "{bcrypt}hash", "ACTIVE", true, orgId, "ORG_ROOT", "总部",
                "ALL", List.of(orgId), List.of("ADMIN"), List.of("sys:user:list")
        );
        when(systemAuthClient.loadUserByUsername("alice")).thenReturn(R.ok(dto));

        CudxUserDetails details = (CudxUserDetails) service.loadUserByUsername(" alice ");

        assertEquals(userId.toString(), details.getUserId());
        assertEquals("tenant-1", details.getTenantId());
        assertEquals("alice", details.getUsername());
        assertEquals("爱丽丝", details.getNickname());
        assertEquals("{bcrypt}hash", details.getPassword());
        assertTrue(details.isEnabled());
        assertTrue(details.isAdmin());
        assertTrue(details.isAccountNonExpired());
        assertTrue(details.isAccountNonLocked());
        assertTrue(details.isCredentialsNonExpired());
        assertEquals(orgId.toString(), details.getActiveOrgId());
        assertEquals("ORG_ROOT", details.getActiveOrgCode());
        assertEquals("总部", details.getActiveOrgName());
        assertEquals("ALL", details.getDataScope());
        assertEquals(List.of(orgId.toString()), details.getAllowedOrgIds());
        assertEquals(List.of("ADMIN"), details.getRoles());
        assertEquals(List.of("sys:user:list"), details.getPermissions());
        assertFalse(details.getAuthorities().isEmpty());
    }

    @Test
    void loadUserByUsername_handlesBlankNotFoundAndForbidden() {
        assertThrows(UsernameNotFoundException.class, () -> service.loadUserByUsername(" "));

        when(systemAuthClient.loadUserByUsername("ghost")).thenReturn(R.ok(null));
        assertThrows(UsernameNotFoundException.class, () -> service.loadUserByUsername("ghost"));

        when(systemAuthClient.loadUserByUsername("404user")).thenThrow(
                HttpClientErrorException.create(HttpStatus.NOT_FOUND, "not found", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8));
        assertThrows(UsernameNotFoundException.class, () -> service.loadUserByUsername("404user"));

        when(systemAuthClient.loadUserByUsername("disabled")).thenThrow(
                HttpClientErrorException.create(HttpStatus.FORBIDDEN, "forbidden", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8));
        BusinessException forbidden = assertThrows(BusinessException.class, () -> service.loadUserByUsername("disabled"));
        assertEquals(403, forbidden.getHttpStatus());
        assertEquals(AuthErrorCode.NO_ACTIVE_ORG_ASSIGNMENT.messageCode(), forbidden.getMessageCode());
    }

    @Test
    void loadUserByIdAndOrg_handlesSuccessForbiddenAndNotFound() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        SystemUserAuthDTO dto = new SystemUserAuthDTO(
                userId, "default", "bob", "鲍勃", "bob@cudx.io",
                "hash", "DISABLED", false, null, null, null,
                "SELF", null, List.of(), List.of()
        );
        when(systemAuthClient.loadUserByIdAndOrg(userId, orgId, true)).thenReturn(R.ok(dto));
        CudxUserDetails loaded = service.loadUserByIdAndOrg(userId, orgId, true);
        assertFalse(loaded.isEnabled());
        assertEquals("", loaded.getActiveOrgId());

        when(systemAuthClient.loadUserByIdAndOrg(userId, orgId, false)).thenThrow(
                HttpClientErrorException.create(HttpStatus.FORBIDDEN, "forbidden", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8));
        assertEquals(403,
                assertThrows(BusinessException.class, () -> service.loadUserByIdAndOrg(userId, orgId, false)).getHttpStatus());

        UUID missingId = UUID.randomUUID();
        when(systemAuthClient.loadUserByIdAndOrg(missingId, null, false)).thenThrow(
                HttpClientErrorException.create(HttpStatus.NOT_FOUND, "not found", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8));
        assertEquals(401,
                assertThrows(BusinessException.class, () -> service.loadUserByIdAndOrg(missingId, null, false)).getHttpStatus());
    }
}
