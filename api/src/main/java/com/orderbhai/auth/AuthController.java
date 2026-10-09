package com.orderbhai.auth;

import com.orderbhai.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final JdbcTemplate jdbc;

    public AuthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostMapping("/session")
    public Map<String, Object> createSession(@AuthenticationPrincipal Jwt jwt) {
        String uid = jwt.getSubject();
        String email = jwt.getClaimAsString("email");
        String displayName = jwt.getClaimAsString("name");
        if (uid == null || uid.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "The identity token has no user identifier");
        }
        jdbc.update("""
                insert into users(firebase_uid, email, display_name)
                values (?, ?, ?)
                on conflict (firebase_uid) do update
                  set email = excluded.email, display_name = excluded.display_name, updated_at = now()
                """, uid, email, displayName);
        return Map.of("uid", uid, "email", email == null ? "" : email,
                "displayName", displayName == null ? "" : displayName);
    }
}
