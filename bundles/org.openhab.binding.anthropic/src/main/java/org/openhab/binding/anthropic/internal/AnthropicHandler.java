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

import static org.openhab.binding.anthropic.internal.AnthropicBindingConstants.*;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.openhab.binding.anthropic.internal.action.AnthropicActions;
import org.openhab.binding.anthropic.internal.api.AnthropicApiClient;
import org.openhab.binding.anthropic.internal.api.AnthropicApiException;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicModel;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;
import org.openhab.binding.anthropic.internal.hli.AnthropicHLIService;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.types.Command;
import org.openhab.core.voice.text.HumanLanguageInterpreter;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link AnthropicHandler} manages the Anthropic account Thing and handles commands sent to its chat channels.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicHandler extends BaseThingHandler {
    private final Logger logger = LoggerFactory.getLogger(AnthropicHandler.class);

    private final HttpClient httpClient;
    private volatile @Nullable AnthropicConfiguration config;
    private volatile @Nullable AnthropicApiClient apiClient;
    private volatile List<AnthropicModel> models = List.of();
    private @Nullable ScheduledFuture<?> initFuture;
    private final TranslationProvider i18nProvider;
    private final ItemRegistry itemRegistry;
    private final BundleContext bundleContext;
    private @Nullable ServiceRegistration<?> interpreterRegistration;

    public AnthropicHandler(Thing thing, HttpClientFactory httpClientFactory, TranslationProvider i18nProvider,
            ItemRegistry itemRegistry, BundleContext bundleContext) {
        super(thing);
        this.httpClient = httpClientFactory.getCommonHttpClient();
        this.i18nProvider = i18nProvider;
        this.itemRegistry = itemRegistry;
        this.bundleContext = bundleContext;
    }

    public @Nullable AnthropicConfiguration getAnthropicConfiguration() {
        return config;
    }

    public @Nullable AnthropicApiClient getApiClient() {
        return apiClient;
    }

    public List<AnthropicModel> getModels() {
        return models;
    }

    /**
     * Builds the request settings from the Thing configuration, overridden by any non-null argument.
     */
    public AnthropicApiClient.Settings getSettings(@Nullable String model, @Nullable String effort,
            @Nullable Integer maxTokens, @Nullable Integer requestTimeout) {
        AnthropicConfiguration c = config;
        if (c == null) {
            c = new AnthropicConfiguration();
        }
        String resolvedModel = model != null && !model.isBlank() ? model
                : (c.model.isBlank() ? DEFAULT_MODEL : c.model);
        String resolvedEffort = effort != null && !effort.isBlank() ? effort : c.effort;
        int resolvedMaxTokens = maxTokens != null && maxTokens > 0 ? maxTokens : c.maxTokens;
        int resolvedTimeout = requestTimeout != null && requestTimeout > 0 ? requestTimeout : c.requestTimeout;
        return new AnthropicApiClient.Settings(resolvedModel, resolvedMaxTokens, resolvedEffort, c.thinking,
                c.refusalFallback, resolvedTimeout);
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        Channel channel = getThing().getChannel(channelUID);
        if (channel == null || !CHANNEL_TYPE_UID_CHAT.equals(channel.getChannelTypeUID())
                || !(command instanceof StringType prompt)) {
            return;
        }
        AnthropicApiClient client = apiClient;
        if (client == null) {
            return;
        }
        AnthropicChannelConfiguration channelConfig = channel.getConfiguration()
                .as(AnthropicChannelConfiguration.class);
        String systemMessage = channelConfig.systemMessage;
        if (systemMessage == null || systemMessage.isBlank()) {
            systemMessage = DEFAULT_SYSTEM_MESSAGE;
        }
        AnthropicApiClient.Settings settings = getSettings(channelConfig.model, channelConfig.effort,
                channelConfig.maxTokens, null);
        try {
            AnthropicResponse response = client.sendPrompt(prompt.toFullString(), systemMessage, settings);
            String text = response.getText();
            if (text != null) {
                updateState(channelUID, new StringType(text));
            } else {
                logger.debug("Response without text (stop reason {})", response.stopReason());
            }
            reportRequestResult(null);
        } catch (AnthropicApiException e) {
            logger.debug("Request to Anthropic failed: {}", e.getMessage(), e);
            reportRequestResult(e);
        }
    }

    /**
     * Updates the Thing status after a request to the API, so that errors that only show up when a message is sent
     * (such as an exhausted credit balance) are visible on the Thing, and a later successful request restores it.
     *
     * @param error the error of the request, or {@code null} if it succeeded
     */
    public void reportRequestResult(@Nullable AnthropicApiException error) {
        if (error == null) {
            updateStatus(ThingStatus.ONLINE);
        } else if (error.isAuthenticationError()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, error.getMessage());
        } else {
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, error.getMessage());
        }
    }

    @Override
    public void initialize() {
        cancelInit();
        registerInterpreter();
        AnthropicConfiguration c = getConfigAs(AnthropicConfiguration.class);
        config = c;
        if (c.apiKey.isBlank()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.configuration-error");
            return;
        }
        if (c.requestTimeout <= 0) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.request-timeout-error");
            return;
        }
        AnthropicApiClient client = new AnthropicApiClient(httpClient, c.apiKey);
        apiClient = client;
        updateStatus(ThingStatus.UNKNOWN);

        initFuture = scheduler.schedule(() -> {
            try {
                List<AnthropicModel> fetched = List.copyOf(client.fetchModels(c.requestTimeout));
                // the Thing may have been re-initialized or disposed while the request was running
                if (client.equals(apiClient)) {
                    models = fetched;
                    updateStatus(ThingStatus.ONLINE);
                }
            } catch (AnthropicApiException e) {
                logger.debug("Fetching models failed: {}", e.getMessage(), e);
                if (client.equals(apiClient)) {
                    reportRequestResult(e);
                }
            }
        }, 0, TimeUnit.SECONDS);
    }

    @Override
    public void dispose() {
        cancelInit();
        unregisterInterpreter();
        apiClient = null;
        super.dispose();
    }

    /**
     * Registers this account's human language interpreter, so that it can be chosen in the voice settings.
     * <p>
     * The handler registers it itself rather than through {@link #getServices()}: openHAB binds a
     * {@code ThingHandlerService} that is also a component to the handler only if the component is registered before
     * the handler initializes, which is not guaranteed after a restart.
     */
    private synchronized void registerInterpreter() {
        if (interpreterRegistration == null) {
            interpreterRegistration = bundleContext.registerService(HumanLanguageInterpreter.class,
                    new AnthropicHLIService(this, i18nProvider, itemRegistry, bundleContext.getBundle()), null);
        }
    }

    private synchronized void unregisterInterpreter() {
        ServiceRegistration<?> registration = interpreterRegistration;
        interpreterRegistration = null;
        if (registration != null) {
            try {
                registration.unregister();
            } catch (IllegalStateException e) {
                // already unregistered because the bundle is stopping
            }
        }
    }

    private void cancelInit() {
        ScheduledFuture<?> future = initFuture;
        if (future != null) {
            future.cancel(true);
            initFuture = null;
        }
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return List.of(AnthropicModelOptionProvider.class, AnthropicActions.class);
    }

    /**
     * Fires an event on the status trigger channel, for example {@link AnthropicBindingConstants#EVENT_THINKING}.
     */
    public void triggerStatus(String event) {
        triggerChannel(new ChannelUID(getThing().getUID(), CHANNEL_STATUS), event);
    }
}
