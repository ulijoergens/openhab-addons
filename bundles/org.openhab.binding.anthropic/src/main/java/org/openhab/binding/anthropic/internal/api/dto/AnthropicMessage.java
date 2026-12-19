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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link AnthropicMessage} record represents one entry of the {@code messages} array of a Messages API request.
 * <p>
 * The content holds {@link AnthropicContentBlock}s built by openHAB, or content blocks returned by the API as
 * {@link com.google.gson.JsonObject}s, which must be sent back unchanged (e.g. signed thinking blocks).
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicMessage(String role, List<Object> content) {
    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";

    public static AnthropicMessage of(String role, List<?> content) {
        return new AnthropicMessage(role, new ArrayList<>(content));
    }
}
