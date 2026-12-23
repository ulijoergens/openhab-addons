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
package org.openhab.binding.anthropic.internal;

import static org.openhab.binding.anthropic.internal.AnthropicBindingConstants.THING_TYPE_ACCOUNT;

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link AnthropicHandlerFactory} is responsible for creating things and thing handlers.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(configurationPid = "binding.anthropic", service = ThingHandlerFactory.class)
public class AnthropicHandlerFactory extends BaseThingHandlerFactory {

    private static final Set<ThingTypeUID> SUPPORTED_THING_TYPES_UIDS = Set.of(THING_TYPE_ACCOUNT);
    private final HttpClientFactory httpClientFactory;
    private final TranslationProvider i18nProvider;
    private final ItemRegistry itemRegistry;

    @Activate
    public AnthropicHandlerFactory(@Reference HttpClientFactory httpClientFactory,
            @Reference TranslationProvider i18nProvider, @Reference ItemRegistry itemRegistry) {
        this.httpClientFactory = httpClientFactory;
        this.i18nProvider = i18nProvider;
        this.itemRegistry = itemRegistry;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID thingTypeUID) {
        return SUPPORTED_THING_TYPES_UIDS.contains(thingTypeUID);
    }

    @Override
    protected @Nullable ThingHandler createHandler(Thing thing) {
        if (THING_TYPE_ACCOUNT.equals(thing.getThingTypeUID())) {
            return new AnthropicHandler(thing, httpClientFactory, i18nProvider, itemRegistry, bundleContext);
        }
        return null;
    }
}
