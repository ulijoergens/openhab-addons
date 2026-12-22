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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.scheduler.SchedulerRunnable;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;

/**
 * Tests for {@link ScheduledItemCommands} and the tools that use it.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class ScheduledItemCommandsTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Zurich");

    private final ItemRegistry itemRegistry = Objects.requireNonNull(mock(ItemRegistry.class));
    private final ItemPermissionResolver permissions = Objects.requireNonNull(mock(ItemPermissionResolver.class));
    private final EventPublisher eventPublisher = Objects.requireNonNull(mock(EventPublisher.class));
    private final Scheduler scheduler = Objects.requireNonNull(mock(Scheduler.class));
    private final List<SchedulerRunnable> runnables = new ArrayList<>();
    private final List<Instant> times = new ArrayList<>();
    private final List<ScheduledCompletableFuture<?>> futures = new ArrayList<>();
    private final SwitchItem light = new SwitchItem("Hall_Light");
    private @NonNullByDefault({}) ScheduledItemCommands commands;

    @BeforeEach
    public void setUp() {
        TimeZoneProvider timeZoneProvider = Objects.requireNonNull(mock(TimeZoneProvider.class));
        when(timeZoneProvider.getTimeZone()).thenReturn(ZONE);
        when(itemRegistry.get("Hall_Light")).thenReturn(light);
        when(permissions.getPermission(any(Item.class))).thenReturn(ItemPermission.READ_WRITE);
        doAnswer(invocation -> {
            runnables.add(invocation.getArgument(0));
            times.add(invocation.getArgument(1));
            ScheduledCompletableFuture<?> future = Objects.requireNonNull(mock(ScheduledCompletableFuture.class));
            futures.add(future);
            return future;
        }).when(scheduler).at(any(SchedulerRunnable.class), any(Instant.class));
        commands = new ScheduledItemCommands(itemRegistry, permissions, eventPublisher, timeZoneProvider, scheduler);
    }

    @Test
    public void scheduledCommandIsSentLater() throws Exception {
        Instant before = Instant.now();
        String result = new ItemScheduleCommandLLMTool(commands)
                .call(Map.of("itemName", "Hall_Light", "command", "OFF", "time", "PT1M"), Locale.ENGLISH);

        assertTrue(result.startsWith("Scheduled command 'OFF' to item 'Hall_Light' at "), result);
        assertFalse(times.getFirst().isBefore(before.plusSeconds(60)));
        verify(eventPublisher, never()).post(any());

        runnables.getFirst().run();

        ArgumentCaptor<Event> event = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisher).post(event.capture());
        ItemCommandEvent command = (ItemCommandEvent) event.getValue();
        assertEquals("Hall_Light", command.getItemName());
        assertEquals(OnOffType.OFF, command.getItemCommand());
        assertEquals("No commands are scheduled.", commands.list());
    }

    @Test
    public void cancelledCommandIsNotSent() throws Exception {
        commands.schedule("Hall_Light", "OFF", "PT10M");
        ScheduledCommandsLLMTool tool = new ScheduledCommandsLLMTool(commands);
        assertTrue(tool.call(Map.of(), Locale.ENGLISH).startsWith("id 1: 'OFF' to item 'Hall_Light' at "));

        tool.call(Map.of("cancel", "1"), Locale.ENGLISH);
        runnables.getFirst().run();

        verify(futures.getFirst()).cancel(false);
        verify(eventPublisher, never()).post(any());
    }

    @Test
    public void permissionIsCheckedAgainWhenSending() throws Exception {
        commands.schedule("Hall_Light", "ON", "PT10M");
        when(permissions.getPermission(light)).thenReturn(ItemPermission.READ_ONLY);

        runnables.getFirst().run();

        verify(eventPublisher, never()).post(any());
    }

    @Test
    public void invalidRequestsAreRejected() {
        when(itemRegistry.get("Sensor")).thenReturn(new SwitchItem("Sensor"));
        when(permissions.getPermission(argThat(i -> i != null && "Sensor".equals(i.getName()))))
                .thenReturn(ItemPermission.READ_ONLY);

        assertThrows(LLMToolException.class, () -> commands.schedule("Missing", "ON", "PT1M"));
        assertThrows(LLMToolException.class, () -> commands.schedule("Sensor", "ON", "PT1M"));
        assertThrows(LLMToolException.class, () -> commands.schedule("Hall_Light", "UP", "PT1M"));
        assertThrows(LLMToolException.class, () -> commands.schedule("Hall_Light", "ON", "PT8D"));
        assertThrows(LLMToolException.class, () -> commands.schedule("Hall_Light", "ON", "-PT1M"));
        assertThrows(LLMToolException.class, () -> commands.schedule("Hall_Light", "ON", "soon"));
        assertTrue(runnables.isEmpty());
    }

    @Test
    public void timesAreParsedInTheConfiguredZone() throws Exception {
        ZonedDateTime now = ZonedDateTime.of(2026, 12, 22, 17, 30, 0, 0, ZONE);

        assertEquals(now.plusMinutes(90), ScheduledItemCommands.parseTime("PT1H30M", now));
        assertEquals(ZonedDateTime.of(2026, 12, 24, 7, 0, 0, 0, ZONE),
                ScheduledItemCommands.parseTime("2026-12-24T07:00", now));
        assertEquals(ZonedDateTime.of(2026, 12, 22, 19, 0, 0, 0, ZONE),
                ScheduledItemCommands.parseTime("2026-12-22T18:00:00Z", now));
        assertEquals(ZonedDateTime.of(2026, 12, 22, 18, 0, 0, 0, ZONE), ScheduledItemCommands.parseTime("18:00", now));
        assertEquals(ZonedDateTime.of(2026, 12, 23, 7, 0, 0, 0, ZONE), ScheduledItemCommands.parseTime("07:00", now));
    }

    @Test
    public void deactivationCancelsPendingCommands() throws Exception {
        commands.schedule("Hall_Light", "OFF", "PT10M");

        commands.deactivate();

        verify(futures.getFirst()).cancel(false);
        assertThrows(LLMToolException.class, () -> commands.schedule("Hall_Light", "OFF", "PT10M"));
    }
}
