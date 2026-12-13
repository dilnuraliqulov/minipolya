package uz.minipolya.minipolya_backend.config;

import lombok.RequiredArgsConstructor;
import uz.minipolya.minipolya_backend.telegram.TelegramClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;

import java.util.List;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final AppProperties appProperties;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        http
                // Before authentication, so a preflight OPTIONS is answered without a JWT.
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/stadiums/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/reviews/stadium/**").permitAll()
                        // The Telegram webhook, and nothing else under /webhooks: it checks its own
                        // secret header (TelegramWebhookController). The unsigned Payme/Click
                        // callbacks are gone, and any other /webhooks path needs a JWT like the API.
                        .requestMatchers(HttpMethod.POST, "/webhooks/telegram").permitAll()
                        // The host's health check, called without credentials. It answers
                        // {"status":"UP"} only (management.endpoint.health.show-details: never),
                        // and health is the one actuator endpoint exposed at all.
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        // Which build is answering: commit, build time, environment — nothing secret
                        // (VersionController). The auto-update script and the frontend read it.
                        .requestMatchers(HttpMethod.GET, "/api/version").permitAll()
                        // What the Mini App needs before sign-in: whether card payments are on
                        // (ConfigController). No money figure, nothing per user.
                        .requestMatchers(HttpMethod.GET, "/api/config").permitAll()
                        // Dev-only tools (the fake payments view): no JWT, but they exist only under
                        // the dev profile and answer 404 without X-Dev-Login-Key (DevLoginKeyInterceptor).
                        .requestMatchers(HttpMethod.GET, "/api/dev/**").permitAll()
                        // Uploaded files (stadium photos), public like the stadiums that show them.
                        .requestMatchers(HttpMethod.GET, "/api/uploads/**").permitAll()
                        // R42: anyone signed in may add a stadium (it starts pending; approval
                        // makes them an owner) and see their own. Exactly these two, no sub-paths.
                        .requestMatchers(HttpMethod.POST, "/api/owner/stadiums").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/owner/stadiums").authenticated()
                        // D6: and upload, delete and reorder that stadium's photos in the wizard, before
                        // any owner role. The service still checks ownership (404 / 403).
                        .requestMatchers(HttpMethod.POST, "/api/owner/stadiums/*/photos").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/owner/stadiums/*/photos/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/owner/stadiums/*/photos/order").authenticated()
                        .requestMatchers("/api/owner/**").hasRole("OWNER")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(unauthorizedEntryPoint(objectMapper))
                        .accessDeniedHandler(accessDeniedHandler(objectMapper)))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // Wraps everything after it, so it sees the 403 whoever wrote it.
                .addFilterBefore(new ForbiddenLogFilter(), JwtAuthFilter.class);

        return http.build();
    }

    /**
     * CORS for {@code /api/**} from the origins in {@code app.cors.allowed-origins}
     * ({@code CORS_ALLOWED_ORIGINS}), exactly those — never {@code *}. The JWT travels in the
     * {@code Authorization} header, so no credentials (cookies) are allowed. With no origins
     * configured, the default, no request gets any CORS header: only same-origin pages can
     * call the API. {@code /webhooks/telegram} is called server to server and never has CORS.
     */
    CorsConfigurationSource corsConfigurationSource() {
        List<String> origins = appProperties.getCors().getAllowedOrigins().stream()
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
        if (origins.isEmpty()) {
            return request -> null;
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", TelegramClients.HEADER));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    /**
     * BCrypt at cost 12 — the same cost CLAUDE.md tells the platform owner to use with
     * pgcrypto's {@code crypt(..., gen_salt('bf', 12))}. Verification reads the cost from
     * the stored hash, so it accepts the {@code $2a$} hashes pgcrypto produces.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /** Returns the standard {@link ApiResponse} error envelope with HTTP 401 instead of Spring's default. */
    private AuthenticationEntryPoint unauthorizedEntryPoint(ObjectMapper objectMapper) {
        return (request, response, authException) -> {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getWriter(), ApiResponse.error("Authentication required"));
        };
    }

    /** Returns the standard {@link ApiResponse} error envelope with HTTP 403 for role mismatches. */
    private AccessDeniedHandler accessDeniedHandler(ObjectMapper objectMapper) {
        return (request, response, accessDeniedException) -> {
            response.setStatus(HttpStatus.FORBIDDEN.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getWriter(), ApiResponse.error("Access denied"));
        };
    }
}
