package com.orderbhai.auth;

import com.orderbhai.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.sql.Timestamp;

@RestController
@RequestMapping("/api/v1/auth/local")
@Profile("local")
public class LocalAuthController {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final long SESSION_LIFETIME_SECONDS = 43_200;

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public LocalAuthController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @PostMapping("/register")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        String email = request.email().trim().toLowerCase();
        String uid = "local:" + UUID.randomUUID();
        jdbc.update("""
                insert into users(firebase_uid, email, display_name, password_hash)
                values (?, ?, ?, ?)
                """, uid, email, request.name().trim(), passwordEncoder.encode(request.password()));
        UUID userId = jdbc.queryForObject("select id from users where firebase_uid = ?", UUID.class, uid);
        return createSession(uid, userId, email, request.name().trim());
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        String email = request.email().trim().toLowerCase();
        LocalUser user = jdbc.query("""
                select id, firebase_uid, email, display_name, password_hash
                from users where email = ? and password_hash is not null
                """, result -> result.next()
                ? new LocalUser(result.getObject("id", UUID.class), result.getString("firebase_uid"),
                        result.getString("email"), result.getString("display_name"), result.getString("password_hash"))
                : null, email);
        if (user == null || !passwordEncoder.matches(request.password(), user.passwordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is incorrect");
        }
        return createSession(user.uid(), user.id(), user.email(), user.displayName());
    }

    private AuthResponse createSession(String uid, UUID userId, String email, String name) {
        byte[] tokenBytes = new byte[32];
        SECURE_RANDOM.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        Instant expiresAt = Instant.now().plusSeconds(SESSION_LIFETIME_SECONDS);
        jdbc.update("delete from local_auth_sessions where expires_at <= now()");
        jdbc.update("insert into local_auth_sessions(token_hash, user_id, expires_at) values (?, ?, ?)",
                hashToken(token), userId, Timestamp.from(expiresAt));
        return new AuthResponse(token, expiresAt.getEpochSecond(), uid, email, name);
    }

    public static String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    public record RegisterRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 8, max = 200) String password,
            @NotBlank @Size(max = 200) String name) {}

    public record LoginRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 200) String password) {}

    public record AuthResponse(String token, long expiresAt, String uid, String email, String name) {}

    private record LocalUser(UUID id, String uid, String email, String displayName, String passwordHash) {}
}
