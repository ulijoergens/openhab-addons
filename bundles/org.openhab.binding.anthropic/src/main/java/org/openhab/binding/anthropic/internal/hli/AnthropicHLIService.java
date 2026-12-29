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

import java.text.BreakIterator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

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
import org.openhab.binding.anthropic.internal.tools.ItemScheduleCommandLLMTool;
import org.openhab.binding.anthropic.internal.tools.ItemStatesLLMTool;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.voice.text.HumanLanguageInterpreter;
import org.openhab.core.voice.text.InterpretationException;
import org.openhab.core.voice.text.InterpreterContext;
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
    private static final String DEFAULT_ERROR_API = "Sorry, I can't answer right now. The request to Claude failed, the details are in the openHAB log and on the Claude account Thing.";
    private static final String DEFAULT_ERROR_TIMEOUT = "Cannot interpret, the answer took too long.";
    private static final String TOOL_GUIDANCE = """
            You have tools available to interact with the smart home. Use them when appropriate.
            If the request cannot be fulfilled by any tool, or it is a general question, answer directly.
            After using tools, reply with a short natural language answer.
            To command devices, send all commands at once without asking first. If the user has to confirm them, they
            are held back and the user is asked. Ask the user only which device is meant, never whether to go ahead.
            Lights in the plural or the lights of a room ("the Salon lights", "lights on in the kitchen") mean all lights
            of that room: command the room's light group if there is one, otherwise every light of the room in one
            response, and do not ask which. Ask which one only if the user speaks of a single device and several fit.
            If a group is read-only, leave it alone: do not command its members one by one, tell the user instead.
            Answers are spoken: name at most five devices. If more are concerned, answer by room or group, or with
            their number, e.g. "Lights are on in the kitchen and the Salon, seven in all."
            States mentioned earlier in the conversation may have changed since: before stating the current state             of a device, read it again with a tool instead of repeating an earlier answer.
            """;
    /**
     * Sent when the model answers with a question although no commands were held back. If it asked whether to go ahead,
     * the user's "yes" must refer to known commands.
     */
    private static final String COMMANDS_FOR_QUESTION = """
            (From openHAB: your question has not been shown to the user yet. If it asks whether to switch or change
            something, call the command tool now, once for every device you meant. Nothing is switched by that: openHAB
            holds these commands back, asks the user itself and sends them only after a yes. Offers such as "Shall I
            turn it on?" or "Should I switch both on?" count too. If your question only asks which device or what the
            user means, reply just: OK)""";
    /** The same for a question that clearly asks whether to go ahead, in English: there is nothing else to reply. */
    private static final String COMMANDS_FOR_GO_AHEAD = """
            (From openHAB: your question has not been shown to the user yet, because it came without its commands. Call
            the command tool now, once for every device your question was about, with the command you meant. Do not
            write any text. Nothing is switched by that: openHAB holds the commands back, asks the user itself and sends
            them only after a yes.)""";
    private static final Pattern GO_AHEAD = Pattern.compile(
            "\\b(shall|should|can|may) i\\b|\\bgo ahead\\b|\\b(do you want|would you like)\\b|\\bconfirm\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANNOUNCEMENT = Pattern.compile("\\bwould (switch|turn|change|set)\\b",
            Pattern.CASE_INSENSITIVE);
    /** A question that lets the user choose has no commands yet. */
    private static final Pattern CHOICE = Pattern.compile("\\b(which|what|or)\\b", Pattern.CASE_INSENSITIVE);
    static final String HELD_BACK = "Not executed: confirmation needed";
    private static final String KEY_CONFIRM = "hli.confirm.";
    /** The core tool that sends commands; it is not exported as a constant. */
    static final String SEND_COMMAND_TOOL = "item-send-command";
    private static final Set<String> COMMAND_TOOLS = Set.of(SEND_COMMAND_TOOL, ItemScheduleCommandLLMTool.ID);
    /** Name of the built-in tool the model calls when it needs to think; offered while thinking is off. */
    static final String THINKING_TOOL = "request-thinking";
    static final AnthropicTool THINKING_TOOL_DEFINITION = new AnthropicTool(THINKING_TOOL,
            "Call this first, before anything else, if answering needs reasoning, calculation, planning or comparing "
                    + "several things. Do not call it for simple commands or single state questions.",
            Map.of("type", "object", "properties",
                    Map.of("reason", Map.of("type", "string", "description", "Why thinking is needed, optional"))));
    /** Effort of the thinking pass. */
    static final String THINKING_EFFORT = "medium";
    /** Total time an interpretation with a thinking pass may take. */
    static final long THINKING_INTERPRETATION_TIMEOUT = 80;
    private static final int MAX_LISTED_DEVICES = 10;

    private final Logger logger = LoggerFactory.getLogger(AnthropicHLIService.class);
    private static final Gson GSON = new Gson();
    private final AnthropicHandler handler;
    private final TranslationProvider i18nProvider;
    private final Bundle bundle;
    private final ItemRegistry itemRegistry;
    private final CommandConfirmation confirmation;
    private final AccessDevicePolicy accessPolicy;
    private final AtomicLong requestCounter = new AtomicLong();

    public AnthropicHLIService(AnthropicHandler handler, TranslationProvider i18nProvider, ItemRegistry itemRegistry,
            Bundle bundle) {
        this(handler, i18nProvider, itemRegistry, bundle, Clock.systemUTC());
    }

    AnthropicHLIService(AnthropicHandler handler, TranslationProvider i18nProvider, ItemRegistry itemRegistry,
            Bundle bundle, Clock clock) {
        this.handler = handler;
        this.i18nProvider = i18nProvider;
        this.itemRegistry = itemRegistry;
        this.bundle = bundle;
        this.confirmation = new CommandConfirmation(clock);
        this.accessPolicy = new AccessDevicePolicy(itemRegistry);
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
        // Without thinking, the model can ask for it with a tool call; the request is then sent again with thinking.
        // The tool stays offered in that pass, so that the cached tools and system prompt are reused.
        boolean mayRequestThinking = !settings.thinking();
        if (mayRequestThinking) {
            anthropicTools = new ArrayList<>(anthropicTools);
            anthropicTools.add(THINKING_TOOL_DEFINITION);
        }
        boolean thinkingPass = false;
        long start = System.nanoTime();
        int maxTurns = config.maxModelTurns > 0 ? config.maxModelTurns : DEFAULT_MAX_MODEL_TURNS;
        // All model turns of one interpretation share this deadline, so that a voice command cannot block for the
        // request timeout times the number of turns.
        long timeoutSeconds = config.interpretationTimeout > 0 ? config.interpretationTimeout
                : DEFAULT_INTERPRETATION_TIMEOUT;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);

        // The history is converted once and then only appended to: this keeps the request prefix stable for
        // prompt caching, and keeps this turn's signed thinking blocks valid even if the conversation drops
        // old messages in the meantime.
        List<AnthropicMessage> messages = AnthropicMessageMapper.toMessages(conversation.getMessages());
        if (messages.isEmpty() || !AnthropicMessage.ROLE_USER.equals(messages.getLast().role())) {
            logger.warn("Cannot interpret: conversation does not end with a user message");
            throw technicalProblem(locale, null);
        }

        CommandGuard guard = new CommandGuard(conversation.getId(), requestCounter.incrementAndGet(),
                config.confirmMultipleDevices, config.confirmLightsAbove, config.blockUnlocking,
                !conversation.getLastMessage().content().trim().endsWith("?"),
                previousAnswer(conversation.getMessages()));
        boolean canCommand = tools.stream().anyMatch(t -> COMMAND_TOOLS.contains(t.getUID()));
        boolean onlyCommands = true;
        // the answer that ended with a question, while the model is asked for the commands behind it
        String question = null;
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
                if (question != null) {
                    logger.debug("Could not check the question for commands: {}", e.getMessage());
                    return finish(conversation, guard, question, locale);
                }
                throw requestFailed(anthropicHandler, locale, e);
            }
            List<JsonObject> content = response.contentOrEmpty();
            String stopReason = response.stopReason();
            if (mayRequestThinking && !thinkingPass && AnthropicResponse.STOP_TOOL_USE.equals(stopReason)
                    && callsTool(content, THINKING_TOOL)) {
                // nothing of this response is kept or run: the same request is sent again, with thinking
                thinkingPass = true;
                String id = conversation.getId();
                anthropicHandler.triggerStatus(id.isBlank() ? EVENT_THINKING : EVENT_THINKING + ":" + id);
                settings = settings.withThinking(THINKING_EFFORT);
                deadline = Math.max(deadline, start + TimeUnit.SECONDS.toNanos(THINKING_INTERPRETATION_TIMEOUT));
                timeoutSeconds = Math.max(timeoutSeconds, THINKING_INTERPRETATION_TIMEOUT);
                logger.debug("The model asked to think; sending the request again with thinking");
                continue;
            }
            messages.add(AnthropicMessage.of(AnthropicMessage.ROLE_ASSISTANT, content));

            addThinking(conversation, content, locale);

            if (AnthropicResponse.STOP_TOOL_USE.equals(stopReason)) {
                List<AnthropicContentBlock> results = runTools(conversation, content, tools, guard, question != null,
                        locale);
                messages.add(AnthropicMessage.of(AnthropicMessage.ROLE_USER, results));
                // a scheduled command needs its time in the question, and a refused one its reason
                boolean onlySends = content.stream().filter(
                        b -> AnthropicContentBlock.TYPE_TOOL_USE.equals(AnthropicResponse.stringField(b, "type")))
                        .allMatch(b -> AnthropicMessageMapper.toolName(SEND_COMMAND_TOOL)
                                .equals(AnthropicResponse.stringField(b, "name")));
                onlyCommands &= onlySends;
                Map<String, String> held = guard.held();
                if (!held.isEmpty() && (onlyCommands || question != null)) {
                    boolean allHeld = onlySends && results.stream().allMatch(
                            r -> String.valueOf(r.content()).startsWith(AnthropicToolResult.ERROR_PREFIX + HELD_BACK));
                    if (allHeld) {
                        // openHAB asks itself: faster than another model turn, and about exactly the held back commands
                        String lead = question != null ? withoutLastQuestion(question, locale) : "";
                        if (ANNOUNCEMENT.matcher(lead).find()) {
                            lead = ""; // openHAB's question says the same
                        }
                        return finish(conversation, guard, (lead + " " + confirmationQuestion(held, locale)).trim(),
                                locale);
                    } else if (question != null) {
                        return finish(conversation, guard, question, locale);
                    }
                }
            } else if (AnthropicResponse.STOP_PAUSE_TURN.equals(stopReason)) {
                // the API paused a long turn; sending the conversation again lets the model continue it
                continue;
            } else if (question != null) {
                return finish(conversation, guard, question, locale);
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
                if (config.confirmMultipleDevices && canCommand && turn < maxTurns && guard.held().isEmpty()
                        && AnthropicResponse.STOP_END_TURN.equals(stopReason) && text.trim().endsWith("?")) {
                    String check = commandCheck(text, locale);
                    if (check != null) {
                        question = text;
                        messages.add(AnthropicMessage.of(AnthropicMessage.ROLE_USER,
                                List.of(AnthropicContentBlock.text(check))));
                        continue;
                    }
                }
                return finish(conversation, guard, text, locale);
            }
        }
        if (question != null) {
            return finish(conversation, guard, question, locale);
        }
        logger.warn("Cannot interpret: model turn limit exceeded (max {} turns)", maxTurns);
        throw technicalProblem(locale, null);
    }

    private String finish(Conversation conversation, CommandGuard guard, String answer, Locale locale)
            throws InterpretationException {
        int id = addMessage(conversation, ConversationRole.OPENHAB, answer, locale);
        // if this request held back commands, this answer is the question a confirmation has to follow
        confirmation.asked(conversation.getId(), guard.request, id);
        return answer;
    }

    /**
     * Returns the id of the message right before the user's request if it is an answer, otherwise null.
     */
    static @Nullable Integer previousAnswer(List<Conversation.Message> messages) {
        for (int i = messages.size() - 1; i > 0; i--) {
            if (messages.get(i).role() == ConversationRole.USER) {
                // thinking and tool entries of the previous request lie between its answer and this request
                for (int j = i - 1; j >= 0; j--) {
                    ConversationRole role = messages.get(j).role();
                    if (role == ConversationRole.OPENHAB) {
                        return Integer.valueOf(messages.get(j).id());
                    } else if (role != ConversationRole.THINKING && role != ConversationRole.TOOL_CALL
                            && role != ConversationRole.TOOL_RETURN) {
                        return null;
                    }
                }
                return null;
            }
        }
        return null;
    }

    /**
     * Returns what to send to the model to get the commands behind a question, or null if it cannot have any.
     */
    private static @Nullable String commandCheck(String answer, Locale locale) {
        if (!Locale.ENGLISH.getLanguage().equals(locale.getLanguage())) {
            return COMMANDS_FOR_QUESTION;
        }
        String last = answer.trim().substring(withoutLastQuestion(answer, locale).length());
        return GO_AHEAD.matcher(last).find() && !CHOICE.matcher(last).find() ? COMMANDS_FOR_GO_AHEAD : null;
    }

    private static boolean callsTool(List<JsonObject> content, String name) {
        return content.stream()
                .anyMatch(b -> AnthropicContentBlock.TYPE_TOOL_USE.equals(AnthropicResponse.stringField(b, "type"))
                        && name.equals(AnthropicResponse.stringField(b, "name")));
    }

    private static boolean isCommandTool(String name) {
        return COMMAND_TOOLS.stream().anyMatch(uid -> AnthropicMessageMapper.toolName(uid).equals(name));
    }

    /**
     * Asks whether to send the held back commands, naming a single device or the number of devices.
     *
     * @param held the held back commands by device
     */
    private String confirmationQuestion(Map<String, String> held, Locale locale) {
        Set<String> commands = Set.copyOf(held.values());
        String command = commands.size() == 1 ? commands.iterator().next() : "";
        String action = switch (command) {
            case "ON" -> "on";
            case "OFF" -> "off";
            default -> "other";
        };
        String device = held.keySet().iterator().next();
        String key;
        String defaultText;
        String argument;
        if (held.size() == 1) {
            Item item = itemRegistry.get(device);
            String label = item != null ? item.getLabel() : null;
            argument = label != null && !label.isBlank() ? label : device.replace('_', ' ');
            key = action + ".one";
            defaultText = switch (action) {
                case "on" -> "This would switch on {0}. Should I go ahead?";
                case "off" -> "This would switch off {0}. Should I go ahead?";
                default -> "This would change {0}. Should I go ahead?";
            };
        } else {
            argument = String.valueOf(held.size());
            boolean lights = held.keySet().stream().allMatch(name -> {
                Item item = itemRegistry.get(name);
                return item != null && accessPolicy.isLight(item);
            });
            key = action + (lights ? ".lights" : ".devices");
            String kind = lights ? "lights" : "devices";
            defaultText = switch (action) {
                case "on" -> "This would switch on {0} " + kind + ". Should I go ahead?";
                case "off" -> "This would switch off {0} " + kind + ". Should I go ahead?";
                default -> "This would change {0} " + kind + ". Should I go ahead?";
            };
        }
        String text = i18nProvider.getText(bundle, KEY_CONFIRM + key, defaultText, locale, argument);
        return text != null ? text : defaultText.replace("{0}", argument);
    }

    /**
     * Returns the answer without the question at its end, so that what it reports is not lost.
     */
    private static String withoutLastQuestion(String answer, Locale locale) {
        BreakIterator sentences = BreakIterator.getSentenceInstance(locale);
        String text = answer.trim();
        sentences.setText(text);
        sentences.last();
        int start = sentences.previous();
        return start == BreakIterator.DONE ? "" : text.substring(0, start).trim();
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
            Collection<LLMTool> tools, CommandGuard guard, boolean holdAll, Locale locale)
            throws InterpretationException {
        List<AnthropicContentBlock> results = new ArrayList<>();
        String heldBack = guard.check(content, holdAll);
        for (JsonObject block : content) {
            if (!AnthropicContentBlock.TYPE_TOOL_USE.equals(AnthropicResponse.stringField(block, "type"))) {
                continue;
            }
            String id = AnthropicResponse.stringField(block, "id");
            String name = AnthropicResponse.stringField(block, "name");
            if (THINKING_TOOL.equals(name)) {
                // asked again while already thinking: not a tool of openHAB, so it is not recorded
                results.add(AnthropicContentBlock.toolResult(id, "Thinking is already on. Continue with the request.",
                        false));
                continue;
            }
            Map<String, Object> params = toParams(block.get("input"));
            LLMTool tool = tools.stream().filter(t -> AnthropicMessageMapper.toolName(t.getUID()).equals(name))
                    .findFirst().orElse(null);

            AnthropicLLMToolCall call = new AnthropicLLMToolCall(tool != null ? tool.getUID() : name, params, id,
                    results.isEmpty() ? null : Boolean.TRUE);
            addMessage(conversation, ConversationRole.TOOL_CALL, call.toJson(), locale);
            boolean isCommand = tool != null && COMMAND_TOOLS.contains(tool.getUID());
            String refusal = isCommand ? guard.refusal(params) : null;
            AnthropicToolResult result;
            if (refusal != null) {
                result = AnthropicToolResult.error(refusal);
            } else if (isCommand && heldBack != null) {
                result = AnthropicToolResult.error(heldBack);
            } else {
                result = execute(tool, name, params, locale);
            }
            addMessage(conversation, ConversationRole.TOOL_RETURN, result.content(), locale);
            results.add(AnthropicContentBlock.toolResult(id, result.content(), result.isError()));
        }
        return results;
    }

    private AnthropicToolResult execute(@Nullable LLMTool tool, String name, Map<String, Object> params,
            Locale locale) {
        if (tool == null) {
            return AnthropicToolResult.error("Tool " + name + " not found");
        }
        try {
            return new AnthropicToolResult(tool.call(params, locale), false);
        } catch (UnrecoverableLLMToolException e) {
            // Core raises this for a read-only or unknown Item to stop the interpretation. Ending with a technical
            // error leaves the user without an explanation, so the model is told to give one instead.
            logger.debug("Tool {} refused the call: {}", name, e.getMessage());
            return AnthropicToolResult.error("Not possible: " + e.getMessage()
                    + ". Do not repeat this call. If the Item "
                    + "was not found, you may look up its correct name; otherwise tell the user briefly, e.g. that "
                    + "voice control is not allowed for it.");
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

    /**
     * Holds back the commands of a response if, together with the commands already sent in the same request, they
     * would control more than one device, until the user confirms them in a following request. Commands that only
     * reach lights are held back only above a separate limit, so that the lights of a room can be switched at once.
     * Commands to a group count every device in it. This protects against misheard voice commands ("the whole light"
     * instead of "the
     * hall light") switching a whole house.
     */
    private class CommandGuard {
        private final String conversationId;
        private final long request;
        private final boolean enabled;
        private final int lightsLimit;
        private final boolean blockUnlocking;
        private final boolean mayConfirm;
        private final @Nullable Integer previousAnswer;
        private final Set<String> controlledDevices = new LinkedHashSet<>();
        private final Map<String, String> held = new LinkedHashMap<>();

        /**
         * @param mayConfirm whether the user's request can be a confirmation; a question is none
         * @param previousAnswer the id of the answer right before the user's request, if any
         */
        CommandGuard(String conversationId, long request, boolean enabled, int lightsLimit, boolean blockUnlocking,
                boolean mayConfirm, @Nullable Integer previousAnswer) {
            this.lightsLimit = lightsLimit;
            this.mayConfirm = mayConfirm;
            this.previousAnswer = previousAnswer;
            this.conversationId = conversationId;
            this.request = request;
            this.enabled = enabled;
            this.blockUnlocking = blockUnlocking;
        }

        /**
         * @return the devices of the commands last held back in this request, with their commands
         */
        Map<String, String> held() {
            return held;
        }

        /**
         * Checks the command calls of a response.
         *
         * @param holdAll whether to hold back every command, even to a single or an already confirmed device
         * @return null if they may be sent, otherwise the tool result that tells the model to ask the user
         */
        @Nullable
        String check(List<JsonObject> content, boolean holdAll) {
            held.clear();
            Map<String, String> requested = new LinkedHashMap<>();
            Set<String> commands = new LinkedHashSet<>();
            Set<String> devices = new LinkedHashSet<>(controlledDevices);
            for (JsonObject block : content) {
                if (!AnthropicContentBlock.TYPE_TOOL_USE.equals(AnthropicResponse.stringField(block, "type"))) {
                    continue;
                }
                String name = AnthropicResponse.stringField(block, "name");
                if (!isCommandTool(name)) {
                    continue;
                }
                Map<String, Object> params = toParams(block.get("input"));
                if (refusal(params) != null) {
                    continue;
                }
                String itemName = itemName(params);
                String command = command(params);
                commands.add(itemName + "=" + command);
                devices.addAll(devices(itemName));
                devices(itemName).forEach(device -> requested.put(device, command));
            }
            if (commands.isEmpty() || !holdAll && (!enabled || devices.size() <= 1
                    || devices.size() <= lightsLimit && devices.stream().allMatch(this::isSwitchableLight)
                    || mayConfirm && confirmation.confirm(conversationId, commands, request, previousAnswer))) {
                controlledDevices.addAll(devices);
                return null;
            }
            confirmation.hold(conversationId, commands, request);
            held.putAll(requested);
            List<String> newDevices = devices.stream().filter(d -> !controlledDevices.contains(d)).toList();
            String listed = String.join(", ", newDevices.subList(0, Math.min(newDevices.size(), MAX_LISTED_DEVICES)))
                    + (newDevices.size() > MAX_LISTED_DEVICES
                            ? " and " + (newDevices.size() - MAX_LISTED_DEVICES) + " more"
                            : "");
            return HELD_BACK + ", because this would control " + newDevices.size() + " devices"
                    + (controlledDevices.isEmpty() ? "" : " in addition to the ones already controlled") + ": " + listed
                    + ". Ask the user whether to go ahead, naming the devices or their number. "
                    + "If they agree, make exactly the same tool calls again.";
        }

        /**
         * Returns why a command call is refused outright, or null.
         */
        @Nullable
        String refusal(Map<String, Object> params) {
            return blockUnlocking ? accessPolicy.refusal(itemName(params), command(params)) : null;
        }

        private static String itemName(Map<String, Object> params) {
            return ItemStatesLLMTool.itemName(params.get("itemName") instanceof String s ? s : "");
        }

        private static String command(Map<String, Object> params) {
            return params.get("command") instanceof String s ? s.trim().toUpperCase(Locale.ROOT) : "";
        }

        private boolean isSwitchableLight(String device) {
            Item item = itemRegistry.get(device);
            return item != null && accessPolicy.isSwitchableLight(item);
        }

        private Set<String> devices(String itemName) {
            Item item = itemRegistry.get(itemName);
            if (item instanceof GroupItem group) {
                Set<String> members = new LinkedHashSet<>();
                group.getAllMembers().forEach(member -> members.add(member.getName()));
                return members.isEmpty() ? Set.of(itemName) : members;
            }
            return Set.of(itemName);
        }
    }

    private int addMessage(Conversation conversation, ConversationRole role, String content, Locale locale)
            throws InterpretationException {
        try {
            return conversation.addMessage(role, content);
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
     * Reports a failed request on the Thing and turns it into a short answer for the user.
     * <p>
     * The API's error message is meant for the administrator, not to be read out by a voice assistant: it goes to the
     * log and to the Thing status, where it tells what to fix (for example an exhausted credit balance).
     */
    private InterpretationException requestFailed(AnthropicHandler anthropicHandler, Locale locale,
            AnthropicApiException e) {
        String apiMessage = e.getApiMessage();
        if (e.getHttpStatus() == 400) {
            // a rejected request is either an account problem or a request this binding should not have built
            logger.warn("Request to Anthropic was rejected: {}", apiMessage != null ? apiMessage : e.getMessage());
        } else {
            logger.debug("Request to Anthropic failed: {}", apiMessage != null ? apiMessage : e.getMessage());
        }
        anthropicHandler.reportRequestResult(e);
        InterpretationException exception = new InterpretationException(
                message(ERROR_KEY_API, DEFAULT_ERROR_API, locale));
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
