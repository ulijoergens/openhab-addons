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
package org.openhab.binding.anthropic.internal.api;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicTool;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParamType;

/**
 * Tests how {@link AnthropicMessageMapper} turns a stored conversation into Messages API messages.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicMessageMapperTest {

    private static Conversation.Message msg(int id, ConversationRole role, String content) {
        return new Conversation.Message(id, role, content);
    }

    private static String call(String tool, String item, String id, @Nullable Boolean parallel) {
        return new AnthropicLLMToolCall(tool, Map.of("item", item), id, parallel).toJson();
    }

    private static AnthropicContentBlock block(AnthropicMessage message, int index) {
        return (AnthropicContentBlock) message.content().get(index);
    }

    @Test
    public void textTurnsMapToAlternatingRoles() {
        List<AnthropicMessage> messages = AnthropicMessageMapper.toMessages(
                List.of(msg(0, ConversationRole.USER, "Hello"), msg(1, ConversationRole.THINKING, "pondering"),
                        msg(2, ConversationRole.OPENHAB, "Hi!"), msg(3, ConversationRole.USER, "Lights on")));

        assertEquals(3, messages.size());
        assertEquals("user", messages.get(0).role());
        assertEquals("Hello", block(messages.get(0), 0).text());
        assertEquals("assistant", messages.get(1).role());
        assertEquals(1, messages.get(1).content().size(), "thinking must not be replayed");
        assertEquals("Hi!", block(messages.get(1), 0).text());
        assertEquals("Lights on", block(messages.get(2), 0).text());
    }

    @Test
    public void parallelToolCallsAreReplayedAsOneAssistantAndOneUserTurn() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(0, ConversationRole.USER, "Which lamps are on?"),
                        msg(1, ConversationRole.TOOL_CALL, call("Item State", "Lamp1", "toolu_1", null)),
                        msg(2, ConversationRole.TOOL_RETURN, "ON"),
                        msg(3, ConversationRole.TOOL_CALL, call("Item State", "Lamp2", "toolu_2", Boolean.TRUE)),
                        msg(4, ConversationRole.TOOL_RETURN, "OFF"), msg(5, ConversationRole.OPENHAB, "Lamp1 is on.")));

        assertEquals(4, messages.size());
        AnthropicMessage calls = messages.get(1);
        assertEquals("assistant", calls.role());
        assertEquals(2, calls.content().size());
        assertEquals("tool_use", block(calls, 0).type());
        assertEquals("Item_State", block(calls, 0).name());
        assertEquals("toolu_1", block(calls, 0).id());
        assertEquals("toolu_2", block(calls, 1).id());

        AnthropicMessage results = messages.get(2);
        assertEquals("user", results.role());
        assertEquals(2, results.content().size());
        assertEquals("toolu_1", block(results, 0).toolUseId());
        assertEquals("ON", block(results, 0).content());
        assertEquals("toolu_2", block(results, 1).toolUseId());
        assertEquals("assistant", messages.get(3).role());
    }

    @Test
    public void sequentialToolCallsKeepTheirOwnTurns() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(0, ConversationRole.USER, "Turn on the lamp"),
                        msg(1, ConversationRole.TOOL_CALL, call("Find Items", "lamp", "toolu_1", null)),
                        msg(2, ConversationRole.TOOL_RETURN, "Lamp1"),
                        msg(3, ConversationRole.TOOL_CALL, call("Send Command", "Lamp1", "toolu_2", null)),
                        msg(4, ConversationRole.TOOL_RETURN, "Error: Item not found")));

        assertEquals(5, messages.size());
        assertEquals(List.of("user", "assistant", "user", "assistant", "user"),
                messages.stream().map(AnthropicMessage::role).toList());
        assertEquals(Boolean.TRUE, block(messages.get(4), 0).isError());
    }

    @Test
    public void historyTrimmedInsideAToolRoundStartsWithAUserText() {
        // the conversation dropped the user message and the tool call, keeping only the tool result
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(7, ConversationRole.TOOL_RETURN, "ON"),
                        msg(8, ConversationRole.OPENHAB, "It is on."), msg(9, ConversationRole.USER, "Thanks")));

        assertEquals(1, messages.size());
        assertEquals("user", messages.getFirst().role());
        assertEquals("Thanks", block(messages.getFirst(), 0).text());
    }

    @Test
    public void historyTrimmedBeforeAToolCallDropsTheWholeToolRound() {
        // the conversation dropped the user message, keeping the tool call and its result (field-test failure:
        // "unexpected tool_use_id found in tool_result blocks")
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(10, ConversationRole.TOOL_CALL, call("Item State", "Lamp1", "toolu_1", null)),
                        msg(11, ConversationRole.TOOL_RETURN, "ON"), msg(12, ConversationRole.OPENHAB, "It is on."),
                        msg(13, ConversationRole.USER, "Switch it off")));

        assertValidSequence(messages);
        assertEquals(1, messages.size());
        assertEquals("Switch it off", block(messages.getFirst(), 0).text());
    }

    @Test
    public void historyTrimmedInsideSequentialToolCallsDropsTheRestOfTheRound() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(20, ConversationRole.TOOL_RETURN, "Lamp1"),
                        msg(21, ConversationRole.TOOL_CALL, call("Send Command", "Lamp1", "toolu_2", null)),
                        msg(22, ConversationRole.TOOL_RETURN, "Done"),
                        msg(23, ConversationRole.TOOL_CALL, call("Item State", "Lamp1", "toolu_3", null)),
                        msg(24, ConversationRole.TOOL_RETURN, "ON"), msg(25, ConversationRole.OPENHAB, "Lamp1 is on."),
                        msg(26, ConversationRole.USER, "Thanks")));

        assertValidSequence(messages);
        assertEquals(1, messages.size());
        assertEquals("Thanks", block(messages.getFirst(), 0).text());
    }

    @Test
    public void historyTrimmedInsideParallelToolCallsDropsTheRound() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(30, ConversationRole.TOOL_CALL, call("Item State", "Lamp1", "toolu_1", null)),
                        msg(31, ConversationRole.TOOL_RETURN, "ON"),
                        msg(32, ConversationRole.TOOL_CALL, call("Item State", "Lamp2", "toolu_2", Boolean.TRUE)),
                        msg(33, ConversationRole.TOOL_RETURN, "OFF"), msg(34, ConversationRole.OPENHAB, "One is on."),
                        msg(35, ConversationRole.USER, "Which one?"), msg(36, ConversationRole.OPENHAB, "Lamp1."),
                        msg(37, ConversationRole.USER, "Switch it off")));

        assertValidSequence(messages);
        assertEquals(List.of("user", "assistant", "user"), messages.stream().map(AnthropicMessage::role).toList());
        assertEquals("Which one?", block(messages.getFirst(), 0).text());
    }

    @Test
    public void everyCutOfALongHistoryGivesAValidSequence() {
        List<Conversation.Message> full = new java.util.ArrayList<>();
        int id = 0;
        for (int round = 0; round < 4; round++) {
            full.add(msg(id++, ConversationRole.USER, "Question " + round));
            full.add(msg(id++, ConversationRole.TOOL_CALL, call("Item State", "A" + round, "toolu_a" + round, null)));
            full.add(msg(id++, ConversationRole.TOOL_RETURN, "ON"));
            full.add(msg(id++, ConversationRole.TOOL_CALL,
                    call("Item State", "B" + round, "toolu_b" + round, Boolean.TRUE)));
            full.add(msg(id++, ConversationRole.TOOL_RETURN, "OFF"));
            full.add(msg(id++, ConversationRole.TOOL_CALL, call("Send Command", "C" + round, "toolu_c" + round, null)));
            full.add(msg(id++, ConversationRole.TOOL_RETURN, "Done"));
            full.add(msg(id++, ConversationRole.OPENHAB, "Answer " + round));
        }
        for (int cut = 0; cut < full.size(); cut++) {
            assertValidSequence(AnthropicMessageMapper.toMessages(full.subList(cut, full.size())));
        }
    }

    /**
     * Checks the rules the Messages API enforces on a history: it starts with a user turn, roles alternate, every
     * tool result answers a tool call of the previous turn and every tool call is answered by the next turn.
     */
    private static void assertValidSequence(List<AnthropicMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }
        assertEquals("user", messages.getFirst().role());
        for (int i = 0; i < messages.size(); i++) {
            AnthropicMessage message = messages.get(i);
            assertFalse(message.content().isEmpty());
            if (i > 0) {
                assertNotEquals(messages.get(i - 1).role(), message.role());
            }
            for (Object o : message.content()) {
                AnthropicContentBlock b = (AnthropicContentBlock) o;
                if (AnthropicContentBlock.TYPE_TOOL_RESULT.equals(b.type())) {
                    AnthropicMessage previous = messages.get(i - 1);
                    assertTrue(previous.content().stream().map(AnthropicContentBlock.class::cast)
                            .anyMatch(p -> Objects.equals(p.id(), b.toolUseId())), "orphaned tool result");
                } else if (AnthropicContentBlock.TYPE_TOOL_USE.equals(b.type())) {
                    assertTrue(i + 1 < messages.size(), "unanswered tool call");
                    assertTrue(messages.get(i + 1).content().stream().map(AnthropicContentBlock.class::cast)
                            .anyMatch(n -> Objects.equals(n.toolUseId(), b.id())), "unanswered tool call");
                }
            }
        }
    }

    @Test
    public void toolCallWithoutResultIsDropped() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(0, ConversationRole.USER, "Lamp on"),
                        msg(1, ConversationRole.TOOL_CALL, call("Send Command", "Lamp1", "toolu_1", null)),
                        msg(2, ConversationRole.USER, "Hello?")));

        assertEquals(1, messages.size());
        AnthropicMessage user = messages.getFirst();
        assertEquals(2, user.content().size());
        assertEquals("Lamp on", block(user, 0).text());
        assertEquals("Hello?", block(user, 1).text());
    }

    @Test
    public void toolCallWithoutIdGetsAStableGeneratedId() {
        List<AnthropicMessage> messages = AnthropicMessageMapper
                .toMessages(List.of(msg(0, ConversationRole.USER, "Lamp on"),
                        msg(1, ConversationRole.TOOL_CALL,
                                new AnthropicLLMToolCall("Send Command", Map.of(), null, null).toJson()),
                        msg(2, ConversationRole.TOOL_RETURN, "Done")));

        assertEquals(3, messages.size());
        assertEquals(block(messages.get(1), 0).id(), block(messages.get(2), 0).toolUseId());
    }

    @Test
    public void toolNamesAreSanitized() {
        assertEquals("Find_Items", AnthropicMessageMapper.toolName("Find Items"));
        assertEquals("Date___Time", AnthropicMessageMapper.toolName("Date & Time"));
        assertEquals(64, AnthropicMessageMapper.toolName("x".repeat(100)).length());
    }

    @Test
    public void toolsMapToJsonSchema() {
        LLMTool tool = new LLMTool() {
            @Override
            public String getUID() {
                return "Send Command";
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return "Send Command";
            }

            @Override
            public String getShortDescription(@Nullable Locale locale) {
                return "Sends a command";
            }

            @Override
            public String getDescription(@Nullable Locale locale) {
                return "Sends a command to an Item.";
            }

            @Override
            public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
                return List.of(new LLMToolParam("item", LLMToolParamType.STRING, "The Item name", List.of(), true),
                        new LLMToolParam("command", LLMToolParamType.STRING, "The command", List.of("ON", "OFF"),
                                false));
            }

            @Override
            public String call(Map<String, Object> params, @Nullable Locale locale) {
                return "";
            }
        };

        List<AnthropicTool> tools = AnthropicMessageMapper.toTools(List.of(tool));

        assertEquals(1, tools.size());
        AnthropicTool result = tools.getFirst();
        assertEquals("Send_Command", result.name());
        assertEquals("Sends a command to an Item.", result.description());
        assertEquals("object", result.inputSchema().get("type"));
        assertEquals(List.of("item"), result.inputSchema().get("required"));
        Map<?, ?> properties = (Map<?, ?>) Objects.requireNonNull(result.inputSchema().get("properties"));
        Map<?, ?> command = (Map<?, ?>) Objects.requireNonNull(properties.get("command"));
        assertEquals("string", command.get("type"));
        assertEquals(List.of("ON", "OFF"), command.get("enum"));
    }

    @Test
    public void toolsAreSortedByUid() {
        List<AnthropicTool> tools = AnthropicMessageMapper
                .toTools(List.of(namedTool("Send Command"), namedTool("Find Items"), namedTool("Item State")));

        assertEquals(List.of("Find_Items", "Item_State", "Send_Command"),
                tools.stream().map(AnthropicTool::name).toList());
    }

    private static LLMTool namedTool(String uid) {
        return new LLMTool() {
            @Override
            public String getUID() {
                return uid;
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return uid;
            }

            @Override
            public String getShortDescription(@Nullable Locale locale) {
                return uid;
            }

            @Override
            public String getDescription(@Nullable Locale locale) {
                return uid;
            }

            @Override
            public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
                return List.of();
            }

            @Override
            public String call(Map<String, Object> params, @Nullable Locale locale) {
                return "";
            }
        };
    }
}
