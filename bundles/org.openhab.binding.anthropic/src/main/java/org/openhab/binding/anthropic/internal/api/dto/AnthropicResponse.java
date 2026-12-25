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
package org.openhab.binding.anthropic.internal.api.dto;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;

/**
 * The {@link AnthropicResponse} record represents the response of a Messages API request.
 * <p>
 * The content blocks are kept as raw JSON so they can be sent back to the API unchanged.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicResponse(@Nullable String id, @Nullable String model, @Nullable List<JsonObject> content,
        @SerializedName("stop_reason") @Nullable String stopReason, @Nullable AnthropicUsage usage) {

    public static final String STOP_END_TURN = "end_turn";
    public static final String STOP_TOOL_USE = "tool_use";
    public static final String STOP_MAX_TOKENS = "max_tokens";
    public static final String STOP_REFUSAL = "refusal";
    public static final String STOP_PAUSE_TURN = "pause_turn";

    public List<JsonObject> contentOrEmpty() {
        List<JsonObject> blocks = content;
        return blocks != null ? blocks : List.of();
    }

    /**
     * Returns the concatenated text of all {@code text} blocks, or null if there is none.
     */
    public @Nullable String getText() {
        StringBuilder sb = new StringBuilder();
        boolean found = false;
        for (JsonObject block : contentOrEmpty()) {
            if ("text".equals(stringField(block, "type"))) {
                sb.append(stringField(block, "text"));
                found = true;
            }
        }
        return found ? sb.toString() : null;
    }

    /**
     * Returns a string field of a content block, or an empty string if it is missing or not a string.
     */
    public static String stringField(JsonObject block, String name) {
        JsonElement element = block.get(name);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString()
                : "";
    }
}
