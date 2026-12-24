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
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link CommandConfirmation} keeps the commands that the interpreter held back because they would control
 * several devices, until the user confirms them in a following request.
 * <p>
 * Pending commands are kept per conversation; requests without a stored conversation share the empty ID. A
 * confirmation must come from a later request than the one that held the commands
 * back, so that the model cannot confirm its own commands, and it expires after {@link #EXPIRY}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class CommandConfirmation {
    static final Duration EXPIRY = Duration.ofMinutes(2);

    private record Pending(Set<String> commands, long request, Instant created, @Nullable Integer question) {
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
        pending.put(conversationId, new Pending(Set.copyOf(commands), request, clock.instant(), null));
    }

    /**
     * Notes the message that asked the user about the commands held back by the given request.
     *
     * @param conversationId the conversation
     * @param request the number of the request that held them back
     * @param messageId the id of the answer that asked for the confirmation
     */
    synchronized void asked(String conversationId, long request, int messageId) {
        Pending held = pending.get(conversationId);
        if (held != null && held.request() == request && held.question() == null) {
            pending.put(conversationId,
                    new Pending(held.commands(), held.request(), held.created(), Integer.valueOf(messageId)));
        }
    }

    /**
     * Returns whether all given commands were held back by an earlier request of the conversation that has not
     * expired, and the user's request directly answers the question about them: the message before it must be that
     * question. A confirmation is used up by the request that sends the commands; one that does not apply is dropped.
     *
     * @param previousMessage the id of the message right before the user's request, if it is an answer
     */
    synchronized boolean confirm(String conversationId, Set<String> commands, long request,
            @Nullable Integer previousMessage) {
        Pending held = pending.get(conversationId);
        if (held == null) {
            return false;
        }
        Integer question = held.question();
        if (clock.instant().isAfter(held.created().plus(EXPIRY)) || question == null
                || !question.equals(previousMessage)) {
            // expired, or the user's request does not directly follow the question: something else was said or
            // answered in between (another interpreter, a rule, a cleared conversation), so it must be asked again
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
