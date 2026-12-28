package pt.isep.sidis.airportsroutes.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .authorizeHttpRequests(auth -> auth
                        // Endpoints públicos de infraestrutura/observabilidade
                        .requestMatchers(
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/actuator/prometheus",
                                "/v3/api-docs/**",
                                "/swagger-ui/**"
                        ).permitAll()

                        // Leitura (GET): inclui AUDITOR e restantes perfis exigidos no WP4 + domínio
                        .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole(
                                "ADMIN",
                                "FLIGHT_PLANNER",
                                "MAINTENANCE_ENGINEER",
                                "AUDITOR",
                                "AIRPORT_ADMIN",
                                "ROUTE_MANAGER",
                                "FLIGHT_OPERATOR",
                                "INTERNAL_SERVICE"
                        )

                        // Configuração operacional de aeroportos (v3 curfew / slot-capacity) e escrita
                        .requestMatchers("/api/v3/airports/**").hasAnyRole(
                                "ADMIN", "AIRPORT_ADMIN", "INTERNAL_SERVICE"
                        )
                        .requestMatchers(HttpMethod.POST, "/api/airports", "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")

                        // Gestão de rotas
                        .requestMatchers(HttpMethod.POST, "/api/routes", "/api/routes/**", "/api/*/routes/**")
                        .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "ROUTE_MANAGER", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/routes/**", "/api/*/routes/**")
                        .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "ROUTE_MANAGER", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/routes/**", "/api/*/routes/**")
                        .hasAnyRole("ADMIN", "FLIGHT_PLANNER", "ROUTE_MANAGER", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/routes/**", "/api/*/routes/**")
                        .hasAnyRole("ADMIN", "ROUTE_MANAGER", "AIRPORT_ADMIN")

                        .anyRequest().authenticated()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                );

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return converter;
    }
}