package pt.isep.sidis.flightoperations.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Configuration
public class SecurityConfig {

    private static final Set<String> ALLOWED_ROLES = Set.of(
            "ADMIN",
            "FLIGHT_PLANNER",
            "MAINTENANCE_ENGINEER",
            "AUDITOR",
            "SERVICE_FLIGHT_OPERATIONS",
            "MONITORING"
    );

    @Bean
    @ConditionalOnProperty(
            name = "sidis.security.mode",
            havingValue = "basic"
    )
    public UserDetailsService userDetailsService(
            @Value("${spring.security.user.name:user}") String username,
            @Value("${spring.security.user.password:user}") String password) {

        return new InMemoryUserDetailsManager(
                User.withUsername(username)
                        .password("{noop}" + password)
                        .roles("USER", "FLIGHT_OPERATOR")
                        .build()
        );
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Value("${sidis.security.mode:jwt}") String securityMode)
            throws Exception {

        if ("basic".equalsIgnoreCase(securityMode)) {

            http
                    .csrf(csrf -> csrf
                            .ignoringRequestMatchers("/api/**"))
                    .authorizeHttpRequests(auth -> auth

                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/actuator/health",
                                    "/actuator/health/**"
                            ).permitAll()

                            .requestMatchers(
                                    HttpMethod.POST,
                                    "/api/v3/scheduled-flights",
                                    "/api/v2/scheduled-flights",
                                    "/api/scheduled-flights"
                            ).hasRole("FLIGHT_OPERATOR")

                            .anyRequest().authenticated()
                    )
                    .httpBasic(Customizer.withDefaults());

        } else if ("jwt".equalsIgnoreCase(securityMode)) {

            http
                    .csrf(csrf -> csrf.disable())

                    .sessionManagement(session -> session
                            .sessionCreationPolicy(
                                    SessionCreationPolicy.STATELESS
                            ))

                    .authorizeHttpRequests(auth -> auth

                            // Health checks
                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/actuator/health",
                                    "/actuator/health/**"
                            ).permitAll()

                            // Flight scheduling
                            .requestMatchers(
                                    HttpMethod.POST,
                                    "/api/v3/scheduled-flights",
                                    "/api/v2/scheduled-flights",
                                    "/api/scheduled-flights"
                            ).hasAnyRole(
                                    "ADMIN",
                                    "FLIGHT_PLANNER"
                            )

                            // Internal peer communication
                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/api/scheduled-flights/local/aircraft/**"
                            ).hasAnyRole(
                                    "ADMIN",
                                    "FLIGHT_PLANNER",
                                    "MAINTENANCE_ENGINEER",
                                    "AUDITOR",
                                    "SERVICE_FLIGHT_OPERATIONS"
                            )

                            // Flight queries
                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/api/scheduled-flights/**",
                                    "/api/v2/scheduled-flights/**",
                                    "/api/v3/scheduled-flights/**"
                            ).hasAnyRole(
                                    "ADMIN",
                                    "FLIGHT_PLANNER",
                                    "MAINTENANCE_ENGINEER",
                                    "AUDITOR"
                            )

                            // Prometheus metrics collection
                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/actuator/prometheus"
                            ).hasAnyRole(
                                    "ADMIN",
                                    "AUDITOR",
                                    "MONITORING"
                            )

                            // Administrative metrics
                            .requestMatchers(
                                    HttpMethod.GET,
                                    "/actuator/info",
                                    "/actuator/metrics",
                                    "/actuator/metrics/**"
                            ).hasAnyRole(
                                    "ADMIN",
                                    "AUDITOR"
                            )

                            // Deny unauthorized endpoints
                            .anyRequest().denyAll()
                    )

                    .oauth2ResourceServer(oauth2 -> oauth2
                            .jwt(jwt -> jwt
                                    .jwtAuthenticationConverter(
                                            jwtAuthenticationConverter()
                                    )
                            )
                    );

        } else {

            throw new IllegalStateException(
                    "Unsupported security mode: " + securityMode
            );
        }

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {

        JwtAuthenticationConverter converter =
                new JwtAuthenticationConverter();

        converter.setPrincipalClaimName("sub");

        converter.setJwtGrantedAuthoritiesConverter(jwt -> {

            List<GrantedAuthority> authorities =
                    new ArrayList<>();

            Map<String, Object> realmAccess =
                    jwt.getClaimAsMap("realm_access");

            if (realmAccess != null) {

                Object roles = realmAccess.get("roles");

                if (roles instanceof Collection<?> roleCollection) {

                    for (Object role : roleCollection) {

                        if (role instanceof String roleName
                                && ALLOWED_ROLES.contains(roleName)) {

                            authorities.add(
                                    new SimpleGrantedAuthority(
                                            "ROLE_" + roleName
                                    )
                            );
                        }
                    }
                }
            }

            return authorities;
        });

        return converter;
    }
}