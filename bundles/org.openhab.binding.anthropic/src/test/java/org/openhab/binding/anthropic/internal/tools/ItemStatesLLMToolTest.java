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

import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;

/**
 * Tests for {@link ItemStatesLLMTool}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class ItemStatesLLMToolTest {
    private final ItemRegistry itemRegistry = Objects.requireNonNull(mock(ItemRegistry.class));
    private final ItemPermissionResolver permissions = Objects.requireNonNull(mock(ItemPermissionResolver.class));
    private @NonNullByDefault({}) ItemStatesLLMTool tool;

    private SwitchItem light(String name, String label, OnOffType state) throws Exception {
        SwitchItem item = new SwitchItem(name);
        item.setLabel(label);
        item.setState(state);
        doReturn(item).when(itemRegistry).getItem(name);
        return item;
    }

    @BeforeEach
    public void setUp() throws Exception {
        TimeZoneProvider timeZoneProvider = Objects.requireNonNull(mock(TimeZoneProvider.class));
        when(timeZoneProvider.getTimeZone()).thenReturn(ZoneOffset.UTC);
        when(permissions.getPermission(any(Item.class))).thenReturn(ItemPermission.READ_WRITE);
        doThrow(new ItemNotFoundException("unknown")).when(itemRegistry).getItem(anyString());
        tool = new ItemStatesLLMTool(itemRegistry, permissions, timeZoneProvider);
    }

    @Test
    public void namedItemsAreReturnedInOneCall() throws Exception {
        light("Kitchen_Light", "Kitchen Light", OnOffType.ON);
        light("Hall_Light", "Hall Light", OnOffType.OFF);

        assertEquals("Kitchen_Light: ON\nHall_Light: OFF\n",
                tool.call(Map.of("itemNames", "Kitchen_Light, Location.Hall_Light"), Locale.ENGLISH));
    }

    @Test
    public void singleNamedItemReturnsOnlyItsState() throws Exception {
        light("Kitchen_Light", "Kitchen Light", OnOffType.ON);

        assertEquals("ON", tool.call(Map.of("itemNames", "Kitchen_Light"), Locale.ENGLISH));
    }

    @Test
    public void unknownItemFailsTheCall() throws Exception {
        light("Kitchen_Light", "Kitchen Light", OnOffType.ON);

        assertThrows(UnrecoverableLLMToolException.class,
                () -> tool.call(Map.of("itemNames", "Kitchen_Light,Garage_Light"), Locale.ENGLISH));
    }

    @Test
    public void directGroupMembersAreFilteredByExactState() throws Exception {
        GroupItem study = new GroupItem("Study");
        GroupItem desk = new GroupItem("Desk", new SwitchItem("Desk_Base"));
        desk.addMember(light("Desk_Lamp", "Desk lamp", OnOffType.ON));
        desk.setState(OnOffType.ON);
        study.addMember(desk);
        study.addMember(light("Study_Spots", "Study Spots", OnOffType.ON));
        study.addMember(light("Study_Ceiling", "Ceiling", OnOffType.OFF));
        doReturn(study).when(itemRegistry).getItem("Study");

        // a nested group is answered by its own state, not by its members
        assertEquals("Desk: ON\nStudy_Spots: ON\n",
                tool.call(Map.of("groupName", "Study", "stateFilter", "ON"), Locale.ENGLISH));
        assertEquals("", tool.call(Map.of("groupName", "Study", "stateFilter", "on"), Locale.ENGLISH));
    }

    @Test
    public void inaccessibleGroupMembersAreLeftOut() throws Exception {
        GroupItem study = new GroupItem("Study");
        study.addMember(light("Study_Spots", "Study Spots", OnOffType.ON));
        SwitchItem secret = light("Secret_Light", "Secret", OnOffType.ON);
        study.addMember(secret);
        when(permissions.getPermission(secret)).thenReturn(ItemPermission.NO_ACCESS);
        doReturn(study).when(itemRegistry).getItem("Study");

        assertEquals("Study_Spots: ON\n", tool.call(Map.of("groupName", "Study"), Locale.ENGLISH));
    }

    @Test
    public void inaccessibleItemsAreNotRevealed() throws Exception {
        SwitchItem secret = light("Secret_Light", "Secret", OnOffType.ON);
        when(permissions.getPermission(secret)).thenReturn(ItemPermission.NO_ACCESS);

        UnrecoverableLLMToolException e = assertThrows(UnrecoverableLLMToolException.class,
                () -> tool.call(Map.of("itemNames", "Secret_Light"), Locale.ENGLISH));
        assertEquals("Item not found: Secret_Light", e.getMessage());
    }

    @Test
    public void namesOrGroupAreRequiredButNotBoth() {
        assertThrows(LLMToolException.class, () -> tool.call(Map.of(), Locale.ENGLISH));
        assertThrows(LLMToolException.class,
                () -> tool.call(Map.of("itemNames", "A", "groupName", "B"), Locale.ENGLISH));
    }
}
