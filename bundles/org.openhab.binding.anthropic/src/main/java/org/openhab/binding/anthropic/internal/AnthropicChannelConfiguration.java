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
package org.openhab.binding.anthropic.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link AnthropicChannelConfiguration} class contains the configuration for an Anthropic chat channel.
 * Values can be null or empty, in which case the Thing configuration applies.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicChannelConfiguration {
    public @Nullable String model;
    public @Nullable String effort;
    public @Nullable Integer maxTokens;
    public @Nullable String systemMessage;
}
