package com.gxp.appstudio.security;

import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.UserAccount;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Issues short-lived sign-in tokens. A token ends early when the account, its roles or its password change. */
@Service
public class TokenService {

    public static final String ISSUER = "gxp-appstudio";
    public static final String VERSION = "ver";

    public record Token(String value, Instant expiresAt) {
    }

    private final JwtEncoder encoder;
    private final Clock clock;
    private final Duration life;

    public TokenService(JwtEncoder encoder, Clock clock, AppStudioProperties properties) {
        this.encoder = encoder;
        this.clock = clock;
        this.life = Duration.ofMinutes(properties.sessionMinutes());
    }

    public Token issue(UserAccount user) {
        Instant now = clock.instant();
        Instant end = now.plus(life);
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).subject(user.id).issuedAt(now).expiresAt(end).claim(VERSION, user.tokenVersion).build();
        String value = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new Token(value, end);
    }
}
