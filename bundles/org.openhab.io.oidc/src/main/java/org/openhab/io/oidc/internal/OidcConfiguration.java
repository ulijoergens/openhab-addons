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
import java.net.URISyntaxException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The configuration of the login at the identity provider.
 *
 * @param issuer the issuer URL of the provider, exactly as the provider states it
 * @param clientId the client ID of openHAB at the provider
 * @param providerName the name on the login button
 * @param redirectUri the address of the callback of this add-on, as the browser reaches it
 * @param scopes scopes to request in addition to "openid"
 * @param usernameClaim the claim with the name for a new openHAB user
 * @param roleClaim the claim with the roles or groups of the user
 * @param adminValues values of the role claim that make the user an administrator
 * @param userValues values of the role claim that make the user a regular user
 * @param createUsers whether an openHAB user is created at the first login
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public record OidcConfiguration(String issuer, String clientId, String providerName, String redirectUri,
        List<String> scopes, String usernameClaim, String roleClaim, List<String> adminValues, List<String> userValues,
        boolean createUsers) {

    public static OidcConfiguration from(Map<String, Object> properties) {
        return new OidcConfiguration(text(properties, "issuer", ""), text(properties, "clientId", ""),
                text(properties, "providerName", "Identity provider"), text(properties, "redirectUri", ""),
                list(properties, "scopes"), text(properties, "usernameClaim", "preferred_username"),
                text(properties, "roleClaim", "groups"), list(properties, "adminValues"),
                list(properties, "userValues"), Boolean.parseBoolean(text(properties, "createUsers", "true")));
    }

    /**
     * Checks whether the mandatory settings have been made at all.
     *
     * @return true if the add-on has not been set up yet
     */
    public boolean isEmpty() {
        return issuer.isEmpty() && clientId.isEmpty() && redirectUri.isEmpty();
    }

    /**
     * Checks the configuration.
     *
     * @return a description of the first problem, or null if the configuration can be used
     */
    public @Nullable String findProblem() {
        if (!isAbsolute(issuer, "https")) {
            return "'issuer' has to be an https URL";
        }
        if (clientId.isEmpty()) {
            return "'clientId' is missing";
        }
        if (!isAbsolute(redirectUri, "https") && !isAbsolute(redirectUri, "http")) {
            return "'redirectUri' has to be an http or https URL";
        }
        if (!redirectUri.endsWith(OidcServlet.CALLBACK_PATH)) {
            return "'redirectUri' has to end with " + OidcServlet.CALLBACK_PATH;
        }
        if (adminValues.isEmpty() && userValues.isEmpty()) {
            return "'adminValues' and 'userValues' are both empty, so nobody could sign in";
        }
        return null;
    }

    private static boolean isAbsolute(String value, String scheme) {
        try {
            URI uri = new URI(value);
            return scheme.equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String text(Map<String, Object> properties, String key, String defaultValue) {
        Object value = properties.get(key);
        String text = value == null ? "" : value.toString().strip();
        return text.isEmpty() ? defaultValue : text;
    }

    // a list from a file in the services folder can arrive as one text with commas
    private static List<String> list(Map<String, Object> properties, String key) {
        Object value = properties.get(key);
        Stream<?> values = value instanceof Collection<?> collection ? collection.stream()
                : value == null ? Stream.empty() : Stream.of(value.toString().split(","));
        return values.filter(Objects::nonNull).map(entry -> entry.toString().strip()).filter(entry -> !entry.isEmpty())
                .toList();
    }
}
