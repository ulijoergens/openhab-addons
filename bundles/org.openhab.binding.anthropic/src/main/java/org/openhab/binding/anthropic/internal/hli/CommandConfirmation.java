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
package org.openhab.binding.anthropic.internal.hli;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link CommandConfirmation} keeps the commands that the interpreter held back because they would control
 * several devices, until the user confirms them in a following request.
 * <p>
 * Pending commands are kept per conversation; requests without a stored conversation share the empty ID, like the
 * {@link ConversationMemory}. A confirmation must come from a later request than the one that held the commands
 * back, so that the model cannot confirm its own commands, and it expires after {@link #EXPIRY}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class CommandConfirmation {
    static final Duration EXPIRY = Duration.ofMinutes(2);

    private record Pending(Set<String> commands, long request, Instant created) {
    }

    private final Clock clock;
    private final Map<String, Pending> pending = new HashMap<>();

    CommandConfirmation(Clock clock) {
        this.clock = clock;
    }

    /**
     * Remembers commands that need a confirmation, replacing any earlier ones of the conversation.
     *
     * @param conversationId the conversation, empty if it is not stored
     * @param commands keys of the held back commands
     * @param request the number of the request that held them back
     */
    synchronized void hold(String conversationId, Set<String> commands, long request) {
        pending.put(conversationId, new Pending(Set.copyOf(commands), request, clock.instant()));
    }

    /**
     * Returns whether all given commands were held back by an earlier request of the conversation that has not
     * expired. A confirmation is used up by the request that sends the commands.
     */
    synchronized boolean confirm(String conversationId, Set<String> commands, long request) {
        Pending held = pending.get(conversationId);
        if (held == null) {
            return false;
        }
        if (clock.instant().isAfter(held.created().plus(EXPIRY))) {
            pending.remove(conversationId);
            return false;
        }
        if (held.request() < request && held.commands().containsAll(commands)) {
            pending.remove(conversationId);
            return true;
        }
        return false;
    }
}
