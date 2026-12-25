package com.sepaledger.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Provides an ephemeral 2048-bit RSA keypair for {@code local-jwt} mode so demos and tests
 * execute against real RS256-signed Bearer tokens without requiring an external Keycloak server.
 * Disabled automatically when {@code app.security.mode=oidc}.
 */
@Configuration
@ConditionalOnProperty(name = "app.security.mode", havingValue = "local-jwt", matchIfMissing = true)
public class LocalJwtConfig {

    @Bean
    public KeyPair localJwtKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("RSA algorithm unavailable", ex);
        }
    }

    @Bean
    public JwtEncoder jwtEncoder(KeyPair localJwtKeyPair) {
        RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) localJwtKeyPair.getPublic())
            .privateKey((RSAPrivateKey) localJwtKeyPair.getPrivate())
            .keyID(UUID.randomUUID().toString())
            .build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey)));
    }

    @Bean
    public JwtDecoder jwtDecoder(KeyPair localJwtKeyPair) {
        return NimbusJwtDecoder.withPublicKey((RSAPublicKey) localJwtKeyPair.getPublic()).build();
    }
}
