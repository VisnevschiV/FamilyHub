package com.visnevschi.familyhub.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.visnevschi.familyhub.dbenitity.RefreshSession;
import com.visnevschi.familyhub.repository.RefreshSessionRepository;

import com.visnevschi.familyhub.dbenitity.UserAccount;
import com.visnevschi.familyhub.dto.UserAccount.AuthTokens;
import com.visnevschi.familyhub.exception.InvalidCredentialsException;
import com.visnevschi.familyhub.repository.UserAccountRepository;
import com.visnevschi.familyhub.utils.Gender;

@Service
public class AuthService {

    private final UserAccountRepository userAccountRepository;
    private final RefreshSessionRepository refreshSessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final PersonaService personaService;
    private final long refreshTtlSeconds;

    public AuthService(UserAccountRepository userAccountRepository,
                       RefreshSessionRepository refreshSessionRepository,
                       PasswordEncoder passwordEncoder,
                       TokenService tokenService,
                       PersonaService personaService,
                       @Value("${app.jwt.refresh-ttl-seconds}") long refreshTtlSeconds) {
        this.userAccountRepository = userAccountRepository;
        this.refreshSessionRepository = refreshSessionRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.personaService = personaService;
        this.refreshTtlSeconds = refreshTtlSeconds;
    }

    public void register(String email, String EncodedPassword, String name, LocalDate birthday, Gender gender) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Email is required");
        }
        if (EncodedPassword == null || EncodedPassword.isBlank()) {
            throw new IllegalArgumentException("Password is required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Name is required");
        }
        if (birthday == null) {
            throw new IllegalArgumentException("Birthday is required");
        }
        if (gender == null) {
            throw new IllegalArgumentException("Gender is required");
        }

        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);

        if (userAccountRepository.existsByEmail(normalizedEmail)) {
            throw new IllegalArgumentException("Email already in use");
        }

        UserAccount userAccount = new UserAccount();
        userAccount.setEmail(normalizedEmail);
        userAccount.setPassword(EncodedPassword);

        UserAccount savedAccount = userAccountRepository.save(userAccount);
        personaService.createForUser(savedAccount, name.trim(), birthday, gender);
    }

    @Transactional
    public AuthTokens login(String email, String rawPassword) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Email is required");
        }
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Password is required");
        }

        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        UserAccount account = userAccountRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new InvalidCredentialsException("Wrong email"));
        if (!passwordEncoder.matches(rawPassword, account.getPassword())) {
            throw new InvalidCredentialsException("Wrong email/password");
        }

        RefreshSession session = new RefreshSession();
        session.setUserAccount(account);
        return issueTokens(session);
    }

    @Transactional
    public AuthTokens refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("Refresh token is required");
        }

        RefreshSession session = refreshSessionRepository.findByToken(refreshToken)
                .orElseGet(() -> migrateLegacySession(refreshToken));
        // Recheck after acquiring the lock, including when the entity was already loaded.
        if (!refreshToken.equals(session.getToken())) {
            throw new IllegalArgumentException("Invalid refresh token");
        }
        Instant expiry = session.getExpiresAt();
        if (expiry == null || !expiry.isAfter(Instant.now())) {
            throw new IllegalArgumentException("Refresh token expired");
        }
        return issueTokens(session);
    }

    private RefreshSession migrateLegacySession(String refreshToken) {
        UserAccount account = userAccountRepository.findByRefreshToken(refreshToken)
                .orElseThrow(() -> new IllegalArgumentException("Invalid refresh token"));
        if (!refreshToken.equals(account.getRefreshToken())) {
            throw new IllegalArgumentException("Invalid refresh token");
        }
        RefreshSession session = new RefreshSession();
        session.setUserAccount(account);
        session.setToken(refreshToken);
        session.setExpiresAt(account.getRefreshTokenExpiry());
        // Clear the old credentials atomically with creation of the new session.
        account.setRefreshToken(null);
        account.setRefreshTokenExpiry(null);
        userAccountRepository.save(account);
        return session;
    }

    private AuthTokens issueTokens(RefreshSession session) {
        String accessToken = tokenService.createToken(session.getUserAccount());
        String refreshToken = UUID.randomUUID().toString();
        session.setToken(refreshToken);
        session.setExpiresAt(Instant.now().plusSeconds(refreshTtlSeconds));
        refreshSessionRepository.save(session);
        return new AuthTokens(accessToken, tokenService.getTtlSeconds(), refreshToken, refreshTtlSeconds);
    }
}