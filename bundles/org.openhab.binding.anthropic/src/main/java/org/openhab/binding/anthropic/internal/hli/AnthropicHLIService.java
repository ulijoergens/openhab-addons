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
package org.openhab.binding.anthropic.internal.hli;

import static org.openhab.binding.anthropic.internal.AnthropicBindingConstants.*;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.anthropic.internal.AnthropicConfiguration;
import org.openhab.binding.anthropic.internal.AnthropicHandler;
import org.openhab.binding.anthropic.internal.api.AnthropicApiClient;
import org.openhab.binding.anthropic.internal.api.AnthropicApiException;
import org.openhab.binding.anthropic.internal.api.AnthropicLLMToolCall;
import org.openhab.binding.anthropic.internal.api.AnthropicMessageMapper;
import org.openhab.binding.anthropic.internal.api.AnthropicToolResult;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicTool;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.voice.text.HumanLanguageInterpreter;
import org.openhab.core.voice.text.InterpretationException;
import org.openhab.core.voice.text.InterpreterContext;
import org.openhab.core.voice.text.UnrecoverableInterpretationException;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationException;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;
import org.osgi.framework.Bundle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

/**
 * The {@link AnthropicHLIService} is a {@link HumanLanguageInterpreter} implementation based on Anthropic Claude.
 * <p>
 * Each {@code account} Thing registers its own instance while its handler is initialized (see
 * {@link AnthropicHandler}), so that the account can be chosen in the voice settings. It is not a
 * {@code ThingHandlerService}: openHAB binds such a service to the handler only if the service component happens to be
 * registered before the handler initializes, which is not guaranteed after a restart.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicHLIService implements HumanLanguageInterpreter {
    private static final String LABEL = "Anthropic Claude";
    private static final String ERROR_KEY_MISSING_CONFIG = "hli.error.missing-configuration";
    private static final String ERROR_KEY_TECHNICAL_PROBLEM = "hli.error.technical-problem";
    private static final String ERROR_KEY_REFUSAL = "hli.error.refusal";
    private static final String ERROR_KEY_API = "hli.error.api";
    private static final String ERROR_KEY_TIMEOUT = "hli.error.timeout";
    private static final String DEFAULT_ERROR_MISSING_CONFIG = "Cannot interpret due to missing configuration.";
    private static final String DEFAULT_ERROR_TECHNICAL_PROBLEM = "Cannot interpret due to a technical problem.";
    private static final String DEFAULT_ERROR_REFUSAL = "Sorry, I can't help with that request.";
    private static final String DEFAULT_ERROR_API = "Cannot interpret, the Anthropic API returned an error: {0}";
    private static final String DEFAULT_ERROR_TIMEOUT = "Cannot interpret, the answer took too long.";
    private static final String TOOL_GUIDANCE = """
            You have tools available to interact with the smart home. Use them when appropriate.
            If the request cannot be fulfilled by any tool, or it is a general question, answer directly.
            After using tools, reply with a short natural language answer.
            States mentioned earlier in the conversation may have changed since. Before stating the current state
            of a device, read it again with a tool instead of repeating an earlier answer.
            """;

    private final Logger logger = LoggerFactory.getLogger(AnthropicHLIService.class);
    private static final Gson GSON = new Gson();
    private final AnthropicHandler handler;
    private final TranslationProvider i18nProvider;
    private final Bundle bundle;
    private final ConversationMemory memory;

    public AnthropicHLIService(AnthropicHandler handler, TranslationProvider i18nProvider, Bundle bundle) {
        this(handler, i18nProvider, bundle, Clock.systemUTC());
    }

    AnthropicHLIService(AnthropicHandler handler, TranslationProvider i18nProvider, Bundle bundle, Clock clock) {
        this.handler = handler;
        this.i18nProvider = i18nProvider;
        this.bundle = bundle;
        this.memory = new ConversationMemory(clock);
    }

    @Override
    public String getId() {
        // The REST API only accepts interpreter IDs made of letters, digits and underscores
        // (/voice/interpreters/{ids: [a-zA-Z_0-9,]+}), so the Thing ID is joined with "_" and its "-" are replaced.
        return BINDING_ID + "_" + handler.getThing().getUID().getId().replace('-', '_');
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        String thingLabel = handler.getThing().getLabel();
        return LABEL + " ("
                + (thingLabel != null && !thingLabel.isBlank() ? thingLabel : handler.getThing().getUID().getId())
                + ")";
    }

    @Override
    public Set<Locale> getSupportedLocales() {
        return Set.of();
    }

    @Override
    public Set<String> getSupportedGrammarFormats() {
        return Set.of();
    }

    @Override
    public @Nullable String getGrammar(Locale locale, String format) {
        return null;
    }

    @Override
    public String interpret(Locale locale, String text) throws InterpretationException {
        AnthropicHandler anthropicHandler = handler;
        AnthropicApiClient apiClient = anthropicHandler.getApiClient();
        if (apiClient == null) {
            throw missingConfiguration(locale);
        }
        try {
            AnthropicResponse response = apiClient.sendPrompt(text, DEFAULT_SYSTEM_MESSAGE,
                    anthropicHandler.getSettings(null, null, null, null));
            anthropicHandler.reportRequestResult(null);
            String answer = response.getText();
            if (AnthropicResponse.STOP_REFUSAL.equals(response.stopReason()) && (answer == null || answer.isBlank())) {
                return message(ERROR_KEY_REFUSAL, DEFAULT_ERROR_REFUSAL, locale);
            }
            if (answer != null) {
                return answer;
            }
        } catch (AnthropicApiException e) {
            throw requestFailed(anthropicHandler, locale, e);
        }
        logger.warn("Cannot interpret: response contained no text");
        throw technicalProblem(locale, null);
    }

    @Override
    public String interpret(Locale locale, InterpreterContext interpreterContext) throws InterpretationException {
        AnthropicHandler anthropicHandler = handler;
        AnthropicApiClient apiClient = anthropicHandler.getApiClient();
        AnthropicConfiguration config = anthropicHandler.getAnthropicConfiguration();
        if (apiClient == null || config == null) {
            throw missingConfiguration(locale);
        }

        String systemMessage = interpreterContext.systemPrompt();
        if (systemMessage == null || systemMessage.isBlank()) {
            logger.warn("Cannot interpret: system prompt is missing or empty");
            throw missingConfiguration(locale);
        }
        Collection<LLMTool> tools = interpreterContext.tools();
        if (!tools.isEmpty()) {
            systemMessage = systemMessage.trim() + "\n\n" + TOOL_GUIDANCE;
        }
        // The location differs between voice satellites; it is sent behind the cache breakpoint, so that all
        // satellites share the cached tools and items.
        String locationItem = interpreterContext.locationItem();
        String locationContext = locationItem != null && !locationItem.isBlank()
                ? "Your location (item name): " + locationItem
                : null;

        Conversation conversation = interpreterContext.conversation();
        List<AnthropicTool> anthropicTools = AnthropicMessageMapper.toTools(tools);
        AnthropicApiClient.Settings settings = anthropicHandler.getSettings(null, null, null, null);
        int maxTurns = config.maxModelTurns > 0 ? config.maxModelTurns : DEFAULT_MAX_MODEL_TURNS;
        // All model turns of one interpretation share this deadline, so that a voice command cannot block for the
        // request timeout times the number of turns.
        long timeoutSeconds = config.interpretationTimeout > 0 ? config.interpretationTimeout
                : DEFAULT_INTERPRETATION_TIMEOUT;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);

        // openHAB does not store a conversation without an ID; the binding's own memory then gives follow-up
        // requests their context.
        boolean unstored = conversation.getId().isBlank();
        List<Conversation.Message> history = conversation.getMessages();
        if (unstored) {
            history = new ArrayList<>(memory.recall(Duration.ofSeconds(Math.max(config.conversationMemory, 0))));
            history.addAll(conversation.getMessages());
        }

        // The history is converted once and then only appended to: this keeps the request prefix stable for
        // prompt caching, and keeps this turn's signed thinking blocks valid even if the conversation drops
        // old messages in the meantime.
        List<AnthropicMessage> messages = AnthropicMessageMapper.toMessages(history);
        if (messages.isEmpty() || !AnthropicMessage.ROLE_USER.equals(messages.getLast().role())) {
            logger.warn("Cannot interpret: conversation does not end with a user message");
            throw technicalProblem(locale, null);
        }

        for (int turn = 1; turn <= maxTurns; turn++) {
            long remainingSeconds = TimeUnit.NANOSECONDS.toSeconds(deadline - System.nanoTime());
            if (remainingSeconds < 1) {
                logger.debug("Cannot interpret: interpretation timeout of {} s exceeded", timeoutSeconds);
                throw new InterpretationException(message(ERROR_KEY_TIMEOUT, DEFAULT_ERROR_TIMEOUT, locale));
            }
            AnthropicResponse response;
            try {
                response = apiClient.sendMessages(messages, anthropicTools, systemMessage, locationContext,
                        settings.withMaxTimeout((int) Math.min(remainingSeconds, Integer.MAX_VALUE)));
                anthropicHandler.reportRequestResult(null);
            } catch (AnthropicApiException e) {
                throw requestFailed(anthropicHandler, locale, e);
            }
            List<JsonObject> content = response.contentOrEmpty();
            String stopReason = response.stopReason();
            messages.add(AnthropicMessage.of(AnthropicMessage.ROLE_ASSISTANT, content));

            addThinking(conversation, content, locale);

            if (AnthropicResponse.STOP_TOOL_USE.equals(stopReason)) {
                messages.add(AnthropicMessage.of(AnthropicMessage.ROLE_USER,
                        runTools(conversation, content, tools, locale)));
            } else if (AnthropicResponse.STOP_PAUSE_TURN.equals(stopReason)) {
                // the API paused a long turn; sending the conversation again lets the model continue it
                continue;
            } else {
                String text = response.getText();
                if (AnthropicResponse.STOP_REFUSAL.equals(stopReason) && (text == null || text.isBlank())) {
                    text = message(ERROR_KEY_REFUSAL, DEFAULT_ERROR_REFUSAL, locale);
                } else if (text == null) {
                    logger.warn("Cannot interpret: response contained no text (stop reason {})", stopReason);
                    throw technicalProblem(locale, null);
                }
                if (AnthropicResponse.STOP_MAX_TOKENS.equals(stopReason)) {
                    logger.debug("Response was cut off at the maximum number of tokens");
                }
                addMessage(conversation, ConversationRole.OPENHAB, text, locale);
                if (unstored) {
                    memory.remember(conversation.getMessages());
                }
                return text;
            }
        }
        logger.warn("Cannot interpret: model turn limit exceeded (max {} turns)", maxTurns);
        throw technicalProblem(locale, null);
    }

    /**
     * Adds the summarized thinking of a response to the conversation, so that user interfaces can show it.
     */
    private void addThinking(Conversation conversation, List<JsonObject> content, Locale locale)
            throws InterpretationException {
        for (JsonObject block : content) {
            if ("thinking".equals(AnthropicResponse.stringField(block, "type"))) {
                String thinking = AnthropicResponse.stringField(block, "thinking");
                if (!thinking.isBlank()) {
                    addMessage(conversation, ConversationRole.THINKING, thinking, locale);
                }
            }
        }
    }

    /**
     * Runs every tool call of a response, records each call and result in the conversation, and returns the
     * {@code tool_result} blocks to send back in a single user message.
     */
    private List<AnthropicContentBlock> runTools(Conversation conversation, List<JsonObject> content,
            Collection<LLMTool> tools, Locale locale) throws InterpretationException {
        List<AnthropicContentBlock> results = new ArrayList<>();
        for (JsonObject block : content) {
            if (!AnthropicContentBlock.TYPE_TOOL_USE.equals(AnthropicResponse.stringField(block, "type"))) {
                continue;
            }
            String id = AnthropicResponse.stringField(block, "id");
            String name = AnthropicResponse.stringField(block, "name");
            Map<String, Object> params = toParams(block.get("input"));
            LLMTool tool = tools.stream().filter(t -> AnthropicMessageMapper.toolName(t.getUID()).equals(name))
                    .findFirst().orElse(null);

            AnthropicLLMToolCall call = new AnthropicLLMToolCall(tool != null ? tool.getUID() : name, params, id,
                    results.isEmpty() ? null : Boolean.TRUE);
            addMessage(conversation, ConversationRole.TOOL_CALL, call.toJson(), locale);
            AnthropicToolResult result = execute(tool, name, params, locale);
            addMessage(conversation, ConversationRole.TOOL_RETURN, result.content(), locale);
            results.add(AnthropicContentBlock.toolResult(id, result.content(), result.isError()));
        }
        return results;
    }

    private AnthropicToolResult execute(@Nullable LLMTool tool, String name, Map<String, Object> params, Locale locale)
            throws UnrecoverableInterpretationException {
        if (tool == null) {
            return AnthropicToolResult.error("Tool " + name + " not found");
        }
        try {
            return new AnthropicToolResult(tool.call(params, locale), false);
        } catch (UnrecoverableLLMToolException e) {
            throw new UnrecoverableInterpretationException("Execution of tool " + name + " failed: " + e.getMessage(),
                    e);
        } catch (LLMToolException e) {
            return AnthropicToolResult.error(String.valueOf(e.getMessage()));
        }
    }

    private Map<String, Object> toParams(@Nullable JsonElement input) {
        if (input == null || !input.isJsonObject()) {
            return new HashMap<>();
        }
        Map<String, Object> params = GSON.fromJson(input, new TypeToken<Map<String, Object>>() {
        }.getType());
        return params != null ? params : new HashMap<>();
    }

    private void addMessage(Conversation conversation, ConversationRole role, String content, Locale locale)
            throws InterpretationException {
        try {
            conversation.addMessage(role, content);
        } catch (ConversationException e) {
            logger.warn("Cannot interpret: failed to add {} message to conversation: {}", role, e.getMessage());
            throw technicalProblem(locale, e);
        }
    }

    private String message(String key, String defaultText, Locale locale) {
        String message = i18nProvider.getText(bundle, key, defaultText, locale);
        return message != null ? message : defaultText;
    }

    private InterpretationException missingConfiguration(Locale locale) {
        return new InterpretationException(message(ERROR_KEY_MISSING_CONFIG, DEFAULT_ERROR_MISSING_CONFIG, locale));
    }

    /**
     * Reports a failed request on the Thing and turns it into an answer for the user: the API's own error message
     * (for example an exhausted credit balance) tells the user what to fix, unlike a generic technical problem.
     */
    private InterpretationException requestFailed(AnthropicHandler anthropicHandler, Locale locale,
            AnthropicApiException e) {
        logger.debug("Request to Anthropic failed: {}", e.getMessage());
        anthropicHandler.reportRequestResult(e);
        String apiMessage = e.getApiMessage();
        if (apiMessage == null) {
            return technicalProblem(locale, e);
        }
        String text = i18nProvider.getText(bundle, ERROR_KEY_API, DEFAULT_ERROR_API, locale, apiMessage);
        InterpretationException exception = new InterpretationException(
                text != null ? text : DEFAULT_ERROR_API.replace("{0}", apiMessage));
        exception.initCause(e);
        return exception;
    }

    private InterpretationException technicalProblem(Locale locale, @Nullable Throwable cause) {
        InterpretationException exception = new InterpretationException(
                message(ERROR_KEY_TECHNICAL_PROBLEM, DEFAULT_ERROR_TECHNICAL_PROBLEM, locale));
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }
}
