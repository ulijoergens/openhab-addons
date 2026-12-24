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

import static org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock.TYPE_TOOL_RESULT;
import static org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock.TYPE_TOOL_USE;
import static org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage.ROLE_ASSISTANT;
import static org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage.ROLE_USER;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicTool;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;

import com.google.gson.JsonSyntaxException;

/**
 * The {@link AnthropicMessageMapper} converts openHAB conversations and LLM tools into the Messages API format.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public final class AnthropicMessageMapper {
    private static final int MAX_TOOL_NAME_LENGTH = 64;

    private AnthropicMessageMapper() {
    }

    /**
     * Returns the Messages API tool name for an {@link LLMTool} UID.
     * Tool names are restricted to {@code [a-zA-Z0-9_-]{1,64}}, while core tool UIDs may contain spaces.
     */
    public static String toolName(String uid) {
        String name = uid.replaceAll("[^a-zA-Z0-9_-]", "_");
        if (name.isEmpty()) {
            name = "_";
        }
        return name.length() > MAX_TOOL_NAME_LENGTH ? name.substring(0, MAX_TOOL_NAME_LENGTH) : name;
    }

    /**
     * Converts the openHAB LLM tools to Messages API tool definitions, sorted by UID.
     * <p>
     * Tools are the first part of the cached prompt prefix. The tool registry does not guarantee an order, so the
     * tools are sorted to keep the prefix identical between requests.
     */
    public static List<AnthropicTool> toTools(Collection<LLMTool> tools) {
        List<AnthropicTool> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        List<LLMTool> sortedTools = tools.stream().sorted(Comparator.comparing(LLMTool::getUID)).toList();
        for (LLMTool tool : sortedTools) {
            String name = toolName(tool.getUID());
            if (!names.add(name)) {
                // two UIDs mapping to the same name could not be told apart in the model's tool calls
                continue;
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            List<String> required = new ArrayList<>();
            for (LLMToolParam param : tool.getParamDescriptions(null)) {
                Map<String, Object> property = new LinkedHashMap<>();
                property.put("type", param.type().name().toLowerCase(Locale.ROOT));
                property.put("description", param.description());
                if (!param.options().isEmpty()) {
                    property.put("enum", param.options());
                }
                properties.put(param.name(), property);
                if (param.required()) {
                    required.add(param.name());
                }
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            if (!required.isEmpty()) {
                schema.put("required", required);
            }
            result.add(new AnthropicTool(name, tool.getDescription(null), schema));
        }
        return result;
    }

    /**
     * Converts a stored openHAB conversation into the {@code messages} of a Messages API request.
     * <p>
     * The conversation drops its oldest messages once it is full, and a failed request can leave a tool call
     * without its result. The API rejects such histories, so tool calls without results, results without calls
     * and leading non-user messages are removed, and consecutive messages of the same role are merged.
     * Thinking is not replayed: it is only required within the tool round that produced it, which the
     * interpreter keeps in memory.
     *
     * @param history the conversation messages, oldest first
     * @return the messages to send
     */
    public static List<AnthropicMessage> toMessages(List<Conversation.Message> history) {
        List<AnthropicMessage> messages = new ArrayList<>();
        @Nullable
        String pendingToolUseId = null;

        for (Conversation.Message message : history) {
            switch (message.role()) {
                case USER -> {
                    pendingToolUseId = null;
                    if (!message.content().isBlank()) {
                        append(messages, ROLE_USER, AnthropicContentBlock.text(message.content()));
                    }
                }
                case OPENHAB -> {
                    pendingToolUseId = null;
                    if (!message.content().isBlank()) {
                        append(messages, ROLE_ASSISTANT, AnthropicContentBlock.text(message.content()));
                    }
                }
                case TOOL_CALL -> {
                    AnthropicLLMToolCall call;
                    try {
                        call = AnthropicLLMToolCall.fromJson(message.content());
                    } catch (JsonSyntaxException e) {
                        // not written by this binding, e.g. after switching interpreters; skip it with its result
                        pendingToolUseId = null;
                        continue;
                    }
                    String id = call.id;
                    if (id == null || id.isBlank()) {
                        id = "toolu_openhab_" + message.id();
                    }
                    AnthropicContentBlock toolUse = AnthropicContentBlock.toolUse(id, toolName(call.tool), call.params);
                    AnthropicMessage parallelTurn = Boolean.TRUE.equals(call.parallel) ? findToolUseTurn(messages)
                            : null;
                    if (parallelTurn != null) {
                        parallelTurn.content().add(toolUse);
                    } else {
                        append(messages, ROLE_ASSISTANT, toolUse);
                    }
                    pendingToolUseId = id;
                }
                case TOOL_RETURN -> {
                    if (pendingToolUseId == null) {
                        continue;
                    }
                    boolean isError = message.content().startsWith(AnthropicToolResult.ERROR_PREFIX);
                    append(messages, ROLE_USER,
                            AnthropicContentBlock.toolResult(pendingToolUseId, message.content(), isError));
                    pendingToolUseId = null;
                }
                case THINKING -> {
                    // not replayed, see Javadoc
                }
            }
        }
        return sanitize(messages);
    }

    /**
     * Returns the assistant message holding the tool calls answered by the trailing user message, or null if the
     * messages do not end in such a pair (e.g. after the conversation dropped old messages).
     */
    private static @Nullable AnthropicMessage findToolUseTurn(List<AnthropicMessage> messages) {
        if (messages.size() < 2) {
            return null;
        }
        AnthropicMessage last = messages.getLast();
        AnthropicMessage previous = messages.get(messages.size() - 2);
        if (ROLE_USER.equals(last.role()) && last.content().stream().allMatch(b -> isType(b, TYPE_TOOL_RESULT))
                && ROLE_ASSISTANT.equals(previous.role())
                && previous.content().stream().anyMatch(b -> isType(b, TYPE_TOOL_USE))) {
            return previous;
        }
        return null;
    }

    private static void append(List<AnthropicMessage> messages, String role, Object block) {
        if (!messages.isEmpty() && role.equals(messages.getLast().role())) {
            messages.getLast().content().add(block);
        } else {
            messages.add(AnthropicMessage.of(role, List.of(block)));
        }
    }

    /**
     * Repairs the message sequence until it is stable.
     * <p>
     * Each repair can expose a new problem: dropping a leading assistant turn orphans the tool results that answered
     * it, and dropping an emptied user turn can make an assistant turn lead again. The passes are repeated until no
     * block is removed, which ends after at most one pass per message.
     */
    private static List<AnthropicMessage> sanitize(List<AnthropicMessage> input) {
        List<AnthropicMessage> messages = input;
        int blocks;
        do {
            blocks = countBlocks(messages);
            messages = mergeAndTrim(removeUnmatchedToolBlocks(mergeAndTrim(messages)));
        } while (countBlocks(messages) != blocks);
        return messages;
    }

    /**
     * Removes tool calls not answered by the next user turn and tool results not answering the previous assistant
     * turn.
     */
    private static List<AnthropicMessage> removeUnmatchedToolBlocks(List<AnthropicMessage> messages) {
        for (int i = 0; i < messages.size(); i++) {
            AnthropicMessage message = messages.get(i);
            if (ROLE_ASSISTANT.equals(message.role())) {
                AnthropicMessage next = i + 1 < messages.size() ? messages.get(i + 1) : null;
                Set<String> resultIds = next != null && ROLE_USER.equals(next.role()) ? ids(next, TYPE_TOOL_RESULT)
                        : Set.of();
                message.content().removeIf(
                        b -> isType(b, TYPE_TOOL_USE) && !resultIds.contains(((AnthropicContentBlock) b).id()));
            } else {
                AnthropicMessage previous = i > 0 ? messages.get(i - 1) : null;
                Set<String> toolUseIds = previous != null && ROLE_ASSISTANT.equals(previous.role())
                        ? ids(previous, TYPE_TOOL_USE)
                        : Set.of();
                message.content().removeIf(b -> isType(b, TYPE_TOOL_RESULT)
                        && !toolUseIds.contains(((AnthropicContentBlock) b).toolUseId()));
            }
        }
        return messages;
    }

    /**
     * Drops empty turns and leading non-user turns, and merges consecutive turns of the same role.
     */
    private static List<AnthropicMessage> mergeAndTrim(List<AnthropicMessage> messages) {
        List<AnthropicMessage> result = new ArrayList<>();
        for (AnthropicMessage message : messages) {
            if (message.content().isEmpty() || (result.isEmpty() && !ROLE_USER.equals(message.role()))) {
                continue;
            }
            if (!result.isEmpty() && message.role().equals(result.getLast().role())) {
                result.getLast().content().addAll(message.content());
            } else {
                result.add(message);
            }
        }
        return result;
    }

    private static int countBlocks(List<AnthropicMessage> messages) {
        return messages.stream().mapToInt(m -> m.content().size()).sum();
    }

    private static Set<String> ids(AnthropicMessage message, String type) {
        Set<String> ids = new HashSet<>();
        for (Object block : message.content()) {
            if (block instanceof AnthropicContentBlock contentBlock && type.equals(contentBlock.type())) {
                String id = TYPE_TOOL_USE.equals(type) ? contentBlock.id() : contentBlock.toolUseId();
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private static boolean isType(Object block, String type) {
        return block instanceof AnthropicContentBlock contentBlock && type.equals(contentBlock.type());
    }
}
