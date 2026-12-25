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
import java.io.Serial;
import java.nio.charset.StandardCharsets;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthenticationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Receives the browser when it comes back from the provider, and publishes the public key of openHAB.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class OidcServlet extends HttpServlet {

    static final String CALLBACK_PATH = "/auth/oidc/callback";
    static final String KEY_SET_PATH = "/auth/oidc/jwks";

    @Serial
    private static final long serialVersionUID = 1L;

    private static final int MAX_PRINTED_LENGTH = 200;

    /**
     * Finishes a login, including the response to the browser.
     */
    public interface CallbackHandler {
        void handle(HttpServletRequest request, HttpServletResponse response)
                throws OidcException, AuthenticationException;
    }

    private final transient Logger logger = LoggerFactory.getLogger(OidcServlet.class);

    private final transient CallbackHandler callbackHandler;
    private final transient ClientKey clientKey;

    public OidcServlet(CallbackHandler callbackHandler, ClientKey clientKey) {
        this.callbackHandler = callbackHandler;
        this.clientKey = clientKey;
    }

    @Override
    @NonNullByDefault({})
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (KEY_SET_PATH.equals(request.getServletPath())) {
            response.setContentType("application/json");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(clientKey.getPublicKeySet());
            return;
        }
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        try {
            callbackHandler.handle(request, response);
        } catch (OidcException e) {
            logger.warn("Login through the identity provider failed for {}: {}", request.getRemoteAddr(),
                    e.getMessage());
            logger.debug("Login through the identity provider failed", e);
            switch (e.getReason()) {
                case LOGIN_EXPIRED -> showError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "This login has expired or was started in another browser.");
                case REFUSED_BY_PROVIDER -> showError(response, HttpServletResponse.SC_FORBIDDEN,
                        "The login was cancelled or refused by the identity provider.");
                case PROVIDER_FAILURE -> showError(response, HttpServletResponse.SC_BAD_GATEWAY,
                        "The identity provider could not confirm the login. The openHAB log has the details.");
                case NOT_PERMITTED -> showError(response, HttpServletResponse.SC_FORBIDDEN,
                        "Your account may not use this openHAB. The openHAB log has the details.");
            }
        } catch (AuthenticationException e) {
            logger.warn("openHAB refused the user of the identity provider: {}", e.getMessage());
            showError(response, HttpServletResponse.SC_FORBIDDEN, "openHAB refused the login.");
        }
    }

    private static void showError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("text/html");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
        response.getWriter()
                .write("""
                        <!DOCTYPE html>
                        <html lang="en">
                        <head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>openHAB</title></head>
                        <body><h1>Login failed</h1><p>%s</p><p><a href="/">Back to openHAB</a></p></body>
                        </html>
                        """
                        .formatted(message));
    }

    /**
     * Prepares a text from outside for the log.
     */
    static String printable(String text) {
        String printable = text.replaceAll("[^\\x20-\\x7e]", "?");
        return printable.length() > MAX_PRINTED_LENGTH ? printable.substring(0, MAX_PRINTED_LENGTH) + "..." : printable;
    }
}
