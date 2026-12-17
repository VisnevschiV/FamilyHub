package com.visnevschi.familyhub.config;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Optional;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.visnevschi.familyhub.controller.AuthController;
import com.visnevschi.familyhub.dbenitity.UserAccount;
import com.visnevschi.familyhub.dbenitity.RefreshSession;
import com.visnevschi.familyhub.repository.RefreshSessionRepository;
import com.visnevschi.familyhub.repository.UserAccountRepository;
import com.visnevschi.familyhub.service.*;

@WebMvcTest(controllers = AuthController.class, properties = {
        "app.jwt.secret=test-only-secret-at-least-thirty-two-bytes-long",
        "app.jwt.ttl-seconds=3600", "app.jwt.refresh-ttl-seconds=2592000"
})
@Import({SecurityConfig.class, JwtConfig.class, AuthService.class, TokenService.class,
        AuthRefreshSecurityTest.ProtectedController.class})
class AuthRefreshSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;
    @MockBean UserAccountRepository accounts;
    @MockBean RefreshSessionRepository sessions;
    @MockBean PersonaService personas;
    @MockBean PendingUserService pendingUsers;

    private UserAccount account;
    private String expiredAccess;
    private RefreshSession session;

    @BeforeEach
    void setUp() {
        account = new UserAccount();
        account.setEmail("test@example.com");
        session = new RefreshSession();
        session.setUserAccount(account);
        session.setToken("valid-refresh");
        session.setExpiresAt(Instant.now().plusSeconds(29 * 86400));
        when(sessions.findByToken(anyString())).thenAnswer(invocation ->
                session.getToken().equals(invocation.getArgument(0))
                        ? Optional.of(session) : Optional.empty());
        Instant yesterday = Instant.now().minusSeconds(86400);
        expiredAccess = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().subject(account.getEmail()).issuedAt(yesterday)
                        .expiresAt(yesterday.plusSeconds(3600)).build())).getTokenValue();
    }

    @Test
    void refreshWorksAfterAccessCookieHasDisappeared() throws Exception {
        mvc.perform(post("/auth/refresh").cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isOk())
                .andExpect(cookie().maxAge("access_token", 3600))
                .andExpect(cookie().maxAge("refresh_token", 2592000))
                .andExpect(cookie().httpOnly("refresh_token", true));
        assertNotEquals("valid-refresh", session.getToken());
    }

    @Test
    void expiredAccessCookieDoesNotBlockRefresh() throws Exception {
        mvc.perform(post("/auth/refresh").cookie(new Cookie("access_token", expiredAccess),
                        new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isOk());
    }

    @Test
    void expiredBearerHeaderDoesNotBlockRefresh() throws Exception {
        mvc.perform(post("/auth/refresh").header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAccess)
                        .cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isOk());
    }

    @Test
    void expiredAccessStillCannotAccessProtectedEndpoints() throws Exception {
        mvc.perform(get("/test/protected").cookie(new Cookie("access_token", expiredAccess)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshedAccessCookieAuthenticatesProtectedEndpoints() throws Exception {
        var result = mvc.perform(post("/auth/refresh")
                        .cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(get("/test/protected").cookie(result.getResponse().getCookie("access_token")))
                .andExpect(status().isOk());
    }

    @Test
    void expiredRefreshTokenIsRejected() throws Exception {
        session.setExpiresAt(Instant.now().minusSeconds(86400));
        mvc.perform(post("/auth/refresh").cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isBadRequest()).andExpect(cookie().doesNotExist("access_token"));
    }

    @Test
    void rotatedRefreshTokenCannotBeReused() throws Exception {
        mvc.perform(post("/auth/refresh").cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isOk());
        mvc.perform(post("/auth/refresh").cookie(new Cookie("refresh_token", "valid-refresh")))
                .andExpect(status().isBadRequest());
    }

    @RestController
    static class ProtectedController {
        @GetMapping("/test/protected")
        String protectedEndpoint() { return "ok"; }
    }
}