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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.voice.text.conversation.Conversation;

/**
 * The {@link ConversationMemory} keeps the last exchanges of conversations that openHAB does not store, so that a
 * follow-up request ("switch it off again") or the answer to a clarifying question ("Which car?") has its context.
 * <p>
 * openHAB stores a conversation only when the client names one, which voice dialogs, Siri shortcuts and plain REST
 * calls do not. The interpreter is not told which client a request comes from, so all of them share this memory. It
 * is forgotten after a period without requests.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class ConversationMemory {
    static final int MAX_EXCHANGES = 10;

    private final Clock clock;
    private final Deque<List<Conversation.Message>> exchanges = new ArrayDeque<>();
    private @Nullable Instant lastUpdated;

    ConversationMemory(Clock clock) {
        this.clock = clock;
    }

    /**
     * Returns the remembered messages, oldest first, or an empty list if the last exchange is older than the given
     * duration.
     */
    synchronized List<Conversation.Message> recall(Duration expiry) {
        Instant updated = lastUpdated;
        if (updated == null || expiry.isZero() || expiry.isNegative()
                || clock.instant().isAfter(updated.plus(expiry))) {
            exchanges.clear();
            return List.of();
        }
        List<Conversation.Message> messages = new ArrayList<>();
        exchanges.forEach(messages::addAll);
        return messages;
    }

    /**
     * Remembers the messages of one completed exchange, from the user's request to the final answer, and forgets the
     * oldest exchange once {@link #MAX_EXCHANGES} are kept.
     */
    synchronized void remember(List<Conversation.Message> exchange) {
        if (exchange.isEmpty()) {
            return;
        }
        exchanges.addLast(List.copyOf(exchange));
        while (exchanges.size() > MAX_EXCHANGES) {
            exchanges.removeFirst();
        }
        lastUpdated = clock.instant();
    }
}
