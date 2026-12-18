package com.ransomguard.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.UUID;

@Configuration
@EnableWebSecurity
public class AdminSecurityConfiguration {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(11);
    }

    @Bean
    UserDetailsService adminUserDetailsService(
            PasswordEncoder passwordEncoder,
            @Value("${ransomguard.admin.username:admin}") String username,
            @Value("${ransomguard.admin.password:}") String configuredPassword) {
        // Without an explicit secret, only an unknowable random password is registered.
        String password = configuredPassword == null || configuredPassword.isBlank()
                ? UUID.randomUUID().toString() : configuredPassword;
        return new InMemoryUserDetailsManager(User.withUsername(username)
                .password(passwordEncoder.encode(password))
                .roles("ADMIN")
                .build());
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        AccessDeniedHandler apiAccessDeniedHandler = (request, response, exception) -> {
            response.setStatus(HttpStatus.FORBIDDEN.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":{\"code\":\"FORBIDDEN\","
                    + "\"message\":\"The request is not permitted or its security token is invalid\"}}");
        };
        AuthenticationEntryPoint apiAuthenticationEntryPoint = (request, response, exception) -> {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":{\"code\":\"UNAUTHORIZED\","
                    + "\"message\":\"Administrator authentication is required\"}}");
        };
        RequestMatcher adminCsrfProtection = request -> {
            if (!HttpMethod.POST.matches(request.getMethod())) {
                return false;
            }
            String path = request.getRequestURI().substring(request.getContextPath().length());
            return "/api/v1/analysis/reset".equals(path)
                    || "/api/v1/admin/login".equals(path)
                    || "/api/v1/admin/logout".equals(path);
        };
        http.csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        // Only browser-facing administrator state changes use cookie/session authorization.
                        .requireCsrfProtectionMatcher(adminCsrfProtection))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/api/v1/admin/csrf", "/api/v1/admin/session").permitAll()
                        .requestMatchers("/api/v1/admin/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/analysis/reset").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/logout").hasRole("ADMIN")
                        .anyRequest().permitAll())
                .exceptionHandling(exceptions -> exceptions
                        .defaultAuthenticationEntryPointFor(apiAuthenticationEntryPoint,
                                request -> HttpMethod.POST.matches(request.getMethod())
                                        && "/api/v1/analysis/reset".equals(request.getServletPath()))
                        .accessDeniedHandler(apiAccessDeniedHandler))
                .formLogin(form -> form
                        .loginProcessingUrl("/api/v1/admin/login")
                        .successHandler((request, response, authentication) ->
                                response.setStatus(HttpStatus.NO_CONTENT.value()))
                        .failureHandler((request, response, exception) -> {
                            response.setStatus(HttpStatus.UNAUTHORIZED.value());
                            response.setContentType("application/json");
                            response.getWriter().write("{\"error\":{\"code\":\"ADMIN_AUTHENTICATION_FAILED\"," +
                                    "\"message\":\"Administrator credentials were not accepted\"}}");
                        })
                        .permitAll())
                .logout(logout -> logout
                        .logoutUrl("/api/v1/admin/logout")
                        .logoutSuccessHandler((request, response, authentication) ->
                                response.setStatus(HttpStatus.NO_CONTENT.value())));
        return http.build();
    }
}
