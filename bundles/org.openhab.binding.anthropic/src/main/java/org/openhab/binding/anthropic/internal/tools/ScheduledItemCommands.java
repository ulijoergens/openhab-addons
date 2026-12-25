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
package org.openhab.binding.anthropic.internal.tools;

import static org.openhab.core.voice.VoiceManager.VOICE_SOURCE;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.types.Command;
import org.openhab.core.types.TypeParser;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link ScheduledItemCommands} sends Item commands at a later time, for the tools that let the model schedule,
 * list and cancel them ("Turn off the hall light in ten minutes").
 * <p>
 * Scheduled commands are kept in memory only, so they are lost when openHAB or the add-on restarts. Permissions and
 * the command are checked again when the command is sent, as they may have changed in the meantime.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = ScheduledItemCommands.class)
public class ScheduledItemCommands {
    static final Duration MAX_DELAY = Duration.ofDays(7);
    static final int MAX_PENDING = 50;

    private record Entry(int id, String itemName, String command, ZonedDateTime time,
            ScheduledCompletableFuture<@Nullable Void> future) {
    }

    private final Logger logger = LoggerFactory.getLogger(ScheduledItemCommands.class);
    private final ItemRegistry itemRegistry;
    private final ItemPermissionResolver itemPermissionResolver;
    private final EventPublisher eventPublisher;
    private final TimeZoneProvider timeZoneProvider;
    private final Scheduler scheduler;
    private final Map<Integer, Entry> entries = new LinkedHashMap<>();
    private int nextId = 1;
    private boolean active = true;

    @Activate
    public ScheduledItemCommands(final @Reference ItemRegistry itemRegistry,
            final @Reference ItemPermissionResolver itemPermissionResolver,
            final @Reference EventPublisher eventPublisher, final @Reference TimeZoneProvider timeZoneProvider,
            final @Reference Scheduler scheduler) {
        this.itemRegistry = itemRegistry;
        this.itemPermissionResolver = itemPermissionResolver;
        this.eventPublisher = eventPublisher;
        this.timeZoneProvider = timeZoneProvider;
        this.scheduler = scheduler;
    }

    @Deactivate
    public synchronized void deactivate() {
        active = false;
        entries.values().forEach(entry -> entry.future().cancel(false));
        entries.clear();
    }

    /**
     * Schedules a command.
     *
     * @param itemName the Item to send the command to
     * @param command the command, as accepted by the Item
     * @param time an ISO-8601 duration from now (e.g. {@code PT10M}), date-time or time of day
     * @return a confirmation for the model
     * @throws LLMToolException if the Item, command or time is invalid
     */
    public synchronized String schedule(String itemName, String command, String time) throws LLMToolException {
        Item item = writableItem(itemName);
        parseCommand(item, command);
        ZoneId zone = timeZoneProvider.getTimeZone();
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime at = parseTime(time, now);
        if (!at.isAfter(now)) {
            throw new LLMToolException("The time " + at + " is not in the future");
        }
        if (at.isAfter(now.plus(MAX_DELAY))) {
            throw new LLMToolException("Commands can be scheduled at most " + MAX_DELAY.toDays() + " days ahead");
        }
        if (!active) {
            throw new LLMToolException("Scheduling is not available");
        }
        if (entries.size() >= MAX_PENDING) {
            throw new LLMToolException("Too many scheduled commands, cancel some first");
        }

        int id = nextId++;
        ScheduledCompletableFuture<@Nullable Void> future = scheduler.at(() -> send(id), at.toInstant());
        entries.put(id, new Entry(id, item.getName(), command, at, future));
        return "Scheduled command '" + command + "' to item '" + item.getName() + "' at " + format(at) + " (id " + id
                + "). Scheduled commands are lost if openHAB restarts.";
    }

    /**
     * Lists the pending commands, earliest first.
     */
    public synchronized String list() {
        if (entries.isEmpty()) {
            return "No commands are scheduled.";
        }
        List<Entry> pending = new ArrayList<>(entries.values());
        pending.sort((a, b) -> a.time().compareTo(b.time()));
        StringBuilder result = new StringBuilder();
        for (Entry entry : pending) {
            result.append("id ").append(entry.id()).append(": '").append(entry.command()).append("' to item '")
                    .append(entry.itemName()).append("' at ").append(format(entry.time())).append('\n');
        }
        return result.toString().trim();
    }

    /**
     * Cancels one pending command, or all of them.
     *
     * @param id the ID of the command, or null for all
     */
    public synchronized String cancel(@Nullable Integer id) throws LLMToolException {
        if (id == null) {
            int count = entries.size();
            entries.values().forEach(entry -> entry.future().cancel(false));
            entries.clear();
            return "Cancelled " + count + " scheduled command(s).";
        }
        Entry entry = entries.remove(id);
        if (entry == null) {
            throw new LLMToolException("No scheduled command with id " + id);
        }
        entry.future().cancel(false);
        return "Cancelled command '" + entry.command() + "' to item '" + entry.itemName() + "' at "
                + format(entry.time()) + ".";
    }

    private void send(int id) {
        Entry entry;
        synchronized (this) {
            entry = entries.remove(id);
        }
        if (entry == null) {
            return;
        }
        try {
            Item item = writableItem(entry.itemName());
            eventPublisher.post(ItemEventFactory.createCommandEvent(item.getName(), parseCommand(item, entry.command()),
                    VOICE_SOURCE));
        } catch (LLMToolException e) {
            logger.debug("Scheduled command '{}' to item '{}' was not sent: {}", entry.command(), entry.itemName(),
                    e.getMessage());
        }
    }

    private Item writableItem(String itemName) throws LLMToolException {
        Item item = itemRegistry.get(itemName);
        ItemPermission permission = item != null ? itemPermissionResolver.getPermission(item)
                : ItemPermission.NO_ACCESS;
        if (item == null || permission == ItemPermission.NO_ACCESS) {
            throw new LLMToolException("Item not found: " + itemName);
        }
        if (permission == ItemPermission.READ_ONLY) {
            throw new LLMToolException("Item is read-only: " + itemName);
        }
        return item;
    }

    private static Command parseCommand(Item item, String command) throws LLMToolException {
        Command parsed = TypeParser.parseCommand(item.getAcceptedCommandTypes(), command);
        if (parsed == null) {
            throw new LLMToolException("Failed to parse command '" + command + "' for item '" + item.getName() + "'");
        }
        return parsed;
    }

    /**
     * Parses an ISO-8601 duration from now ({@code PT10M}), a date-time with or without offset, or a time of day,
     * which means its next occurrence.
     */
    static ZonedDateTime parseTime(String time, ZonedDateTime now) throws LLMToolException {
        String value = time.trim();
        try {
            if (value.startsWith("P") || value.startsWith("+P")) {
                return now.plus(Duration.parse(value.startsWith("+") ? value.substring(1) : value));
            }
        } catch (DateTimeParseException e) {
            throw new LLMToolException("Invalid duration '" + time + "', use e.g. PT10M or PT1H30M", e);
        }
        try {
            return ZonedDateTime.parse(value).withZoneSameInstant(now.getZone());
        } catch (DateTimeParseException e) {
            // no offset, try the local forms below
        }
        try {
            return LocalDateTime.parse(value).atZone(now.getZone());
        } catch (DateTimeParseException e) {
            // no date, try a time of day
        }
        try {
            ZonedDateTime today = now.with(LocalTime.parse(value));
            return today.isAfter(now) ? today : today.plusDays(1);
        } catch (DateTimeParseException e) {
            throw new LLMToolException("Invalid time '" + time
                    + "', use an ISO-8601 duration (PT10M), date-time (2026-12-24T07:00) or time of day (07:00)", e);
        }
    }

    private static String format(ZonedDateTime time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toOffsetDateTime().toString();
    }
}
