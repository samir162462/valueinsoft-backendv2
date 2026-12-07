package com.example.valueinsoftbackend.SecurityPack;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.example.valueinsoftbackend.Config.CorsProperties;
import com.example.valueinsoftbackend.Filters.JwtRequestFilter;

import jakarta.servlet.DispatcherType;

@EnableWebSecurity
@Configuration
public class SecurityConfiguration {

    private final MyUserDetailsServices myUserDetailsServices;
    private final JwtRequestFilter jwtRequestFilter;
    private final CorsProperties corsProperties;
    private final PasswordEncoder passwordEncoder;

    public SecurityConfiguration(MyUserDetailsServices myUserDetailsServices,
                                 JwtRequestFilter jwtRequestFilter,
                                 CorsProperties corsProperties,
                                 PasswordEncoder passwordEncoder) {
        this.myUserDetailsServices = myUserDetailsServices;
        this.jwtRequestFilter = jwtRequestFilter;
        this.corsProperties = corsProperties;
        this.passwordEncoder = passwordEncoder;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authenticationEntryPoint())
                )
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/authenticate",
                                "/users/saveNewUser",
                                "/Company/saveCompany",
                                "/public/package-plans",
                                "/public/business-packages",
                                "/appSubscription/Res",
                                "/api/billing/paymob/webhook",
                                "/api/billing/fawrypay/webhook",
                                "/error",
                                "/users/checkUserEmail/**",
                                "/users/checkUserUserName/**",
                                "/api/public/**",
                                "/actuator/health",
                                "/actuator/health/**",
                                "/livez",
                                "/readyz",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                // SSE stream: the browser's EventSource cannot send an
                                // Authorization header, so this endpoint authenticates
                                // itself with a single-use 30-second ticket redeemed in
                                // NotificationStreamController. It is NOT unauthenticated —
                                // the ticket is bound to one user, company and session, and
                                // the capability is re-checked before the stream opens.
                                // Only GET is exempted; /stream/ticket stays bearer-only.
                                "/api/v1/notifications/stream"
                        ).permitAll()
                        .anyRequest().authenticated()
                );

        http.addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public FilterRegistrationBean<JwtRequestFilter> jwtFilterRegistration(JwtRequestFilter filter) {
        FilterRegistrationBean<JwtRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authException) -> {
            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\": \"Unauthorized\", \"message\": \"" + authException.getMessage() + "\"}");
        };
    }

    @Bean
    public AuthenticationManager authenticationManager(PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(myUserDetailsServices);
        provider.setUserDetailsPasswordService(myUserDetailsServices);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        List<String> allowedOrigins = corsProperties.getAllowedOrigins().stream()
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(Collectors.toList());

        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(Arrays.asList(
                "Authorization",
                "Cache-Control",
                "Content-Type",
                "Accept",
                "Origin",
                "X-Session-Id",
                "X-Client-Channel",
                "Last-Event-ID",
                "Idempotency-Key"));
        configuration.setExposedHeaders(List.of("Authorization"));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
