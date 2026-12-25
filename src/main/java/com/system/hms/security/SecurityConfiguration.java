package com.system.hms.security;

import org.springframework.beans.factory.annotation.Value;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Configuration
public class SecurityConfiguration {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Let Spring's error dispatch through, otherwise a controller
                        // exception is replaced by a bare 403 with no body and the
                        // real cause (404, 403, 500 message) is lost.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/admin/owners").permitAll()
                        // everything under /api needs a token; everything else is the
                        // SPA and its assets, which are public by nature
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${hms.frontend-origin:http://localhost:5173}") String frontendOrigin,
            @Value("${hms.allow-lan-origins:false}") boolean allowLanOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        // Accept a comma-separated list so one deployment can serve the owner's
        // laptop (localhost) and phones on the same Wi-Fi at the same time.
        List<String> origins = Arrays.stream(frontendOrigin.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
        List<String> patterns = new ArrayList<>(origins);
        if (allowLanOrigins) {
            // Opt-in only. Private-network origins exist so an owner can try the
            // app from a phone on the same Wi-Fi during development; on a public
            // deployment every accepted origin should be named in
            // hms.frontend-origin.
            patterns.addAll(List.of(
                    "http://192.168.*.*:*",
                    "http://10.*.*.*:*",
                    "http://172.16.*.*:*",
                    "http://172.17.*.*:*",
                    "http://172.18.*.*:*",
                    "http://172.19.*.*:*",
                    "http://172.2?.*.*:*",
                    "http://172.30.*.*:*",
                    "http://172.31.*.*:*"));
        }
        configuration.setAllowedOriginPatterns(patterns);
        configuration.setAllowedMethods(List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Hostel-Id",
                "X-Provisioning-Key", "Idempotency-Key"));
        configuration.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}