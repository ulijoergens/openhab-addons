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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link AnthropicToolResult} record holds the outcome of an LLM tool execution.
 * <p>
 * The conversation stores tool results as plain text, so failed executions are marked by {@link #ERROR_PREFIX}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public record AnthropicToolResult(String content, boolean isError) {
    public static final String ERROR_PREFIX = "Error: ";

    public static AnthropicToolResult error(String message) {
        return new AnthropicToolResult(ERROR_PREFIX + message, true);
    }
}
