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
package org.openhab.binding.anthropic.internal.action;

import static org.openhab.binding.anthropic.internal.AnthropicBindingConstants.DEFAULT_SYSTEM_MESSAGE;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.anthropic.internal.AnthropicHandler;
import org.openhab.binding.anthropic.internal.api.AnthropicApiClient;
import org.openhab.binding.anthropic.internal.api.AnthropicApiException;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;
import org.openhab.core.automation.annotation.ActionInput;
import org.openhab.core.automation.annotation.ActionOutput;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.openhab.core.thing.binding.ThingHandler;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ServiceScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link AnthropicActions} class provides Thing actions for the Anthropic binding.
 *
 * @author Uli Jörgens - Initial contribution
 */
@Component(scope = ServiceScope.PROTOTYPE, service = AnthropicActions.class)
@ThingActionsScope(name = "anthropic")
@NonNullByDefault
public class AnthropicActions implements ThingActions {

    private final Logger logger = LoggerFactory.getLogger(AnthropicActions.class);

    private @Nullable AnthropicHandler handler;

    @Override
    public void setThingHandler(@Nullable ThingHandler handler) {
        this.handler = handler instanceof AnthropicHandler anthropicHandler ? anthropicHandler : null;
    }

    @Override
    public @Nullable ThingHandler getThingHandler() {
        return handler;
    }

    public @Nullable String sendMessage(@Nullable String prompt) {
        return sendMessage(prompt, null, null, null, null, null);
    }

    public @Nullable String sendMessage(@Nullable String prompt, @Nullable String model) {
        return sendMessage(prompt, model, null, null, null, null);
    }

    @RuleAction(label = "@text/action.sendMessage.label", description = "@text/action.sendMessage.description")
    public @Nullable @ActionOutput(label = "@text/action.sendMessage.result.label", description = "@text/action.sendMessage.result.description", type = "java.lang.String") String sendMessage(
            @ActionInput(name = "prompt", label = "@text/action.sendMessage.prompt.label", description = "@text/action.sendMessage.prompt.description", type = "java.lang.String", required = true) @Nullable String prompt,
            @ActionInput(name = "model", label = "@text/action.sendMessage.model.label", description = "@text/action.sendMessage.model.description", type = "java.lang.String") @Nullable String model,
            @ActionInput(name = "systemMessage", label = "@text/action.sendMessage.systemMessage.label", description = "@text/action.sendMessage.systemMessage.description", type = "java.lang.String") @Nullable String systemMessage,
            @ActionInput(name = "effort", label = "@text/action.sendMessage.effort.label", description = "@text/action.sendMessage.effort.description", type = "java.lang.String") @Nullable String effort,
            @ActionInput(name = "maxTokens", label = "@text/action.sendMessage.maxTokens.label", description = "@text/action.sendMessage.maxTokens.description", type = "java.lang.Integer") @Nullable Integer maxTokens,
            @ActionInput(name = "requestTimeout", label = "@text/action.sendMessage.requestTimeout.label", description = "@text/action.sendMessage.requestTimeout.description", type = "java.lang.Integer") @Nullable Integer requestTimeout) {
        if (prompt == null || prompt.isBlank()) {
            logger.warn("Cannot send message: prompt is null or blank.");
            return null;
        }
        AnthropicHandler anthropicHandler = handler;
        AnthropicApiClient apiClient = anthropicHandler != null ? anthropicHandler.getApiClient() : null;
        if (anthropicHandler == null || apiClient == null) {
            logger.warn("Cannot send message: the Anthropic Thing is not initialized.");
            return null;
        }
        String resolvedSystemMessage = systemMessage != null && !systemMessage.isBlank() ? systemMessage
                : DEFAULT_SYSTEM_MESSAGE;
        try {
            AnthropicResponse response = apiClient.sendPrompt(prompt, resolvedSystemMessage,
                    anthropicHandler.getSettings(model, effort, maxTokens, requestTimeout));
            String text = response.getText();
            if (text == null) {
                logger.debug("Response without text (stop reason {})", response.stopReason());
            }
            return text;
        } catch (AnthropicApiException e) {
            logger.debug("Request to Anthropic via action failed: {}", e.getMessage(), e);
            return null;
        }
    }

    public static @Nullable String sendMessage(ThingActions actions, @Nullable String prompt) {
        return cast(actions).sendMessage(prompt);
    }

    public static @Nullable String sendMessage(ThingActions actions, @Nullable String prompt, @Nullable String model) {
        return cast(actions).sendMessage(prompt, model);
    }

    public static @Nullable String sendMessage(ThingActions actions, @Nullable String prompt, @Nullable String model,
            @Nullable String systemMessage, @Nullable String effort, @Nullable Integer maxTokens,
            @Nullable Integer requestTimeout) {
        return cast(actions).sendMessage(prompt, model, systemMessage, effort, maxTokens, requestTimeout);
    }

    private static AnthropicActions cast(ThingActions actions) {
        if (actions instanceof AnthropicActions anthropicActions) {
            return anthropicActions;
        }
        throw new IllegalArgumentException("The 'actions' argument is not an instance of AnthropicActions");
    }
}
