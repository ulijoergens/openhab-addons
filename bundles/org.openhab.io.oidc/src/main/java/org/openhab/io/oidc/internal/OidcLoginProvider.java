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

import java.net.URI;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.io.http.auth.AuthorizationCompleter;
import org.openhab.core.io.http.auth.ExternalLoginProvider;
import org.openhab.core.io.http.auth.ExternalLoginRequest;
import org.openhab.io.oidc.internal.LoginFlow.CompletedLogin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Connects the login at the provider with the login page of openHAB. This is the only class that uses the extension
 * points for external logins, so that a change of these only affects this class.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class OidcLoginProvider implements ExternalLoginProvider, OidcServlet.CallbackHandler {

    private final OidcConfiguration config;
    private final LoginFlow<ExternalLoginRequest> loginFlow;
    private final UserMapper userMapper;
    private final AuthorizationCompleter authorizationCompleter;

    public OidcLoginProvider(OidcConfiguration config, LoginFlow<ExternalLoginRequest> loginFlow, UserMapper userMapper,
            AuthorizationCompleter authorizationCompleter) {
        this.config = config;
        this.loginFlow = loginFlow;
        this.userMapper = userMapper;
        this.authorizationCompleter = authorizationCompleter;
    }

    @Override
    public String getId() {
        return "oidc";
    }

    @Override
    public String getDisplayName() {
        return config.providerName();
    }

    @Override
    public URI startLogin(ExternalLoginRequest loginRequest, HttpServletRequest request, HttpServletResponse response)
            throws AuthenticationException {
        try {
            return loginFlow.start(loginRequest, response);
        } catch (OidcException e) {
            throw new AuthenticationException(String.valueOf(e.getMessage()), e);
        }
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response)
            throws OidcException, AuthenticationException {
        CompletedLogin<ExternalLoginRequest> login = loginFlow.finish(request);
        authorizationCompleter.complete(login.context(), userMapper.getUser(login.claims(), config), response);
    }
}
