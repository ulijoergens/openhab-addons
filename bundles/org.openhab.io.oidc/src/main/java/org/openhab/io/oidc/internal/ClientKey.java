/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.io.oidc.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKey.OutputControlLevel;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.lang.JoseException;

/**
 * The key pair that openHAB identifies itself with at the provider ("private_key_jwt"). The provider only gets the
 * public key, so there is no shared secret.
 * <p>
 * The key is kept in a file that only openHAB can read, like the key that openHAB signs its own access tokens with.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class ClientKey {

    private static final int KEY_BITS = 2048;

    private final RsaJsonWebKey key;

    private ClientKey(RsaJsonWebKey key) {
        this.key = key;
    }

    /**
     * Reads the key from the file, or creates both if the file does not exist.
     *
     * @throws IOException if the key can neither be read nor stored. An unreadable file is not replaced, because the
     *             provider might know its public key.
     */
    public static ClientKey loadOrCreate(Path file) throws IOException {
        try {
            if (Files.exists(file)) {
                if (JsonWebKey.Factory.newJwk(Files.readString(file)) instanceof RsaJsonWebKey stored
                        && stored.getPrivateKey() != null) {
                    return new ClientKey(stored);
                }
                throw new IOException("'" + file + "' does not contain a private RSA key");
            }
            RsaJsonWebKey created = RsaJwkGenerator.generateJwk(KEY_BITS);
            created.setKeyId(UUID.randomUUID().toString());
            created.setUse("sig");
            created.setAlgorithm(AlgorithmIdentifiers.RSA_USING_SHA256);
            store(file, created.toJson(OutputControlLevel.INCLUDE_PRIVATE));
            return new ClientKey(created);
        } catch (JoseException e) {
            // the message of the cause could quote the content of the file
            throw new IOException("'" + file + "' does not contain a valid key");
        }
    }

    private static void store(Path file, String json) throws IOException {
        Path folder = file.toAbsolutePath().getParent();
        Files.createDirectories(folder);
        FileAttribute<?>[] attributes = folder.getFileSystem().supportedFileAttributeViews().contains("posix")
                ? new FileAttribute<?>[] {
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")) }
                : new FileAttribute<?>[0];
        Path temporary = Files.createTempFile(folder, "oidc", ".tmp", attributes);
        try {
            Files.writeString(temporary, json, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Gets the public key as a JSON Web Key Set, which is what the provider needs to know.
     */
    public String getPublicKeySet() {
        return new JsonWebKeySet(key).toJson(OutputControlLevel.PUBLIC_ONLY);
    }

    /**
     * Creates the signed statement that openHAB identifies itself with for one request.
     *
     * @param clientId the client ID of openHAB
     * @param audience the issuer URL of the provider
     */
    public String createAssertion(String clientId, String audience) throws JoseException {
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(clientId);
        claims.setSubject(clientId);
        claims.setAudience(audience);
        claims.setGeneratedJwtId();
        claims.setIssuedAtToNow();
        claims.setExpirationTimeMinutesInTheFuture(1);

        JsonWebSignature signature = new JsonWebSignature();
        signature.setPayload(claims.toJson());
        signature.setKey(key.getPrivateKey());
        signature.setKeyIdHeaderValue(key.getKeyId());
        signature.setAlgorithmHeaderValue(AlgorithmIdentifiers.RSA_USING_SHA256);
        return signature.getCompactSerialization();
    }
}
