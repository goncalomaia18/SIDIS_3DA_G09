package pt.isep.sidis.aircraftmaintenance.config;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final MtlsAuditFilter mtlsAuditFilter;
    private final boolean devTokenEnabled;

    public SecurityConfig(
            MtlsAuditFilter mtlsAuditFilter,
            @Value("${sidis.security.dev-token.enabled:false}") boolean devTokenEnabled) {
        this.mtlsAuditFilter = mtlsAuditFilter;
        this.devTokenEnabled = devTokenEnabled;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    // Probes, métricas e info (servidos na porta interna de management 9081)
                    auth.requestMatchers(
                            "/actuator/health",
                            "/actuator/health/**",
                            "/actuator/info",
                            "/actuator/prometheus"
                    ).permitAll();

                    // OpenAPI / Swagger UI
                    auth.requestMatchers(
                            "/v3/api-docs/**",
                            "/swagger-ui/**",
                            "/swagger-ui.html"
                    ).permitAll();

                    // Emissor local apenas em dev/demo
                    if (devTokenEnabled) {
                        auth.requestMatchers(HttpMethod.POST, "/api/auth/dev-token").permitAll();
                    }

                    // API v3 — Event Sourcing & Saga T3 (4 roles oficiais)
                    auth.requestMatchers(HttpMethod.POST, "/api/v3/admin/projections/rebuild")
                            .hasRole("ADMIN");
                    auth.requestMatchers(HttpMethod.POST, "/api/v3/aircraft/*/ground")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");
                    auth.requestMatchers(HttpMethod.POST, "/api/v3/aircraft/*/return-to-service")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");
                    auth.requestMatchers(HttpMethod.POST, "/api/v3/aircraft/*/reservations")
                            .hasAnyRole("ADMIN", "FLIGHT_PLANNER");
                    auth.requestMatchers(HttpMethod.DELETE, "/api/v3/aircraft/*/reservations/*")
                            .hasAnyRole("ADMIN", "FLIGHT_PLANNER");
                    auth.requestMatchers(HttpMethod.GET, "/api/v3/aircraft/*/events")
                            .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "MAINTENANCE_ENGINEER", "AUDITOR");
                    auth.requestMatchers(HttpMethod.GET, "/api/v3/aircraft/*/state")
                            .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "MAINTENANCE_ENGINEER", "AUDITOR");

                    // APIs legadas (/api/**)
                    auth.requestMatchers(HttpMethod.GET, "/api/**")
                            .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "MAINTENANCE_ENGINEER", "AUDITOR");
                    auth.requestMatchers(HttpMethod.POST, "/api/**")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");
                    auth.requestMatchers(HttpMethod.PUT, "/api/**")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");
                    auth.requestMatchers(HttpMethod.PATCH, "/api/**")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");
                    auth.requestMatchers(HttpMethod.DELETE, "/api/**")
                            .hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER");

                    auth.anyRequest().authenticated();
                })
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req, res, ex) ->
                                writeJsonError(res, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED",
                                        "Missing, expired or invalid Bearer JWT"))
                        .accessDeniedHandler((req, res, ex) ->
                                writeJsonError(res, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN",
                                        "Insufficient role or scope for this endpoint"))
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) ->
                                writeJsonError(res, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED",
                                        "Authentication required"))
                        .accessDeniedHandler((req, res, deniedEx) ->
                                writeJsonError(res, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN",
                                        "Access denied"))
                )
                .addFilterAfter(mtlsAuditFilter, BearerTokenAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopesConverter = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setPrincipalClaimName("preferred_username");
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Set<GrantedAuthority> authorities = new HashSet<>(scopesConverter.convert(jwt));
            addRoles(authorities, jwt.getClaim("roles"));

            // Compatibilidade direta com Keycloak (realm_access.roles)
            Object realmAccess = jwt.getClaim("realm_access");
            if (realmAccess instanceof Map<?, ?> map) {
                addRoles(authorities, map.get("roles"));
            }
            return authorities;
        });
        return converter;
    }

    private void addRoles(Set<GrantedAuthority> target, Object claim) {
        if (claim instanceof Collection<?> roles) {
            for (Object r : roles) {
                if (r != null) {
                    String role = r.toString().trim().toUpperCase();
                    if (!role.isEmpty()) {
                        String authority = role.startsWith("ROLE_") ? role : "ROLE_" + role;
                        target.add(new SimpleGrantedAuthority(authority));
                    }
                }
            }
        }
    }

    private void writeJsonError(HttpServletResponse res, int status, String code, String message)
            throws java.io.IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String body = "{\"error\":\"" + code + "\",\"message\":\"" + message
                + "\",\"timestamp\":\"" + Instant.now() + "\"}";
        res.getWriter().write(body);
    }
}