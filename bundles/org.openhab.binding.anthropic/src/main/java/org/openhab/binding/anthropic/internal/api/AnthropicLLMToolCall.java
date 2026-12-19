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

import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.voice.text.interpreter.llm.LLMToolCall;

import com.google.gson.JsonSyntaxException;

/**
 * Stores a Claude tool call in the conversation.
 * Extends {@link LLMToolCall} with the fields needed to replay it to the Messages API.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicLLMToolCall extends LLMToolCall {
    /**
     * The {@code tool_use} block id, which the matching {@code tool_result} must reference.
     */
    public final @Nullable String id;
    /**
     * {@code true} when this call was made in the same assistant turn as the call in the preceding TOOL_CALL
     * message (parallel tool use), {@code null} otherwise. Gson omits the field when null.
     */
    public final @Nullable Boolean parallel;

    public AnthropicLLMToolCall(String tool, Map<String, Object> params, @Nullable String id,
            @Nullable Boolean parallel) {
        super(tool, params);
        this.id = id;
        this.parallel = parallel;
    }

    public static AnthropicLLMToolCall fromJson(String json) throws JsonSyntaxException {
        AnthropicLLMToolCall call = GSON.fromJson(json, AnthropicLLMToolCall.class);
        if (call == null) {
            throw new JsonSyntaxException("Deserialized AnthropicLLMToolCall is null.");
        }
        // Gson bypasses the constructor, so fields declared non-null can still be null after
        // deserialization; Objects.isNull avoids the "redundant null check" compiler warning
        if (Objects.isNull(call.tool) || Objects.isNull(call.params)) {
            throw new JsonSyntaxException("Deserialized AnthropicLLMToolCall has null tool or params.");
        }
        return call;
    }
}
