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

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.storage.Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds or creates the openHAB user for an account at the provider, and keeps its roles up to date.
 * <p>
 * An account is identified by the issuer and the subject, because its name can change and can later be given to someone
 * else. The link between account and user is kept in a storage of this add-on.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class UserMapper implements RegistryChangeListener<User> {

    private static final int MAX_NAME_LENGTH = 100;

    private final Logger logger = LoggerFactory.getLogger(UserMapper.class);

    private final UserRegistry userRegistry;
    private final Storage<String> links;

    /**
     * @param links the user name for each account
     */
    public UserMapper(UserRegistry userRegistry, Storage<String> links) {
        this.userRegistry = userRegistry;
        this.links = links;
    }

    /**
     * Gets the user for a validated ID token.
     *
     * @throws OidcException if the account may not use openHAB
     */
    public synchronized User getUser(JwtClaims claims, OidcConfiguration config) throws OidcException {
        String account = accountKey(config.issuer(), getSubject(claims));
        Set<String> roles = getRoles(claims, config);
        String linkedName = links.get(account);
        ManagedUser user = linkedName != null && userRegistry.get(linkedName) instanceof ManagedUser managedUser
                ? managedUser
                : null;

        if (roles.isEmpty()) {
            if (user != null && !user.getRoles().isEmpty()) {
                logger.info("User {} lost all roles at the identity provider and is signed out", user.getName());
                user.setRoles(new HashSet<>());
                userRegistry.update(user);
                userRegistry.clearSessions(user);
            }
            throw new OidcException(NOT_PERMITTED,
                    "No value of the claim '" + config.roleClaim() + "' is listed in 'adminValues' or 'userValues'");
        }
        if (user == null) {
            return createUser(getUserName(claims, config), account, roles, config);
        }
        if (!roles.equals(user.getRoles())) {
            user.setRoles(new HashSet<>(roles));
            userRegistry.update(user);
        }
        return user;
    }

    private User createUser(String name, String account, Set<String> roles, OidcConfiguration config)
            throws OidcException {
        if (userRegistry.get(name) != null) {
            // Otherwise an account that is called "admin" at the provider would take over the local administrator.
            throw new OidcException(NOT_PERMITTED, "The openHAB user '" + name
                    + "' already exists. If it belongs to this account, link the two with the console command 'openhab:oidc link'");
        }
        if (!config.createUsers()) {
            throw new OidcException(NOT_PERMITTED,
                    "There is no openHAB user for this account, and 'createUsers' is off");
        }
        // nobody knows this password, so the user can only sign in at the provider
        byte[] password = new byte[32];
        new SecureRandom().nextBytes(password);
        User user = userRegistry.register(name, Base64.getEncoder().encodeToString(password), roles);
        links.put(account, name);
        logger.info("Created user {} at the first login through the identity provider", name);
        return user;
    }

    /**
     * Links an existing user to an account at the provider.
     *
     * @throws IllegalArgumentException if the user does not exist or either side is linked already
     */
    public synchronized void link(String userName, String issuer, String subject) {
        if (!(userRegistry.get(userName) instanceof ManagedUser)) {
            throw new IllegalArgumentException("There is no user '" + userName + "'.");
        }
        String account = accountKey(issuer, subject);
        String linkedName = links.get(account);
        if (linkedName != null) {
            throw new IllegalArgumentException("This account is already linked to user '" + linkedName + "'.");
        }
        if (getLinks().containsValue(userName)) {
            throw new IllegalArgumentException("User '" + userName + "' is already linked to another account.");
        }
        links.put(account, userName);
    }

    /**
     * Removes the link of a user. The user itself stays, but cannot sign in through the provider any more.
     *
     * @return true if there was a link
     */
    public synchronized boolean unlink(String userName) {
        List<String> accounts = links.getKeys().stream().filter(account -> userName.equals(links.get(account)))
                .toList();
        accounts.forEach(links::remove);
        return !accounts.isEmpty();
    }

    /**
     * Gets the user name for each account.
     */
    public synchronized Map<String, String> getLinks() {
        Map<String, String> result = new TreeMap<>();
        for (String account : links.getKeys()) {
            String name = links.get(account);
            if (name != null) {
                result.put(account, name);
            }
        }
        return result;
    }

    /**
     * Forgets users that were removed while this add-on was not running, so that a new user with the same name does not
     * inherit the link.
     */
    public void removeStaleLinks() {
        Set.copyOf(getLinks().values()).stream().filter(name -> userRegistry.get(name) == null).forEach(this::unlink);
    }

    @Override
    public void added(User element) {
    }

    @Override
    public void removed(User element) {
        unlink(element.getName());
    }

    @Override
    public void updated(User oldElement, User element) {
    }

    private static String accountKey(String issuer, String subject) {
        return issuer + "|" + subject;
    }

    private static String getSubject(JwtClaims claims) throws OidcException {
        try {
            return claims.getSubject();
        } catch (MalformedClaimException e) {
            throw new OidcException(PROVIDER_FAILURE, "The subject of the ID token is malformed");
        }
    }

    private static String getUserName(JwtClaims claims, OidcConfiguration config) throws OidcException {
        if (findClaim(claims.getClaimsMap(), config.usernameClaim()) instanceof String name && !name.isBlank()
                && name.length() <= MAX_NAME_LENGTH && name.equals(name.strip())
                && name.chars().noneMatch(Character::isISOControl)) {
            return name;
        }
        throw new OidcException(NOT_PERMITTED,
                "The claim '" + config.usernameClaim() + "' does not contain a usable user name");
    }

    private static Set<String> getRoles(JwtClaims claims, OidcConfiguration config) {
        Object claim = findClaim(claims.getClaimsMap(), config.roleClaim());
        List<String> values = claim instanceof Collection<?> collection
                ? collection.stream().filter(Objects::nonNull).map(Object::toString).toList()
                : claim instanceof String text ? List.of(text) : List.of();
        Set<String> roles = new HashSet<>();
        if (values.stream().anyMatch(config.adminValues()::contains)) {
            roles.add(Role.ADMIN);
        }
        if (values.stream().anyMatch(config.userValues()::contains)) {
            roles.add(Role.USER);
        }
        return roles;
    }

    /**
     * Gets a claim by its name, or by a dotted path to a nested value, such as "realm_access.roles".
     */
    private static @Nullable Object findClaim(Map<String, Object> claims, String path) {
        if (claims.containsKey(path)) {
            return claims.get(path);
        }
        Object current = claims;
        for (String name : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(name);
        }
        return current;
    }
}
