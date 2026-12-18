package com.ransomguard.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/admin", produces = MediaType.APPLICATION_JSON_VALUE)
public final class AdminSessionController {
    private final boolean adminPasswordConfigured;

    public AdminSessionController(@Value("${ransomguard.admin.password:}") String adminPassword) {
        this.adminPasswordConfigured = adminPassword != null && !adminPassword.isBlank();
    }

    @GetMapping("/csrf")
    public CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getToken());
    }

    @GetMapping("/session")
    public AdminSessionResponse session(Authentication authentication) {
        boolean isAdmin = authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && authentication.getAuthorities().contains(new SimpleGrantedAuthority("ROLE_ADMIN"));
        return new AdminSessionResponse(isAdmin, adminPasswordConfigured);
    }

    public record CsrfResponse(String headerName, String token) {
    }

    public record AdminSessionResponse(boolean authenticated, boolean resetEnabled) {
    }
}
