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

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * The {@link AnthropicContentBlock} record represents a content block that openHAB sends in a message:
 * a {@code text}, {@code tool_use} or {@code tool_result} block.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicContentBlock(String type, @Nullable String text, @Nullable String id, @Nullable String name,
        @Nullable Map<String, Object> input, @SerializedName("tool_use_id") @Nullable String toolUseId,
        @Nullable String content, @SerializedName("is_error") @Nullable Boolean isError) {

    public static final String TYPE_TEXT = "text";
    public static final String TYPE_TOOL_USE = "tool_use";
    public static final String TYPE_TOOL_RESULT = "tool_result";

    public static AnthropicContentBlock text(String text) {
        return new AnthropicContentBlock(TYPE_TEXT, text, null, null, null, null, null, null);
    }

    public static AnthropicContentBlock toolUse(String id, String name, Map<String, Object> input) {
        return new AnthropicContentBlock(TYPE_TOOL_USE, null, id, name, input, null, null, null);
    }

    public static AnthropicContentBlock toolResult(String toolUseId, String content, boolean isError) {
        return new AnthropicContentBlock(TYPE_TOOL_RESULT, null, null, null, null, toolUseId, content,
                isError ? Boolean.TRUE : null);
    }
}
