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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.ColorItem;
import org.openhab.core.library.items.RollershutterItem;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.CommandOption;

/**
 * Tests for {@link AccessDevicePolicy}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AccessDevicePolicyTest {
    private final ItemRegistry itemRegistry = Objects.requireNonNull(mock(ItemRegistry.class));
    private final AccessDevicePolicy policy = new AccessDevicePolicy(itemRegistry);

    private <T extends GenericItem> T register(T item, @Nullable String label, String... tags) {
        item.setLabel(label);
        item.addTags(tags);
        when(itemRegistry.get(item.getName())).thenReturn(item);
        return item;
    }

    @Test
    public void ordinaryDevicesAreAllowed() {
        register(new SwitchItem("Hall_Upstairs_Switch_1"), "Hall Light", "Switch", "Light");
        register(new RollershutterItem("Pergola_Awning"), "Pergola Awning");

        assertNull(policy.refusal("Hall_Upstairs_Switch_1", "ON"));
        assertNull(policy.refusal("Pergola_Awning", "UP"));
        assertNull(policy.refusal("Unknown_Item", "ON"));
    }

    @Test
    public void lightsAndCamerasNamedAfterADoorAreAllowed() {
        register(new SwitchItem("Door_Plain_Light"), "Door", "Lightbulb");
        register(new ColorItem("Door_Color"), "Door");
        register(new SwitchItem("Dining_Door_Spot_1"), "Dining door spot");
        GroupItem camera = register(new GroupItem("Cam_Frontdoor"), "Front door camera", "Camera");
        SwitchItem recordings = register(new SwitchItem("Cam_Frontdoor_Recordings"), "Enable Recordings");
        recordings.addGroupName(camera.getName());
        register(new SwitchItem("Dishwasher_Door_Signal"), "Door signal");

        assertNull(policy.refusal("Door_Plain_Light", "ON"));
        assertNull(policy.refusal("Door_Color", "ON"));
        assertNull(policy.refusal("Dining_Door_Spot_1", "ON"));
        assertNull(policy.refusal("Cam_Frontdoor_Recordings", "ON"));
        assertNull(policy.refusal("Dishwasher_Door_Signal", "OFF"));

        GroupItem lamp = register(new GroupItem("Door"), "Door", "Equipment");
        SwitchItem onOff = register(new SwitchItem("Door_OnOff_Only"), "On/Off Only");
        lamp.addMember(onOff);
        lamp.addMember(register(new ColorItem("Door_Color_Lamp"), "Color"));
        onOff.addGroupName("Door");
        assertNull(policy.refusal("Door_OnOff_Only", "ON"));
    }

    @Test
    public void locksMayBeLockedButNotUnlocked() {
        register(new SwitchItem("Nuki_Front"), "Front entrance", "Lock");
        register(new SwitchItem("CLA_Central_Locking"), "Central Locking");

        assertNull(policy.refusal("Nuki_Front", "ON"));
        assertNotNull(policy.refusal("Nuki_Front", "OFF"));
        assertNull(policy.refusal("CLA_Central_Locking", "ON"));
        assertNotNull(policy.refusal("CLA_Central_Locking", "OFF"));
        assertNotNull(policy.refusal("CLA_Central_Locking", "UNLOCK"));
    }

    @Test
    public void doorsMayBeClosedButNotOpened() {
        GroupItem garageDoor = register(new GroupItem("Garage_Door"), "Garage", "GarageDoor");
        RollershutterItem motor = register(new RollershutterItem("Garage_Motor"), "Motor", "Control");
        motor.addGroupName(garageDoor.getName());
        SwitchItem opener = register(new SwitchItem("Garage_Opener"), "Garage opener");

        assertNotNull(policy.refusal("Garage_Motor", "UP"));
        assertNotNull(policy.refusal("Garage_Motor", "0"));
        assertNull(policy.refusal("Garage_Motor", "DOWN"));
        assertNull(policy.refusal("Garage_Motor", "STOP"));
        assertNotNull(policy.refusal("Garage_Opener", "ON"));
        assertNotNull(policy.refusal(opener.getName(), "OFF"));
    }

    @Test
    public void groupCommandsReachingAnAccessDeviceAreRefused() {
        GroupItem everything = register(new GroupItem("Everything"), "Everything");
        everything.addMember(register(new SwitchItem("Hall_Light"), "Hall Light"));
        everything.addMember(register(new SwitchItem("Gate_Opener"), "Gate"));

        assertNotNull(policy.refusal("Everything", "ON"));
    }

    @Test
    public void commandOptionsLabelledAsLockingAreAllowed() {
        Item carLock = Objects.requireNonNull(mock(Item.class));
        when(carLock.getName()).thenReturn("CLA_Lock_StatusControl");
        when(carLock.getLabel()).thenReturn("Lock Status and Control");
        when(carLock.getType()).thenReturn("Number");
        when(carLock.getTags()).thenReturn(Set.of());
        when(carLock.getGroupNames()).thenReturn(List.of());
        CommandDescription description = Objects.requireNonNull(mock(CommandDescription.class));
        when(description.getCommandOptions())
                .thenReturn(List.of(new CommandOption("2", "Lock"), new CommandOption("0", "Unlock")));
        when(carLock.getCommandDescription(any())).thenReturn(description);
        when(itemRegistry.get("CLA_Lock_StatusControl")).thenReturn(carLock);

        assertNull(policy.refusal("CLA_Lock_StatusControl", "2"));
        assertNotNull(policy.refusal("CLA_Lock_StatusControl", "0"));
        assertNotNull(policy.refusal("CLA_Lock_StatusControl", "1"));
    }
}
