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

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.FormRequestContent;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.jose4j.json.JsonUtil;
import org.jose4j.jwk.JsonWebKey.OutputControlLevel;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.lang.JoseException;

/**
 * Stands in for an OpenID Connect provider behind a mocked HTTP client.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
class TestProvider {

    static final String ISSUER = "https://kc.example.org/realms/home";
    static final String CLIENT_ID = "openhab";
    static final String REDIRECT_URI = "https://openhab.example.org/auth/oidc/callback";

    final HttpClient httpClient = mock(HttpClient.class);
    final Map<String, Object> metadata = new HashMap<>(Map.of("issuer", ISSUER, "authorization_endpoint",
            ISSUER + "/auth", "token_endpoint", ISSUER + "/token", "jwks_uri", ISSUER + "/certs"));
    final Map<String, String> tokenRequest = new HashMap<>();
    RsaJsonWebKey key = createKey("key1");
    JwtClaims claims = new JwtClaims();
    String algorithm = "RS256";
    int tokenStatus = 200;
    boolean reachable = true;
    int keyRequests;

    TestProvider() {
        when(httpClient.newRequest(anyString())).thenAnswer(call -> createRequest(call.getArgument(0)));
    }

    static RsaJsonWebKey createKey(String keyId) {
        try {
            RsaJsonWebKey key = RsaJwkGenerator.generateJwk(2048);
            key.setKeyId(keyId);
            return key;
        } catch (JoseException e) {
            throw new IllegalStateException(e);
        }
    }

    static OidcConfiguration config(Map<String, Object> changes) {
        Map<String, Object> properties = new HashMap<>(Map.of("issuer", ISSUER, "clientId", CLIENT_ID, "redirectUri",
                REDIRECT_URI, "adminValues", List.of("openhab-admins"), "userValues", List.of("openhab-users")));
        properties.putAll(changes);
        return OidcConfiguration.from(properties);
    }

    /** Prepares an ID token as the provider would issue it for the login that the browser was sent to. */
    void signIn(URI authorizationUri) {
        claims = new JwtClaims();
        claims.setIssuer(ISSUER);
        claims.setAudience(CLIENT_ID);
        claims.setSubject("subject-1");
        claims.setIssuedAtToNow();
        claims.setExpirationTimeMinutesInTheFuture(5);
        claims.setStringClaim("nonce", query(authorizationUri).get("nonce"));
        claims.setStringClaim("preferred_username", "bob");
        claims.setStringListClaim("groups", "openhab-users");
    }

    static Map<String, String> query(URI uri) {
        Map<String, String> parameters = new HashMap<>();
        for (String parameter : uri.getRawQuery().split("&")) {
            String[] parts = parameter.split("=", 2);
            parameters.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return parameters;
    }

    private Request createRequest(String uri) throws Exception {
        Request request = mock(Request.class, RETURNS_SELF);
        doReturn(URI.create(uri)).when(request).getURI();
        AtomicReference<@Nullable FormRequestContent> body = new AtomicReference<>();
        doAnswer(call -> {
            body.set(call.getArgument(0));
            return request;
        }).when(request).body(any());
        doAnswer(call -> {
            if (!reachable) {
                throw new ExecutionException(new java.net.ConnectException("refused"));
            }
            return respond(uri, body.get());
        }).when(request).send();
        return request;
    }

    private ContentResponse respond(String uri, @Nullable FormRequestContent body) throws Exception {
        if ((ISSUER + "/.well-known/openid-configuration").equals(uri)) {
            return response(200, JsonUtil.toJson(metadata));
        } else if ((ISSUER + "/certs").equals(uri)) {
            keyRequests++;
            return response(200, new JsonWebKeySet(key).toJson(OutputControlLevel.PUBLIC_ONLY));
        } else if ((ISSUER + "/token").equals(uri) && body != null) {
            tokenRequest.clear();
            tokenRequest.putAll(
                    query(URI.create("http://x/?" + StandardCharsets.UTF_8.decode(body.read().getByteBuffer()))));
            return tokenStatus == 200 ? response(200, JsonUtil.toJson(Map.of("id_token", createIdToken())))
                    : response(tokenStatus, "{\"error\":\"invalid_grant\"}");
        }
        return response(404, "");
    }

    private String createIdToken() throws JoseException {
        JsonWebSignature signature = new JsonWebSignature();
        signature.setPayload(claims.toJson());
        signature.setAlgorithmHeaderValue(algorithm);
        if ("none".equals(algorithm)) {
            signature.setAlgorithmConstraints(org.jose4j.jwa.AlgorithmConstraints.NO_CONSTRAINTS);
        } else if (algorithm.startsWith("HS")) {
            // the well-known attack: the public key is used as the secret of a symmetric signature
            signature.setKey(new org.jose4j.keys.HmacKey(key.getPublicKey().getEncoded()));
        } else {
            signature.setKey(key.getPrivateKey());
            signature.setKeyIdHeaderValue(key.getKeyId());
        }
        return signature.getCompactSerialization();
    }

    private static ContentResponse response(int status, String content) {
        ContentResponse response = mock(ContentResponse.class);
        when(response.getStatus()).thenReturn(status);
        when(response.getContentAsString()).thenReturn(content);
        return response;
    }
}
