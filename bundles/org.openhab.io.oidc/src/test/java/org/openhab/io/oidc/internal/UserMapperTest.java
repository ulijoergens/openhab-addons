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

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.test.storage.VolatileStorage;
import org.openhab.io.oidc.internal.OidcException.Reason;

/**
 * Tests which openHAB user and which roles an account at the provider gets.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class UserMapperTest {

    private final Map<String, User> users = new HashMap<>();
    private final UserRegistry userRegistry = mock(UserRegistry.class);
    private final UserMapper mapper = new UserMapper(userRegistry, new VolatileStorage<>());
    private final OidcConfiguration config = TestProvider.config(Map.of());

    @BeforeEach
    public void setUp() {
        when(userRegistry.get(anyString())).thenAnswer(call -> users.get(call.getArgument(0)));
        when(userRegistry.register(anyString(), anyString(), anySet())).thenAnswer(call -> {
            ManagedUser user = addUser(call.getArgument(0));
            user.setRoles(new HashSet<>(call.<Set<String>> getArgument(2)));
            return user;
        });
    }

    private ManagedUser addUser(String name) {
        ManagedUser user = new ManagedUser(name, "salt", "hash");
        users.put(name, user);
        return user;
    }

    private static JwtClaims claims(String subject, String name, String... groups) {
        JwtClaims claims = new JwtClaims();
        claims.setSubject(subject);
        claims.setStringClaim("preferred_username", name);
        claims.setStringListClaim("groups", groups);
        return claims;
    }

    private void assertNotPermitted(JwtClaims claims, OidcConfiguration configuration) {
        assertEquals(Reason.NOT_PERMITTED,
                assertThrows(OidcException.class, () -> mapper.getUser(claims, configuration)).getReason());
    }

    @Test
    public void firstLoginCreatesTheUserAndLaterLoginsUpdateTheRoles() throws Exception {
        User bob = mapper.getUser(claims("1", "bob", "openhab-users", "unrelated"), config);
        assertEquals("bob", bob.getName());
        assertEquals(Set.of(Role.USER), bob.getRoles());

        // the account is still the same after it was renamed
        assertSame(bob, mapper.getUser(claims("1", "robert", "openhab-admins"), config));
        assertEquals(Set.of(Role.ADMIN), bob.getRoles());
        verify(userRegistry).update(bob);
        verify(userRegistry, times(1)).register(any(), any(), any());
    }

    @Test
    public void accountCannotTakeOverAnExistingUser() throws Exception {
        ManagedUser admin = addUser("admin");
        assertNotPermitted(claims("1", "admin", "openhab-admins"), config);

        mapper.link("admin", TestProvider.ISSUER, "1");
        assertSame(admin, mapper.getUser(claims("1", "admin", "openhab-admins"), config));
        assertNotPermitted(claims("2", "admin", "openhab-admins"), config);
        assertThrows(IllegalArgumentException.class, () -> mapper.link("admin", TestProvider.ISSUER, "2"));
        assertThrows(IllegalArgumentException.class, () -> mapper.link("nobody", TestProvider.ISSUER, "3"));
    }

    @Test
    public void sameSubjectAtAnotherProviderIsAnotherAccount() throws Exception {
        mapper.getUser(claims("1", "bob", "openhab-users"), config);
        assertNotPermitted(claims("1", "bob", "openhab-users"),
                TestProvider.config(Map.of("issuer", "https://other.example.org")));
    }

    @Test
    public void accountWithoutMatchingRoleIsRefusedAndSignedOut() throws Exception {
        assertNotPermitted(claims("1", "bob", "unrelated"), config);
        verify(userRegistry, never()).register(any(), any(), any());

        User bob = mapper.getUser(claims("1", "bob", "openhab-users"), config);
        assertNotPermitted(claims("1", "bob"), config);
        assertEquals(Set.of(), bob.getRoles());
        verify(userRegistry).clearSessions(bob);
    }

    @Test
    public void usersAreOnlyCreatedIfConfigured() {
        assertNotPermitted(claims("1", "bob", "openhab-users"), TestProvider.config(Map.of("createUsers", false)));
        assertNotPermitted(claims("1", " ", "openhab-users"), config);
        assertNotPermitted(claims("1", "bob\n", "openhab-users"), config);
    }

    @Test
    public void linkDoesNotSurviveTheUser() throws Exception {
        User bob = mapper.getUser(claims("1", "bob", "openhab-users"), config);
        users.remove("bob");
        mapper.removed(bob);
        addUser("bob");
        assertNotPermitted(claims("1", "bob", "openhab-users"), config);

        mapper.link("bob", TestProvider.ISSUER, "1");
        users.remove("bob");
        mapper.removeStaleLinks();
        assertEquals(Map.of(), mapper.getLinks());
    }

    @Test
    public void nestedRoleClaimIsFound() throws Exception {
        JwtClaims claims = claims("1", "bob");
        claims.setClaim("realm_access", Map.of("roles", List.of("admin")));
        User bob = mapper.getUser(claims,
                TestProvider.config(Map.of("roleClaim", "realm_access.roles", "adminValues", "admin, other")));
        assertEquals(Set.of(Role.ADMIN), bob.getRoles());
    }

    @Test
    public void unusableConfigurationIsDetected() {
        assertNull(config.findProblem());
        assertTrue(OidcConfiguration.from(Map.of()).isEmpty());
        for (Map<String, Object> change : List.<Map<String, Object>> of(Map.of("issuer", "http://kc.example.org"),
                Map.of("clientId", " "), Map.of("redirectUri", "https://openhab.example.org"),
                Map.of("adminValues", List.of(), "userValues", ""))) {
            assertNotNull(TestProvider.config(change).findProblem());
        }
    }
}
