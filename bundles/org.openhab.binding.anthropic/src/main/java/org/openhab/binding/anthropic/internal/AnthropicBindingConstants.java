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
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.type.ChannelTypeUID;

/**
 * The {@link AnthropicBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicBindingConstants {
    public static final String BINDING_ID = "anthropic";

    // List of all Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_ACCOUNT = new ThingTypeUID(BINDING_ID, "account");

    // List of all Channel ids
    public static final String CHANNEL_CHAT = "chat";
    public static final ChannelTypeUID CHANNEL_TYPE_UID_CHAT = new ChannelTypeUID(BINDING_ID, CHANNEL_CHAT);

    // Default values for configuration parameters
    public static final String DEFAULT_MODEL = "claude-opus-5-5";
    public static final String DEFAULT_EFFORT = "low";
    public static final int DEFAULT_MAX_TOKENS = 16000;
    public static final int DEFAULT_MAX_MODEL_TURNS = 10;
    public static final int DEFAULT_INTERPRETATION_TIMEOUT = 60;
    public static final int DEFAULT_CONFIRM_LIGHTS_ABOVE = 15;
    public static final String DEFAULT_SYSTEM_MESSAGE = "You are a helpful assistant.";
    public static final int DEFAULT_REQUEST_TIMEOUT = 60;

    /** Trigger channel with the interpreter's status, e.g. that the model needs time to think. */
    public static final String CHANNEL_STATUS = "status";
    /** Fired on {@link #CHANNEL_STATUS} when a request is sent again with thinking. */
    public static final String EVENT_THINKING = "THINKING";
}
