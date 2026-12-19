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

import com.google.gson.annotations.SerializedName;

/**
 * The {@link AnthropicRequest} record represents the body of a Messages API request.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicRequest(String model, @SerializedName("max_tokens") int maxTokens, @Nullable Object system,
        List<AnthropicMessage> messages, @Nullable List<AnthropicTool> tools, @Nullable Thinking thinking,
        @SerializedName("output_config") @Nullable OutputConfig outputConfig,
        @SerializedName("cache_control") @Nullable CacheControl cacheControl, @Nullable String fallbacks) {

    /**
     * Thinking configuration, e.g. {@code {"type": "adaptive", "display": "summarized"}}.
     */
    public record Thinking(String type, @Nullable String display) {
    }

    /**
     * Output configuration holding the effort level.
     */
    public record OutputConfig(String effort) {
    }

    /**
     * A text block of a system prompt that is sent as a list of blocks.
     */
    public record SystemBlock(String type, String text,
            @SerializedName("cache_control") @Nullable CacheControl cacheControl) {

        public static SystemBlock text(String text, @Nullable CacheControl cacheControl) {
            return new SystemBlock("text", text, cacheControl);
        }
    }

    /**
     * Top-level prompt caching marker, which caches the longest reusable prefix of the request.
     */
    public record CacheControl(String type) {
    }
}
