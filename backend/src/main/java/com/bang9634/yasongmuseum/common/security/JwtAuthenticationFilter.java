package com.bang9634.yasongmuseum.common.security;

import java.io.IOException;
import java.util.List;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * JWT Authentication Filter
 * Intercepts requests to validate JWT tokens and set authentication context.
 *
 * <p>A token is accepted only while the account it was issued for still exists with the same
 * username and token version. Authorities come from the stored role, so role, password and
 * account changes take effect immediately instead of at token expiry.
 */
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtTokenProvider jwtTokenProvider;
    private final UserRepository userRepository;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException{
        String token = resolveToken(request);

        if (token != null) {
            jwtTokenProvider.parse(token)
                .flatMap(identity -> userRepository.findById(identity.userId())
                    .filter(user -> user.getUsername().equals(identity.username())
                        && user.getTokenVersion() == identity.tokenVersion()))
                .ifPresent(this::authenticate);
        }
        filterChain.doFilter(request, response);
    }

    private void authenticate(User user) {
        Authentication auth = new UsernamePasswordAuthenticationToken(
            user.getUsername(), null,
            List.of(new SimpleGrantedAuthority(user.getRole().getAuthority()))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /**
     * Extracts JWT token from the Authorization header.
     * 
     * @param request HTTP request
     * @return JWT token or null if not present
     */
    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
