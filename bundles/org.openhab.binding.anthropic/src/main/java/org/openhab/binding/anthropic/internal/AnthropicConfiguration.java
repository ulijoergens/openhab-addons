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

import static org.openhab.binding.anthropic.internal.AnthropicBindingConstants.*;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link AnthropicConfiguration} class contains the configuration for the Anthropic account thing.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicConfiguration {
    // Authentication
    public String apiKey = "";
    // Connection
    public int requestTimeout = DEFAULT_REQUEST_TIMEOUT;
    // HLI
    public String model = DEFAULT_MODEL;
    public String effort = DEFAULT_EFFORT;
    public int maxTokens = DEFAULT_MAX_TOKENS;
    public int maxModelTurns = DEFAULT_MAX_MODEL_TURNS;
    public int interpretationTimeout = DEFAULT_INTERPRETATION_TIMEOUT;
    public boolean confirmMultipleDevices = true;
    public int confirmLightsAbove = DEFAULT_CONFIRM_LIGHTS_ABOVE;
    public boolean blockUnlocking = true;
    public boolean thinking = true;
    public boolean refusalFallback = true;
}
