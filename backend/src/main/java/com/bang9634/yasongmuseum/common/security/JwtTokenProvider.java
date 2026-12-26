package com.bang9634.yasongmuseum.common.security;

import java.util.Arrays;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.bang9634.yasongmuseum.common.config.InvalidStartupConfigurationException;
import com.bang9634.yasongmuseum.common.config.StartupProperties;
import com.bang9634.yasongmuseum.user.entity.UserRole;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;

/**
 * JWT Token Provider
 * Responsible for creating and validating JWT tokens.
 * 
 * @apiNote Token includes username as subject and userId as a claim.
 * The signing key is validated and built once at startup. The bean is eager even though the
 * application enables lazy initialization, so an invalid key stops startup instead of failing
 * at the first login.
 */
@Component
@Lazy(false)
public class JwtTokenProvider {
    /** HS256 requires a key of at least 256 bits. */
    static final int MINIMUM_KEY_BYTES = 32;

    private static final String KEY_ACTION =
        "Set JWT_SECRET (jwt.secret) to a standard Base64 value that decodes to at least "
            + MINIMUM_KEY_BYTES + " bytes, for example the output of: openssl rand -base64 64 | tr -d '\\n'. "
            + "Keep an existing valid production key; changing it signs out every user.";

    private final SecretKey signingKey;
    private final long validityInMilliseconds;

    /**
     * Reads {@code jwt.secret} through binding rather than {@code @Value}: an unresolvable
     * placeholder inside the value must not fail with an exception that quotes the raw secret.
     */
    @Autowired
    public JwtTokenProvider(Environment environment,
                            @Value("${jwt.expiration}") long validityInMilliseconds) {
        this(StartupProperties.bound(environment, "jwt.secret"), validityInMilliseconds);
    }

    JwtTokenProvider(String secret, long validityInMilliseconds) {
        this.signingKey = signingKeyFrom(secret);
        this.validityInMilliseconds = validityInMilliseconds;
    }

    /**
     * Decodes and validates the configured key. Error messages never include the key,
     * its decoding error details, or its actual length.
     */
    static SecretKey signingKeyFrom(String secret) {
        if (secret == null || secret.isBlank() || secret.equals(StartupProperties.placeholder("JWT_SECRET"))) {
            throw new InvalidStartupConfigurationException("The JWT signing key is not configured.", KEY_ACTION);
        }
        if (secret.contains("${")) {
            // An unresolved placeholder remains; '$' is never part of Base64.
            throw new InvalidStartupConfigurationException("The JWT signing key is not valid Base64.", KEY_ACTION);
        }
        byte[] decoded;
        try {
            // Compatibility first: JJWT's decoder (used before this validation existed) tolerates some
            // stray characters at the ends of the value. A stricter decoder could reject keys that work
            // in production today, so it is intentionally kept; the length check still applies.
            decoded = Decoders.BASE64.decode(secret);
        } catch (RuntimeException invalidEncoding) {
            // Do not chain the cause: decoder messages can quote characters from the key.
            throw new InvalidStartupConfigurationException("The JWT signing key is not valid Base64.", KEY_ACTION);
        }
        try {
            if (decoded.length < MINIMUM_KEY_BYTES) {
                throw new InvalidStartupConfigurationException(
                    "The JWT signing key is too short: it must decode to at least " + MINIMUM_KEY_BYTES
                        + " bytes (256 bits) for HS256.", KEY_ACTION);
            }
            return Keys.hmacShaKeyFor(decoded);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    private SecretKey getSigningKey() {
        return signingKey;
    }

    public String createToken(String username, Long userId, UserRole role) {
        Date now = new Date();
        Date validity = new Date(now.getTime() + validityInMilliseconds);

        return Jwts.builder()
                .subject(username)
                .claim("userId", userId)
                .claim("role", role.name())
                .issuedAt(now)
                .expiration(validity)
                .signWith(getSigningKey(), Jwts.SIG.HS256)
                .compact();
    }

    public String getUsername(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload()
                .getSubject();
    }

    public UserRole getRole(String token) {
        String role = (String) Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload()
                .get("role", String.class);
        return UserRole.valueOf(role);
    }

    public boolean validateToken(String token) {
        try {
            Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }
}
