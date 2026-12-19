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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * The {@link AnthropicUsage} record represents the token usage reported with a response.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicUsage(@SerializedName("input_tokens") @Nullable Integer inputTokens,
        @SerializedName("output_tokens") @Nullable Integer outputTokens,
        @SerializedName("cache_creation_input_tokens") @Nullable Integer cacheCreationInputTokens,
        @SerializedName("cache_read_input_tokens") @Nullable Integer cacheReadInputTokens) {
}
