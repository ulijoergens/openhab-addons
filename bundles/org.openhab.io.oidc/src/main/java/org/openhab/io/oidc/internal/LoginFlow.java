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

import static org.openhab.io.oidc.internal.OidcException.Reason.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jose4j.jwt.JwtClaims;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Leads a browser to the provider and back, and makes sure that a response belongs to a login that was started in the
 * same browser.
 *
 * @param <T> what has to be known again when the user comes back
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class LoginFlow<T> {

    static final String COOKIE_NAME = "OPENHAB-OIDC-LOGIN";
    static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(10);
    // logins can be started without an account, so their number has to be limited
    static final int MAX_PENDING_LOGINS = 500;

    /**
     * A login that has succeeded at the provider.
     */
    public record CompletedLogin<T>(T context, JwtClaims claims) {
    }

    private record PendingLogin<T>(T context, String browserKey, String nonce, String codeVerifier, Instant started) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OidcClient client;
    private final String issuer;
    private final boolean secureCookie;
    private final Clock clock;
    private final Map<String, PendingLogin<T>> pendingLogins = new LinkedHashMap<>();

    public LoginFlow(OidcClient client, OidcConfiguration config, Clock clock) {
        this.client = client;
        this.issuer = config.issuer();
        this.secureCookie = config.redirectUri().toLowerCase(Locale.ROOT).startsWith("https:");
        this.clock = clock;
    }

    /**
     * Starts a login and binds it to the browser with a cookie.
     *
     * @return the address where the user signs in
     */
    public URI start(T context, HttpServletResponse response) throws OidcException {
        String state = randomValue();
        String browserKey = randomValue();
        String nonce = randomValue();
        String codeVerifier = randomValue();
        URI authorizationUri = client.createAuthorizationUri(state, nonce, challengeFor(codeVerifier));
        synchronized (pendingLogins) {
            removeExpiredLogins();
            if (pendingLogins.size() >= MAX_PENDING_LOGINS) {
                pendingLogins.remove(pendingLogins.keySet().iterator().next());
            }
            pendingLogins.put(state, new PendingLogin<>(context, browserKey, nonce, codeVerifier, clock.instant()));
        }
        // "Lax" is needed, because the browser comes back from another site
        response.addHeader("Set-Cookie",
                COOKIE_NAME + "=" + browserKey + "; Path=" + OidcServlet.CALLBACK_PATH + "; Max-Age="
                        + LOGIN_TIMEOUT.toSeconds() + "; HttpOnly; SameSite=Lax" + (secureCookie ? "; Secure" : ""));
        return authorizationUri;
    }

    /**
     * Handles the return of the browser from the provider.
     */
    public CompletedLogin<T> finish(HttpServletRequest request) throws OidcException {
        PendingLogin<T> login = takePendingLogin(request.getParameter("state"), request.getCookies());
        String statedIssuer = request.getParameter("iss");
        if (statedIssuer != null && !statedIssuer.equals(issuer)) {
            throw new OidcException(PROVIDER_FAILURE, "The response comes from another provider");
        }
        String error = request.getParameter("error");
        if (error != null) {
            throw new OidcException(REFUSED_BY_PROVIDER,
                    "The provider ended the login: " + OidcServlet.printable(error));
        }
        String code = request.getParameter("code");
        if (code == null || code.isEmpty()) {
            throw new OidcException(PROVIDER_FAILURE, "The provider sent no code");
        }
        return new CompletedLogin<>(login.context(), client.redeemCode(code, login.codeVerifier(), login.nonce()));
    }

    private PendingLogin<T> takePendingLogin(@Nullable String state, Cookie @Nullable [] cookies) throws OidcException {
        synchronized (pendingLogins) {
            removeExpiredLogins();
            PendingLogin<T> login = state == null ? null : pendingLogins.get(state);
            if (login == null) {
                throw new OidcException(LOGIN_EXPIRED, "No login is waiting for this response");
            }
            if (!hasBrowserKey(cookies, login.browserKey())) {
                throw new OidcException(LOGIN_EXPIRED,
                        "The login was not started in this browser, or not under the address in 'redirectUri'");
            }
            pendingLogins.remove(state);
            return login;
        }
    }

    private static boolean hasBrowserKey(Cookie @Nullable [] cookies, String browserKey) {
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName()) && cookie.getValue() != null
                        && MessageDigest.isEqual(cookie.getValue().getBytes(StandardCharsets.UTF_8),
                                browserKey.getBytes(StandardCharsets.UTF_8))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void removeExpiredLogins() {
        Instant oldest = clock.instant().minus(LOGIN_TIMEOUT);
        pendingLogins.values().removeIf(login -> login.started().isBefore(oldest));
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String challengeFor(String codeVerifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(codeVerifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform supports SHA-256", e);
        }
    }
}
