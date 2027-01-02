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
import org.openhab.core.i18n.TranslationProvider;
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
        when(handler.getAnthropicConfiguration()).thenReturn(new AnthropicConfiguration());
        when(handler.getSettings(any(), any(), any(), any())).thenReturn(SETTINGS);

        TranslationProvider i18n = typedMock(TranslationProvider.class);
        when(i18n.getText(any(), anyString(), anyString(), any())).thenAnswer(i -> i.getArgument(2));
        BundleContext context = typedMock(BundleContext.class);
        when(context.getBundle()).thenReturn(typedMock(Bundle.class));

        Thing thing = typedMock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(AnthropicBindingConstants.THING_TYPE_ACCOUNT, "test"));
        when(thing.getLabel()).thenReturn("Claude");
        when(handler.getThing()).thenReturn(thing);

        service = new AnthropicHLIService(handler, i18n, context.getBundle());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
        conversation.addMessage(ConversationRole.USER, "Hello");

        service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, "You control a smart home."));

        verify(handler).reportRequestResult(null);
    }

    @Test
    public void uninitializedAccountIsReportedAsMissingConfiguration() throws Exception {
        when(handler.getApiClient()).thenReturn(null);
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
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
        Conversation conversation = new Conversation("test", null, Clock.systemUTC());
        conversation.addMessage(ConversationRole.USER, "Turn on the light");

        service.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), "LivingRoom", "You control a smart home."));

        verify(apiClient).sendMessages(anyList(), anyList(), eq("You control a smart home."),
                eq("Your location (item name): LivingRoom"), any());
    }
}
