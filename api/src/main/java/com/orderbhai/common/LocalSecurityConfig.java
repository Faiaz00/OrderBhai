package com.orderbhai.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Configuration
@Profile("local")
public class LocalSecurityConfig {
    @Bean
    SecurityFilterChain localSecurityFilterChain(HttpSecurity http, JdbcTemplate jdbc) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(localCorsConfiguration()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/auth/local/**", "/api/v1/health", "/actuator/health").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new LocalSessionAuthenticationFilter(jdbc), AnonymousAuthenticationFilter.class)
                .build();
    }

    @Bean
    PasswordEncoder localPasswordEncoder() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    CorsConfigurationSource localCorsConfigurationSource() {
        return localCorsConfiguration();
    }

    private CorsConfigurationSource localCorsConfiguration() {
        CorsConfiguration config = new CorsConfiguration();
        String origins = System.getenv().getOrDefault("CORS_ALLOWED_ORIGINS", "http://localhost:5173");
        config.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Shop-Id"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    private static final class LocalSessionAuthenticationFilter extends OncePerRequestFilter {
        private final JdbcTemplate jdbc;

        private LocalSessionAuthenticationFilter(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.startsWith("Bearer ")
                    && org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() == null) {
                String token = authorization.substring(7).trim();
                LocalSession session = token.isEmpty() ? null : jdbc.query("""
                        select u.firebase_uid, u.email, u.display_name
                        from local_auth_sessions s join users u on u.id = s.user_id
                        where s.token_hash = ? and s.expires_at > now()
                        """, result -> result.next()
                        ? new LocalSession(result.getString("firebase_uid"), result.getString("email"),
                                result.getString("display_name"))
                        : null, com.orderbhai.auth.LocalAuthController.hashToken(token));
                if (session != null) {
                    Instant now = Instant.now();
                    Jwt jwt = new Jwt(token, now, now.plusSeconds(43_200),
                            Map.of("alg", "none"), Map.of(
                            "sub", session.uid(),
                            "email", session.email(),
                            "name", session.displayName()));
                    JwtAuthenticationToken auth = new JwtAuthenticationToken(
                            jwt, AuthorityUtils.createAuthorityList("ROLE_OWNER"));
                    auth.setAuthenticated(true);
                    org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
                }
            }
            chain.doFilter(request, response);
        }
    }

    private record LocalSession(String uid, String email, String displayName) {}
}
