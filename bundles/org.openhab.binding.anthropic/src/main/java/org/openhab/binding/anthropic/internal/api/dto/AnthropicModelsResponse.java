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
 * The {@link AnthropicModelsResponse} record represents one page of the Models API list response.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicModelsResponse(@Nullable List<AnthropicModel> data, @SerializedName("has_more") boolean hasMore,
        @SerializedName("last_id") @Nullable String lastId) {
}
