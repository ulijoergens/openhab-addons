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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.anthropic.internal.AnthropicBindingConstants;
import org.openhab.binding.anthropic.internal.AnthropicConfiguration;
import org.openhab.binding.anthropic.internal.AnthropicHandler;
import org.openhab.binding.anthropic.internal.api.AnthropicApiClient;
import org.openhab.binding.anthropic.internal.api.AnthropicApiException;
import org.openhab.binding.anthropic.internal.api.AnthropicLLMToolCall;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicTool;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.voice.text.InterpretationException;
import org.openhab.core.voice.text.InterpreterContext;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * Tests the tool loop of {@link AnthropicHLIService}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicHLIServiceTest {
    private static final Gson GSON = new Gson();
    private static final AnthropicApiClient.Settings SETTINGS = new AnthropicApiClient.Settings("claude-opus-5-5", 1000,
            "low", true, true, 30);

    private @NonNullByDefault({}) AnthropicApiClient apiClient;
    private @NonNullByDefault({}) AnthropicHLIService service;
    private @NonNullByDefault({}) AnthropicHandler handler;
    private final List<List<AnthropicMessage>> sentMessages = new ArrayList<>();
    private final List<Map<String, Object>> toolCalls = new ArrayList<>();

    private final MutableClock clock = new MutableClock();
    private final AnthropicConfiguration config = new AnthropicConfiguration();
    private final ItemRegistry itemRegistry = typedMock(ItemRegistry.class);
    private final List<String> sentCommands = new ArrayList<>();

    private static class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-22T16:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static <T> T typedMock(Class<T> clazz) {
        return Objects.requireNonNull(mock(clazz));
    }

    private static AnthropicResponse response(String stopReason, String contentJson) {
        String json = "{\"stop_reason\":\"" + stopReason + "\",\"content\":" + contentJson + "}";
        return Objects.requireNonNull(GSON.fromJson(json, AnthropicResponse.class));
    }

    @BeforeEach
    public void setUp() {
        apiClient = typedMock(AnthropicApiClient.class);
        handler = typedMock(AnthropicHandler.class);
        when(handler.getApiClient()).thenReturn(apiClient);
        when(handler.getAnthropicConfiguration()).thenReturn(config);
        when(handler.getSettings(any(), any(), any(), any())).thenReturn(SETTINGS);

        TranslationProvider i18n = typedMock(TranslationProvider.class);
        when(i18n.getText(any(), anyString(), anyString(), any())).thenAnswer(i -> i.getArgument(2));
        when(i18n.getText(any(), anyString(), anyString(), any(), any()))
                .thenAnswer(i -> i.<String> getArgument(2).replace("{0}", String.valueOf(i.<Object> getArgument(4))));
        BundleContext context = typedMock(BundleContext.class);
        when(context.getBundle()).thenReturn(typedMock(Bundle.class));

        Thing thing = typedMock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(AnthropicBindingConstants.THING_TYPE_ACCOUNT, "test"));
        when(thing.getLabel()).thenReturn("Claude");
        when(handler.getThing()).thenReturn(thing);

        service = new AnthropicHLIService(handler, i18n, itemRegistry, context.getBundle(), clock);
    }

    private LLMTool stateTool() {
        return new LLMTool() {
            @Override
            public String getUID() {
                return "Item State";
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return getUID();
            }

            @Override
            public String getShortDescription(@Nullable Locale locale) {
                return "Gets an Item state";
            }

            @Override
            public String getDescription(@Nullable Locale locale) {
                return "Gets the state of an Item.";
            }

            @Override
            public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
                return List.of();
            }

            @Override
            public String call(Map<String, Object> params, @Nullable Locale locale) {
                toolCalls.add(params);
                return "Lamp1".equals(params.get("item")) ? "ON" : "OFF";
            }
        };
    }

    @Test
    public void parallelToolCallsAreAnsweredInOneTurnAndRecorded() throws Exception {
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any())).thenAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            if (sentMessages.size() == 1) {
                return response("tool_use", """
                        [{"type":"thinking","thinking":"Check both lamps.","signature":"sig1"},
                         {"type":"tool_use","id":"toolu_1","name":"Item_State","input":{"item":"Lamp1"}},
                         {"type":"tool_use","id":"toolu_2","name":"Item_State","input":{"item":"Lamp2"}}]""");
            }
            return response("end_turn", "[{\"type\":\"text\",\"text\":\"Only Lamp1 is on.\"}]");
        });
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Which lamps are on?");

        String answer = service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(stateTool()), null, "You control a smart home."));

        assertEquals("Only Lamp1 is on.", answer);
        assertEquals(2, toolCalls.size());

        // the second request replays the signed thinking block and returns both results in one user message
        List<AnthropicMessage> second = sentMessages.get(1);
        assertEquals(3, second.size());
        JsonObject thinking = (JsonObject) second.get(1).content().getFirst();
        assertEquals("sig1", thinking.get("signature").getAsString());
        AnthropicMessage results = second.get(2);
        assertEquals("user", results.role());
        assertEquals(2, results.content().size());
        assertEquals("toolu_2", ((AnthropicContentBlock) results.content().get(1)).toolUseId());

        List<ConversationRole> roles = conversation.getMessages().stream().map(Conversation.Message::role).toList();
        assertEquals(List.of(ConversationRole.USER, ConversationRole.THINKING, ConversationRole.TOOL_CALL,
                ConversationRole.TOOL_RETURN, ConversationRole.TOOL_CALL, ConversationRole.TOOL_RETURN,
                ConversationRole.OPENHAB), roles);
        AnthropicLLMToolCall secondCall = AnthropicLLMToolCall.fromJson(conversation.getMessages().get(4).content());
        assertEquals("Item State", secondCall.tool);
        assertEquals("toolu_2", secondCall.id);
        assertEquals(Boolean.TRUE, secondCall.parallel);
    }

    @Test
    public void refusalWithoutTextReturnsLocalizedAnswer() throws Exception {
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any()))
                .thenReturn(response("refusal", "[]"));
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Something harmful");

        String answer = service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home."));

        assertEquals("Sorry, I can't help with that request.", answer);
    }

    @Test
    public void turnLimitStopsEndlessToolLoops() throws Exception {
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any()))
                .thenAnswer(invocation -> response("tool_use", "[{\"type\":\"tool_use\",\"id\":\"toolu_"
                        + System.nanoTime() + "\",\"name\":\"Item_State\",\"input\":{\"item\":\"Lamp1\"}}]"));
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Loop");

        assertThrows(InterpretationException.class, () -> service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(stateTool()), null, "You control a smart home.")));
        verify(apiClient, times(10)).sendMessages(anyList(), anyList(), anyString(), any(), any());
    }

    @Test
    public void apiErrorGivesAShortAnswerAndIsReportedOnTheThing() throws Exception {
        AnthropicApiException error = new AnthropicApiException("Messages request failed with HTTP 400", 400,
                "messages.0.content.0: unexpected `tool_use_id` found in `tool_result` blocks");
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any())).thenThrow(error);
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Hello");

        InterpretationException e = assertThrows(InterpretationException.class, () -> service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home.")));

        String answer = Objects.requireNonNull(e.getMessage());
        assertTrue(answer.startsWith("Sorry"), answer);
        assertFalse(answer.contains("tool_use_id"), "the API's message is for the log, not to be read out");
        verify(handler).reportRequestResult(error);
    }

    @Test
    public void refusedToolCallIsExplainedByTheModel() throws Exception {
        LLMTool readOnlyTool = typedMock(LLMTool.class);
        when(readOnlyTool.getUID()).thenReturn("item-send-command");
        when(readOnlyTool.getParamDescriptions(any())).thenReturn(List.of());
        when(readOnlyTool.call(anyMap(), any()))
                .thenThrow(new UnrecoverableLLMToolException("Item is read-only: Kitchen_Left_Spot_Switch"));
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any())).thenAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            if (sentMessages.size() == 1) {
                return response("tool_use", """
                        [{"type":"tool_use","id":"toolu_1","name":"item-send-command",\
                        "input":{"itemName":"Kitchen_Left_Spot_Switch","command":"ON"}}]""");
            }
            return response("end_turn", "[{\"type\":\"text\",\"text\":\"I'm not allowed to switch that.\"}]");
        });
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Switch on the left kitchen spot");

        String answer = service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(readOnlyTool), null, "You control a smart home."));

        assertEquals("I'm not allowed to switch that.", answer);
        AnthropicContentBlock result = (AnthropicContentBlock) sentMessages.get(1).getLast().content().getFirst();
        assertEquals(Boolean.TRUE, result.isError());
        assertTrue(Objects.requireNonNull(result.content()).contains("read-only"));
    }

    @Test
    public void successfulRequestIsReportedOnTheThing() throws Exception {
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any()))
                .thenReturn(response("end_turn", "[{\"type\":\"text\",\"text\":\"Hi\"}]"));
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Hello");

        service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home."));

        verify(handler).reportRequestResult(null);
    }

    @Test
    public void uninitializedAccountIsReportedAsMissingConfiguration() throws Exception {
        when(handler.getApiClient()).thenReturn(null);
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Hello");

        InterpretationException e = assertThrows(InterpretationException.class, () -> service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home.")));
        assertEquals("Cannot interpret due to missing configuration.", e.getMessage());
    }

    @Test
    public void interpreterIsNamedAfterTheAccountThing() {
        assertEquals("anthropic_test", service.getId());
        assertEquals("Anthropic Claude (Claude)", service.getLabel(Locale.ENGLISH));
    }

    @Test
    public void interpreterIdIsAcceptedByTheRestApi() {
        Thing thing = typedMock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(AnthropicBindingConstants.THING_TYPE_ACCOUNT, "my-account"));
        when(handler.getThing()).thenReturn(thing);

        // the pattern of the REST API's /voice/interpreters/{ids} path
        assertTrue(service.getId().matches("[a-zA-Z_0-9,]+"), service.getId());
        assertEquals("anthropic_my_account", service.getId());
    }

    @Test
    public void requestTimeoutIsLimitedByTheInterpretationTimeout() throws Exception {
        AnthropicConfiguration config = new AnthropicConfiguration();
        config.interpretationTimeout = 5;
        when(handler.getAnthropicConfiguration()).thenReturn(config);
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any()))
                .thenReturn(response("end_turn", "[{\"type\":\"text\",\"text\":\"Done.\"}]"));
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Hello");

        service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home."));

        ArgumentCaptor<AnthropicApiClient.Settings> settings = ArgumentCaptor
                .forClass(AnthropicApiClient.Settings.class);
        verify(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), settings.capture());
        int timeout = Objects.requireNonNull(settings.getValue()).timeoutSeconds();
        assertTrue(timeout > 0 && timeout <= 5, "request timeout " + timeout + " must not exceed 5 s");
    }

    @Test
    public void locationIsSentBehindTheCacheBreakpoint() throws Exception {
        when(apiClient.sendMessages(anyList(), anyList(), anyString(), any(), any()))
                .thenReturn(response("end_turn", "[{\"type\":\"text\",\"text\":\"Done.\"}]"));
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Turn on the light");

        service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), "LivingRoom", "You control a smart home."));

        verify(apiClient).sendMessages(anyList(), anyList(), eq("You control a smart home."),
                eq("Your location (item name): LivingRoom"), any());
    }

    private void answerWith(String... answers) throws Exception {
        List<String> remaining = new ArrayList<>(List.of(answers));
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            return response("end_turn", "[{\"type\":\"text\",\"text\":\"" + remaining.removeFirst() + "\"}]");
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());
    }

    private String ask(String conversationId, String text) throws Exception {
        Conversation conversation = new Conversation(conversationId);
        conversation.addMessage(ConversationRole.USER, text);
        return service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home."));
    }

    private static List<String> texts(List<AnthropicMessage> messages) {
        List<String> texts = new ArrayList<>();
        for (AnthropicMessage message : messages) {
            for (Object block : message.content()) {
                if (block instanceof AnthropicContentBlock contentBlock && contentBlock.text() != null) {
                    texts.add(message.role() + ": " + contentBlock.text());
                }
            }
        }
        return texts;
    }

    private LLMTool commandTool() {
        return new LLMTool() {
            @Override
            public String getUID() {
                return AnthropicHLIService.SEND_COMMAND_TOOL;
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return getUID();
            }

            @Override
            public String getShortDescription(@Nullable Locale locale) {
                return "Sends a command";
            }

            @Override
            public String getDescription(@Nullable Locale locale) {
                return "Sends a command to an item.";
            }

            @Override
            public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
                return List.of();
            }

            @Override
            public String call(Map<String, Object> params, @Nullable Locale locale) {
                sentCommands.add(params.get("itemName") + "=" + params.get("command"));
                return "Sent";
            }
        };
    }

    private static String commandCalls(String... itemNames) {
        List<String> blocks = new ArrayList<>();
        for (String itemName : itemNames) {
            blocks.add("{\"type\":\"tool_use\",\"id\":\"toolu_" + itemName
                    + "\",\"name\":\"item-send-command\",\"input\":{\"itemName\":\"" + itemName
                    + "\",\"command\":\"ON\"}}");
        }
        return "[" + String.join(",", blocks) + "]";
    }

    /**
     * Lets the model answer each request with the given tool calls, then with a text.
     */
    private void modelSends(String toolCalls) throws Exception {
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            AnthropicMessage last = messages.getLast();
            boolean toolResults = last.content().stream()
                    .anyMatch(b -> b instanceof AnthropicContentBlock c && "tool_result".equals(c.type()));
            return toolResults ? response("end_turn", "[{\"type\":\"text\",\"text\":\"OK\"}]")
                    : response("tool_use", toolCalls);
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());
    }

    /** The conversation of the voice dialog or chat that the commands of a test belong to. */
    private Conversation chat = new Conversation("");

    private String command(String text) throws Exception {
        chat.addMessage(ConversationRole.USER, text);
        return service.interpret(Locale.ENGLISH,
                new InterpreterContext(chat, List.of(commandTool()), null, "You control a smart home."));
    }

    private static String lastToolResult(List<AnthropicMessage> messages) {
        for (Object block : messages.getLast().content()) {
            if (block instanceof AnthropicContentBlock contentBlock && "tool_result".equals(contentBlock.type())) {
                return String.valueOf(contentBlock.content());
            }
        }
        return "";
    }

    @Test
    public void commandToOneDeviceIsSentRightAway() throws Exception {
        modelSends(commandCalls("Hall_Light"));

        command("Turn on the hall light");

        assertEquals(List.of("Hall_Light=ON"), sentCommands);
    }

    @Test
    public void commandsToSeveralDevicesWaitForConfirmation() throws Exception {
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        twoLights();

        assertEquals("This would switch on 2 lights. Should I go ahead?",
                command("Turn on the hall and kitchen lights"));

        // openHAB asks without another request
        assertEquals(1, sentMessages.size());
        assertEquals(List.of(), sentCommands);

        command("Yes");

        assertEquals(List.of("Hall_Light=ON", "Kitchen_Light=ON"), sentCommands);
    }

    @Test
    public void commandToAGroupCountsItsDevices() throws Exception {
        GroupItem lights = new GroupItem("Lights");
        for (int i = 1; i <= 35; i++) {
            lights.addMember(new SwitchItem("Light_" + i));
        }
        when(itemRegistry.get("Lights")).thenReturn(lights);
        modelSends(commandCalls("Lights"));

        assertEquals("This would switch on 35 devices. Should I go ahead?", command("Turn the whole light on"));

        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void anotherQuestionIsNoConfirmation() throws Exception {
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        command("Is the hall light on?");

        assertEquals(List.of(), sentCommands);
    }

    /**
     * Lets the model answer the first request with a question instead of commands, and the check with the given calls.
     */
    private void modelAsks(String question, String stopReason, String answerToCheck) throws Exception {
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            return sentMessages.size() == 1
                    ? response("end_turn", "[{\"type\":\"text\",\"text\":\"" + question + "\"}]")
                    : response(stopReason, answerToCheck);
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());
    }

    @Test
    public void questionWithoutCommandsIsReplacedByOneAboutTheExactCommands() throws Exception {
        modelAsks("The hall light is off. Should I switch the lights on?", "tool_use", commandCalls("Hall_Light"));

        assertEquals("The hall light is off. This would switch on Hall Light. Should I go ahead?",
                command("Is the hall light on?"));

        // a single device would normally be switched without a question, but the user has not agreed yet
        assertEquals(List.of(), sentCommands);
        modelSends(commandCalls("Hall_Light"));
        command("Yes");
        assertEquals(List.of("Hall_Light=ON"), sentCommands);
    }

    @Test
    public void questionAboutTheDeviceIsKept() throws Exception {
        modelAsks("Which light do you mean?", "end_turn", "[{\"type\":\"text\",\"text\":\"OK\"}]");

        assertEquals("Which light do you mean?", command("Turn on the light"));

        // a choice has no commands to ask for
        assertEquals(1, sentMessages.size());
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void questionIsKeptIfTheCheckFails() throws Exception {
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            if (sentMessages.size() > 1) {
                throw new AnthropicApiException("Overloaded", 529, "Overloaded");
            }
            return response("end_turn", "[{\"type\":\"text\",\"text\":\"Should I switch it on?\"}]");
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());

        assertEquals("Should I switch it on?", command("Turn on the light"));
    }

    @Test
    public void modelCannotConfirmItsOwnCommands() throws Exception {
        // the model repeats the held back calls within the same request instead of asking
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            return sentMessages.size() < 3 ? response("tool_use", commandCalls("Hall_Light", "Kitchen_Light"))
                    : response("end_turn", "[{\"type\":\"text\",\"text\":\"OK\"}]");
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());

        command("Turn on the hall and kitchen lights");

        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void confirmationExpires() throws Exception {
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        clock.advance(CommandConfirmation.EXPIRY.plusSeconds(1));
        command("Yes");

        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void answerInBetweenIsNoConfirmation() throws Exception {
        twoLights();
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        // another interpreter (for example a local one) answers something else in the same conversation
        chat.addMessage(ConversationRole.USER, "What time is it?");
        chat.addMessage(ConversationRole.OPENHAB, "It is ten.");

        assertEquals("This would switch on 2 lights. Should I go ahead?", command("Yes"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void refusalHandledElsewhereIsNoConfirmationOfTheSameRequest() throws Exception {
        twoLights();
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        // a rule answered the "no" without asking the model
        chat.addMessage(ConversationRole.USER, "No");
        chat.addMessage(ConversationRole.OPENHAB, "Okay, I won't.");

        assertEquals("This would switch on 2 lights. Should I go ahead?",
                command("Turn on the hall and kitchen lights"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void clearedConversationIsNoConfirmation() throws Exception {
        twoLights();
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        // the conversation expired and starts again
        chat = new Conversation("");

        assertEquals("This would switch on 2 lights. Should I go ahead?", command("Yes"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void confirmationRightAfterTheQuestionIsSent() throws Exception {
        twoLights();
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");
        command("Yes, go ahead");

        assertEquals(List.of("Hall_Light=ON", "Kitchen_Light=ON"), sentCommands);
    }

    /** Two lights that need a confirmation, as with any two devices. */
    private void twoLights() {
        config.confirmLightsAbove = 1;
        when(itemRegistry.get("Hall_Light")).thenReturn(new SwitchItem("Hall_Light"));
        when(itemRegistry.get("Kitchen_Light")).thenReturn(new SwitchItem("Kitchen_Light"));
    }

    private String[] lights(int count) {
        String[] names = new String[count];
        for (int i = 0; i < count; i++) {
            names[i] = "Light_" + (i + 1);
            when(itemRegistry.get(names[i])).thenReturn(new SwitchItem(names[i]));
        }
        return names;
    }

    private void device(String name) {
        when(itemRegistry.get(name)).thenReturn(new SwitchItem(name));
    }

    @Test
    public void fifteenLightsAreSwitchedWithoutAsking() throws Exception {
        modelSends(commandCalls(lights(15)));

        command("Turn on the lights downstairs");

        assertEquals(15, sentCommands.size());
    }

    @Test
    public void sixteenLightsWaitForConfirmation() throws Exception {
        modelSends(commandCalls(lights(16)));

        assertEquals("This would switch on 16 lights. Should I go ahead?", command("Turn on all lights"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void twoLightsAreSwitchedWithoutAsking() throws Exception {
        modelSends(commandCalls(lights(2)));

        command("Turn on the kitchen lights");

        assertEquals(List.of("Light_1=ON", "Light_2=ON"), sentCommands);
    }

    @Test
    public void lightAndAnotherDeviceWaitForConfirmation() throws Exception {
        String[] light = lights(1);
        device("Kitchen_Fan");
        modelSends(commandCalls(light[0], "Kitchen_Fan"));

        assertEquals("This would switch on 2 devices. Should I go ahead?", command("Turn on the light and the fan"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void twoOtherDevicesWaitForConfirmation() throws Exception {
        device("Kitchen_Fan");
        device("Bathroom_Fan");
        modelSends(commandCalls("Kitchen_Fan", "Bathroom_Fan"));

        assertEquals("This would switch on 2 devices. Should I go ahead?", command("Turn on the fans"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void membersOfALightGroupAreLights() throws Exception {
        GroupItem group = new GroupItem("gLights_Kitchen", new SwitchItem("base"));
        for (String name : List.of("Kitchen_Switch_1", "Kitchen_Switch_2")) {
            SwitchItem item = new SwitchItem(name);
            item.addGroupName(group.getName());
            group.addMember(item);
            when(itemRegistry.get(name)).thenReturn(item);
        }
        when(itemRegistry.get(group.getName())).thenReturn(group);
        modelSends(commandCalls(group.getName()));

        command("Turn on the kitchen lights");

        assertEquals(List.of("gLights_Kitchen=ON"), sentCommands);
    }

    @Test
    public void coffeeMakerIsNoLightEvenInALightGroup() throws Exception {
        GroupItem group = new GroupItem("gLights_Kitchen", new SwitchItem("base"));
        for (String name : List.of("Kitchen_Sink_Switch_Lights", "Kitchen_Sink_Switch_Coffee")) {
            SwitchItem item = new SwitchItem(name);
            item.addGroupName(group.getName());
            group.addMember(item);
            when(itemRegistry.get(name)).thenReturn(item);
        }
        when(itemRegistry.get(group.getName())).thenReturn(group);
        modelSends(commandCalls(group.getName()));

        assertEquals("This would switch on 2 devices. Should I go ahead?", command("Turn on the kitchen lights"));
        assertEquals(List.of(), sentCommands);
    }

    @Test
    public void lightsNeedConfirmationWithoutTheirOwnLimit() throws Exception {
        config.confirmLightsAbove = 0;
        modelSends(commandCalls(lights(2)));

        assertEquals("This would switch on 2 lights. Should I go ahead?", command("Turn on the kitchen lights"));
    }

    private static final AnthropicApiClient.Settings NO_THINKING = new AnthropicApiClient.Settings("claude-haiku-5-5",
            1000, "low", false, true, 120);
    private final List<AnthropicApiClient.Settings> sentSettings = new ArrayList<>();
    private final List<List<String>> sentToolNames = new ArrayList<>();

    private static final String THINKING_CALL = "[{\"type\":\"tool_use\",\"id\":\"toolu_think\",\"name\":\""
            + AnthropicHLIService.THINKING_TOOL + "\",\"input\":{}}]";

    /**
     * Without thinking: answers each request in turn with the given responses, recording what was sent.
     */
    private void respond(AnthropicResponse... responses) throws Exception {
        when(handler.getSettings(any(), any(), any(), any())).thenReturn(NO_THINKING);
        List<AnthropicResponse> remaining = new ArrayList<>(List.of(responses));
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            List<AnthropicTool> anthropicTools = invocation.getArgument(1);
            sentMessages.add(List.copyOf(messages));
            sentToolNames.add(anthropicTools.stream().map(AnthropicTool::name).toList());
            sentSettings.add(invocation.getArgument(4));
            return remaining.removeFirst();
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());
    }

    private static AnthropicResponse text(String text) {
        return response("end_turn", "[{\"type\":\"text\",\"text\":\"" + text + "\"}]");
    }

    @Test
    public void simpleRequestIsNotSentAgain() throws Exception {
        respond(text("It is ten."));

        assertEquals("It is ten.", command("What time is it?"));

        assertEquals(1, sentMessages.size());
        assertTrue(sentToolNames.getFirst().contains(AnthropicHLIService.THINKING_TOOL));
        assertFalse(sentSettings.getFirst().thinking());
        verify(handler, never()).triggerStatus(anyString());
    }

    @Test
    public void requestForThinkingSendsTheRequestAgainWithThinking() throws Exception {
        respond(response("tool_use", THINKING_CALL), text("About 150 km."));
        chat = new Conversation("satellite");

        assertEquals("About 150 km.", command("How far can the CLA drive?"));

        verify(handler, times(1)).triggerStatus("THINKING:satellite");
        assertEquals(2, sentMessages.size());
        // the same request again: the call for thinking is neither sent nor recorded
        assertEquals(sentMessages.get(0), sentMessages.get(1));
        assertTrue(sentSettings.get(1).thinking());
        assertEquals(AnthropicHLIService.THINKING_EFFORT, sentSettings.get(1).effort());
        assertTrue(chat.getMessages().stream().noneMatch(m -> m.role() == ConversationRole.TOOL_CALL));
    }

    @Test
    public void thinkingIsTriggeredOnlyOncePerRequest() throws Exception {
        respond(response("tool_use", THINKING_CALL), response("tool_use", THINKING_CALL), text("Done."));

        assertEquals("Done.", command("Plan the evening lights"));

        verify(handler, times(1)).triggerStatus("THINKING");
        assertEquals(3, sentMessages.size());
        assertEquals("Thinking is already on. Continue with the request.", lastToolResult(sentMessages.get(2)));
        assertTrue(chat.getMessages().stream().noneMatch(m -> m.role() == ConversationRole.TOOL_CALL));
    }

    @Test
    public void thinkingExtendsTheInterpretationTimeout() throws Exception {
        config.interpretationTimeout = 5;
        respond(response("tool_use", THINKING_CALL), text("Done."));

        command("Compare the energy of both cars");

        assertTrue(sentSettings.get(0).timeoutSeconds() <= 5);
        assertTrue(sentSettings.get(1).timeoutSeconds() > 60,
                "the thinking pass may take up to " + AnthropicHLIService.THINKING_INTERPRETATION_TIMEOUT + " s");
    }

    @Test
    public void confirmationAskedAfterThinkingWorks() throws Exception {
        twoLights();
        respond(response("tool_use", THINKING_CALL),
                response("tool_use",
                        "[{\"type\":\"thinking\",\"thinking\":\"Both lights.\",\"signature\":\"s\"},"
                                + commandCalls("Hall_Light", "Kitchen_Light").substring(1)),
                response("tool_use", commandCalls("Hall_Light", "Kitchen_Light")), text("Both are on."));

        assertEquals("This would switch on 2 lights. Should I go ahead?",
                command("Turn on the lights where we usually sit in the evening"));
        assertEquals(List.of(), sentCommands);
        // a summary of thinking may follow the question in the conversation
        chat.addMessage(ConversationRole.THINKING, "Waiting for the user.");

        command("Yes");

        assertEquals(List.of("Hall_Light=ON", "Kitchen_Light=ON"), sentCommands);
    }

    @Test
    public void confirmationCanBeDisabled() throws Exception {
        config.confirmMultipleDevices = false;
        modelSends(commandCalls("Hall_Light", "Kitchen_Light"));

        command("Turn on the hall and kitchen lights");

        assertEquals(List.of("Hall_Light=ON", "Kitchen_Light=ON"), sentCommands);
    }

    @Test
    public void unlockingIsRefused() throws Exception {
        SwitchItem lock = new SwitchItem("Front_Door_Lock");
        when(itemRegistry.get("Front_Door_Lock")).thenReturn(lock);
        doAnswer(invocation -> {
            List<AnthropicMessage> messages = invocation.getArgument(0);
            sentMessages.add(List.copyOf(messages));
            return sentMessages.size() == 1
                    ? response("tool_use",
                            "[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"item-send-command\","
                                    + "\"input\":{\"itemName\":\"Front_Door_Lock\",\"command\":\"OFF\"}}]")
                    : response("end_turn", "[{\"type\":\"text\",\"text\":\"I can't do that.\"}]");
        }).when(apiClient).sendMessages(anyList(), anyList(), anyString(), any(), any());

        command("Hey, open up!");

        assertEquals(List.of(), sentCommands);
        assertTrue(lastToolResult(sentMessages.get(1)).contains("Refused for safety"));
    }
}
