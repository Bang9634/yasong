package com.bang9634.yasongmuseum.common.security;

import java.util.Date;
import java.util.Optional;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.bang9634.yasongmuseum.user.entity.UserRole;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;

/**
 * JWT Token Provider
 * Responsible for creating and validating JWT tokens.
 *
 * @apiNote Token includes username as subject and userId/tokenVersion as claims.
 *          The role claim is informational only; authorization uses the stored role.
 */
@Component
public class JwtTokenProvider {

    static final String USER_ID_CLAIM = "userId";
    static final String TOKEN_VERSION_CLAIM = "tokenVersion";
    static final String ROLE_CLAIM = "role";

    @Value("${jwt.secret}")
    private String secretKey;

    @Value("${jwt.expiration}")
    private long validityInMilliseconds;

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(Decoders.BASE64.decode(secretKey));
    }

    public String createToken(String username, Long userId, UserRole role, int tokenVersion) {
        Date now = new Date();
        Date validity = new Date(now.getTime() + validityInMilliseconds);

        return Jwts.builder()
                .subject(username)
                .claim(USER_ID_CLAIM, userId)
                .claim(ROLE_CLAIM, role.name())
                .claim(TOKEN_VERSION_CLAIM, tokenVersion)
                .issuedAt(now)
                .expiration(validity)
                .signWith(getSigningKey(), Jwts.SIG.HS256)
                .compact();
    }

    /**
     * Verifies the signature and expiry and extracts the account identity.
     *
     * @return the identity, or empty if the token is invalid or lacks a required claim
     */
    public Optional<TokenIdentity> parse(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String username = claims.getSubject();
            Long userId = wholeNumber(claims.get(USER_ID_CLAIM));
            Long tokenVersion = wholeNumber(claims.get(TOKEN_VERSION_CLAIM));
            if (username == null || userId == null || tokenVersion == null) {
                return Optional.empty();
            }
            return Optional.of(new TokenIdentity(username, userId, tokenVersion));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Long wholeNumber(Object value) {
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        return null;
    }

    public record TokenIdentity(String username, long userId, long tokenVersion) {
    }
}
