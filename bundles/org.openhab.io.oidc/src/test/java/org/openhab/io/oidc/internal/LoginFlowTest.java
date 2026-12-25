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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.io.oidc.internal.OidcException.Reason.*;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openhab.io.oidc.internal.LoginFlow.CompletedLogin;
import org.openhab.io.oidc.internal.OidcException.Reason;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tests a login from the start to the validated claims, against a stand-in for the provider.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class LoginFlowTest {

    private final TestProvider provider = new TestProvider();
    private final Clock clock = mock(Clock.class);
    private @TempDir @NonNullByDefault({}) Path folder;
    private @NonNullByDefault({}) ClientKey clientKey;
    private @NonNullByDefault({}) LoginFlow<String> loginFlow;
    private String cookie = "";

    @BeforeEach
    public void setUp() throws Exception {
        clientKey = ClientKey.loadOrCreate(folder.resolve("secrets/key.json"));
        when(clock.instant()).thenReturn(Instant.now());
        OidcConfiguration config = TestProvider.config(Map.of("scopes", "groups"));
        loginFlow = new LoginFlow<>(new OidcClient(provider.httpClient, config, clientKey), config, clock);
    }

    private URI start(String context) throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        URI uri = loginFlow.start(context, response);
        ArgumentCaptor<String> header = ArgumentCaptor.forClass(String.class);
        verify(response).addHeader(eq("Set-Cookie"), header.capture());
        assertTrue(
                header.getValue().endsWith("; Path=/auth/oidc/callback; Max-Age=600; HttpOnly; SameSite=Lax; Secure"));
        cookie = header.getValue().substring(header.getValue().indexOf('=') + 1, header.getValue().indexOf(';'));
        provider.signIn(uri);
        return uri;
    }

    private HttpServletRequest callback(URI authorizationUri, @Nullable String cookieValue) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("state")).thenReturn(TestProvider.query(authorizationUri).get("state"));
        when(request.getParameter("code")).thenReturn("the-code");
        when(request.getCookies()).thenReturn(cookieValue == null ? null
                : new Cookie[] { new Cookie("other", "x"), new Cookie(LoginFlow.COOKIE_NAME, cookieValue) });
        return request;
    }

    private void assertFails(Reason reason, HttpServletRequest request) {
        assertEquals(reason, assertThrows(OidcException.class, () -> loginFlow.finish(request)).getReason());
    }

    @Test
    public void loginSucceeds() throws Exception {
        URI uri = start("context");
        Map<String, String> query = TestProvider.query(uri);
        assertTrue(uri.toString().startsWith(TestProvider.ISSUER + "/auth?"));
        assertEquals("openid groups", query.get("scope"));
        assertEquals(TestProvider.REDIRECT_URI, query.get("redirect_uri"));
        assertEquals("S256", query.get("code_challenge_method"));

        CompletedLogin<String> login = loginFlow.finish(callback(uri, cookie));

        assertEquals("context", login.context());
        assertEquals("subject-1", login.claims().getSubject());
        assertEquals("the-code", provider.tokenRequest.get("code"));
        String verifier = provider.tokenRequest.get("code_verifier");
        assertNotNull(verifier);
        assertEquals(query.get("code_challenge"), LoginFlow.challengeFor(verifier));
        // the provider can verify the client with the published key
        JwtClaims assertion = new JwtConsumerBuilder()
                .setVerificationKey(new JsonWebKeySet(clientKey.getPublicKeySet()).getJsonWebKeys().getFirst().getKey())
                .setExpectedIssuer("openhab").setExpectedSubject("openhab").setExpectedAudience(TestProvider.ISSUER)
                .setRequireExpirationTime().setRequireJwtId().build()
                .processToClaims(provider.tokenRequest.get("client_assertion"));
        assertNotNull(assertion);
    }

    @Test
    public void responseIsAcceptedOnlyOnce() throws Exception {
        URI uri = start("context");
        loginFlow.finish(callback(uri, cookie));
        assertFails(LOGIN_EXPIRED, callback(uri, cookie));
    }

    @Test
    public void responseInAnotherBrowserIsRefused() throws Exception {
        URI uri = start("context");
        assertFails(LOGIN_EXPIRED, callback(uri, null));
        assertFails(LOGIN_EXPIRED, callback(uri, "guess"));
        // the rightful browser can still finish
        assertNotNull(loginFlow.finish(callback(uri, cookie)));
    }

    @Test
    public void loginExpires() throws Exception {
        URI uri = start("context");
        when(clock.instant()).thenReturn(Instant.now().plus(Duration.ofMinutes(11)));
        assertFails(LOGIN_EXPIRED, callback(uri, cookie));
    }

    @Test
    public void numberOfPendingLoginsIsLimited() throws Exception {
        URI first = start("first");
        String firstCookie = cookie;
        for (int i = 0; i < LoginFlow.MAX_PENDING_LOGINS; i++) {
            loginFlow.start("other", mock(HttpServletResponse.class));
        }
        assertFails(LOGIN_EXPIRED, callback(first, firstCookie));
    }

    @Test
    public void errorsOfTheProviderEndTheLogin() throws Exception {
        URI uri = start("context");
        HttpServletRequest cancelled = callback(uri, cookie);
        when(cancelled.getParameter("error")).thenReturn("access_denied\nfake log line");
        OidcException e = assertThrows(OidcException.class, () -> loginFlow.finish(cancelled));
        assertEquals(REFUSED_BY_PROVIDER, e.getReason());
        assertFalse(String.valueOf(e.getMessage()).contains("\n"));

        HttpServletRequest otherIssuer = callback(start("context"), cookie);
        when(otherIssuer.getParameter("iss")).thenReturn("https://evil.example.org");
        assertFails(PROVIDER_FAILURE, otherIssuer);

        URI refused = start("context");
        provider.tokenStatus = 400;
        assertFails(PROVIDER_FAILURE, callback(refused, cookie));
    }

    @Test
    public void unreachableOrWrongProviderCannotStartALogin() {
        provider.reachable = false;
        assertThrows(OidcException.class, () -> loginFlow.start("context", mock(HttpServletResponse.class)));
        provider.reachable = true;
        provider.metadata.put("issuer", "https://other.example.org");
        assertThrows(OidcException.class, () -> loginFlow.start("context", mock(HttpServletResponse.class)));
        provider.metadata.put("issuer", TestProvider.ISSUER);
        provider.metadata.put("token_endpoint", "http://kc.example.org/token");
        assertThrows(OidcException.class, () -> loginFlow.start("context", mock(HttpServletResponse.class)));
    }

    static Stream<Consumer<JwtClaims>> invalidClaims() {
        return Stream.of(claims -> claims.setIssuer("https://evil.example.org"), claims -> claims.setAudience("other"),
                claims -> claims.setAudience("openhab", "other"), claims -> claims.setStringClaim("azp", "other"),
                claims -> claims.setStringClaim("nonce", "other"), claims -> claims.unsetClaim("nonce"),
                claims -> claims.unsetClaim("sub"), claims -> claims.unsetClaim("exp"),
                claims -> claims.unsetClaim("iat"),
                claims -> claims.setExpirationTime(NumericDate.fromSeconds(Instant.now().getEpochSecond() - 60)),
                claims -> claims.setIssuedAt(NumericDate.fromSeconds(Instant.now().getEpochSecond() - 600)));
    }

    @ParameterizedTest
    @MethodSource("invalidClaims")
    public void invalidIdTokenIsRefused(Consumer<JwtClaims> change) throws Exception {
        URI uri = start("context");
        change.accept(provider.claims);
        assertFails(PROVIDER_FAILURE, callback(uri, cookie));
    }

    @Test
    public void severalAudiencesNeedTheAuthorizedParty() throws Exception {
        URI uri = start("context");
        provider.claims.setAudience(List.of("openhab", "other"));
        provider.claims.setStringClaim("azp", "openhab");
        assertNotNull(loginFlow.finish(callback(uri, cookie)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "none", "HS256" })
    public void unsafeAlgorithmIsRefused(String algorithm) throws Exception {
        URI uri = start("context");
        provider.algorithm = algorithm;
        assertFails(PROVIDER_FAILURE, callback(uri, cookie));
    }

    @Test
    public void unknownKeyIsRefusedWithoutFloodingTheProvider() throws Exception {
        loginFlow.finish(callback(start("context"), cookie));
        provider.key = TestProvider.createKey("key2");
        assertFails(PROVIDER_FAILURE, callback(start("context"), cookie));
        assertFails(PROVIDER_FAILURE, callback(start("context"), cookie));
        assertEquals(1, provider.keyRequests);
    }

    @Test
    public void clientKeyIsKeptAndPrivate() throws Exception {
        Path file = folder.resolve("secrets/key.json");
        assertEquals(clientKey.getPublicKeySet(), ClientKey.loadOrCreate(file).getPublicKeySet());
        assertFalse(clientKey.getPublicKeySet().contains("\"d\""));
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
        Files.writeString(file, "broken");
        assertThrows(java.io.IOException.class, () -> ClientKey.loadOrCreate(file));
        assertEquals("broken", Files.readString(file));
    }
}
