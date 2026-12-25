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
import java.nio.file.Path;
import java.time.Clock;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.io.http.auth.AuthorizationCompleter;
import org.openhab.core.io.http.auth.ExternalLoginProvider;
import org.openhab.core.io.http.auth.ExternalLoginRequest;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.servlet.whiteboard.HttpWhiteboardConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Servlet;

/**
 * Offers the login at the provider for as long as the add-on has a usable configuration.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = OidcService.class, configurationPid = "org.openhab.oidc", property = Constants.SERVICE_PID
        + "=org.openhab.oidc")
@ConfigurableService(category = "io", label = "OpenID Connect Login", description_uri = "io:oidc")
public class OidcService {

    private static final Path KEY_FILE = Path.of("secrets", "oidc_client_key.json");
    private static final String STORAGE_NAME = "org.openhab.io.oidc.accounts";

    private final Logger logger = LoggerFactory.getLogger(OidcService.class);

    private final BundleContext bundleContext;
    private final UserRegistry userRegistry;
    private final AuthorizationCompleter authorizationCompleter;
    private final HttpClientFactory httpClientFactory;
    private final UserMapper userMapper;

    private OidcConfiguration config = OidcConfiguration.from(Map.of());
    private @Nullable ClientKey clientKey;
    private @Nullable ServiceRegistration<ExternalLoginProvider> providerRegistration;
    private @Nullable ServiceRegistration<Servlet> servletRegistration;

    @Activate
    public OidcService(BundleContext bundleContext, @Reference UserRegistry userRegistry,
            @Reference AuthorizationCompleter authorizationCompleter, @Reference HttpClientFactory httpClientFactory,
            @Reference StorageService storageService, Map<String, Object> properties) {
        this.bundleContext = bundleContext;
        this.userRegistry = userRegistry;
        this.authorizationCompleter = authorizationCompleter;
        this.httpClientFactory = httpClientFactory;
        userMapper = new UserMapper(userRegistry,
                storageService.getStorage(STORAGE_NAME, OidcService.class.getClassLoader()));
        userMapper.removeStaleLinks();
        userRegistry.addRegistryChangeListener(userMapper);
        configure(properties);
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        unregister();
        configure(properties);
    }

    @Deactivate
    protected void deactivate() {
        unregister();
        userRegistry.removeRegistryChangeListener(userMapper);
    }

    private synchronized void configure(Map<String, Object> properties) {
        OidcConfiguration newConfig = OidcConfiguration.from(properties);
        config = newConfig;
        ClientKey key;
        try {
            key = ClientKey.loadOrCreate(Path.of(OpenHAB.getUserDataFolder()).resolve(KEY_FILE));
            clientKey = key;
        } catch (IOException e) {
            logger.error("The login through the identity provider is off, because the client key is not usable: {}",
                    e.getMessage());
            return;
        }
        if (newConfig.isEmpty()) {
            logger.info("The login through an identity provider is not configured yet");
            return;
        }
        String problem = newConfig.findProblem();
        if (problem != null) {
            logger.warn("The login through the identity provider is off: {}", problem);
            return;
        }

        LoginFlow<ExternalLoginRequest> loginFlow = new LoginFlow<>(
                new OidcClient(httpClientFactory.getCommonHttpClient(), newConfig, key), newConfig, Clock.systemUTC());
        OidcLoginProvider provider = new OidcLoginProvider(newConfig, loginFlow, userMapper, authorizationCompleter);

        Dictionary<String, Object> servletProperties = new Hashtable<>();
        servletProperties.put(HttpWhiteboardConstants.HTTP_WHITEBOARD_SERVLET_NAME, "oidc-login");
        servletProperties.put(HttpWhiteboardConstants.HTTP_WHITEBOARD_SERVLET_PATTERN,
                new String[] { OidcServlet.CALLBACK_PATH, OidcServlet.KEY_SET_PATH });
        servletRegistration = bundleContext.registerService(Servlet.class, new OidcServlet(provider, key),
                servletProperties);
        providerRegistration = bundleContext.registerService(ExternalLoginProvider.class, provider, null);
    }

    private synchronized void unregister() {
        ServiceRegistration<ExternalLoginProvider> provider = providerRegistration;
        if (provider != null) {
            provider.unregister();
            providerRegistration = null;
        }
        ServiceRegistration<Servlet> servlet = servletRegistration;
        if (servlet != null) {
            servlet.unregister();
            servletRegistration = null;
        }
    }

    UserMapper getUserMapper() {
        return userMapper;
    }

    synchronized String getIssuer() {
        return config.issuer();
    }

    synchronized @Nullable String getPublicKeySet() {
        ClientKey key = clientKey;
        return key == null ? null : key.getPublicKeySet();
    }
}
