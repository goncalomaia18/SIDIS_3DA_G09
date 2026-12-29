package pt.isep.sidis.airportsroutes.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;

import java.util.List;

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
                        .requestMatchers(
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/v3/api-docs/**",
                                "/swagger-ui/**"
                        ).permitAll()

                        .requestMatchers("/actuator/prometheus", "/actuator/metrics/**")
                        .hasAnyRole("ADMIN", "MONITORING")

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

                        .requestMatchers("/api/v3/airports/**").hasAnyRole(
                                "ADMIN", "AIRPORT_ADMIN", "INTERNAL_SERVICE"
                        )
                        .requestMatchers(HttpMethod.POST, "/api/airports", "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/airports/**", "/api/*/airports/**")
                        .hasAnyRole("ADMIN", "AIRPORT_ADMIN")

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
    public JwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuerUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:}") String jwkSetUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.audiences[0]:${app.security.jwt.expected-audience:}}") String expectedAudience) {
        NimbusJwtDecoder decoder = StringUtils.hasText(jwkSetUri)
                ? NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build()
                : NimbusJwtDecoder.withIssuerLocation(issuerUri).build();

        OAuth2TokenValidator<Jwt> defaultValidator = JwtValidators.createDefaultWithIssuer(issuerUri);
        if (StringUtils.hasText(expectedAudience)) {
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(defaultValidator, audienceValidator(expectedAudience)));
        } else {
            decoder.setJwtValidator(defaultValidator);
        }
        return decoder;
    }

    private OAuth2TokenValidator<Jwt> audienceValidator(String expectedAudience) {
        return jwt -> {
            List<String> audiences = jwt.getAudience();
            if (audiences != null && audiences.contains(expectedAudience)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Missing or invalid audience claim", null)
            );
        };
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return converter;
    }
}