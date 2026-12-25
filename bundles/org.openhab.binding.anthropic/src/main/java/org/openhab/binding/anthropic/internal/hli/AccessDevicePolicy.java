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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.CommandOption;

/**
 * The {@link AccessDevicePolicy} decides whether a command to an access device (a door, lock, gate or garage door)
 * may be sent by the interpreter. Commands that lock, close or stop such a device are allowed; anything that could
 * open or unlock it is refused, so that a misheard sentence ("Hey, open up!") cannot let anybody in.
 * <p>
 * A device counts as an access device if it, or a group it belongs to, carries a door, lock or gate tag of the
 * semantic model, or if its own name or label contains such a word. The name check catches devices that are not in
 * the semantic model; it errs on the side of refusing. Lights, cameras and appliance signals are left out, even when
 * they are named after a door.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class AccessDevicePolicy {
    private static final Set<String> ACCESS_TAGS = Set.of("lock", "door", "frontdoor", "backdoor", "garagedoor",
            "sidedoor", "cellardoor", "innerdoor", "gate");
    private static final Set<String> ACCESS_WORDS = Set.of("lock", "locks", "locking", "unlock", "door", "gate", "nuki",
            "opener", "doorlock", "dooropener");
    // lights, cameras and appliance signals named after a door are not access devices
    private static final Set<String> EXCLUDED_TAGS = Set.of("light", "lightbulb", "lightstripe", "camera");
    private static final Set<String> EXCLUDED_WORDS = Set.of("light", "lights", "lamp", "spot", "spots", "bulb", "cam",
            "camera", "frigate", "signal");
    private static final Set<String> EXCLUDED_TYPES = Set.of("Color", "Dimmer", "Image", "Player");
    private static final Set<String> LIGHT_TAGS = Set.of("light", "lightbulb", "lightstripe");
    private static final Set<String> LIGHT_WORDS = Set.of("light", "lights", "lamp", "spot", "spots", "bulb");
    private static final Set<String> LIGHT_TYPES = Set.of("Switch", "Dimmer", "Color");
    // appliances on a switch are no lights, even if they are tagged or grouped as such by mistake
    private static final Set<String> APPLIANCE_WORDS = Set.of("coffee", "coffeemaker", "coffeemachine", "espresso",
            "kettle", "toaster", "oven", "microwave", "dishwasher", "dryer", "washing", "fridge", "freezer", "tv",
            "printer", "pump", "heater", "vacuum");
    private static final Set<String> CLOSING_COMMANDS = Set.of("DOWN", "CLOSE", "CLOSED", "LOCK", "STOP");
    private static final int MAX_GROUP_DEPTH = 10;

    private final ItemRegistry itemRegistry;

    AccessDevicePolicy(ItemRegistry itemRegistry) {
        this.itemRegistry = itemRegistry;
    }

    /**
     * Returns the reason for refusing a command, or null if it may be sent. A command to a group is refused if it
     * would be refused for any of its members.
     */
    @Nullable
    String refusal(String itemName, String command) {
        Item item = itemRegistry.get(itemName);
        if (item == null) {
            return null;
        }
        List<Item> devices = new ArrayList<>();
        if (item instanceof GroupItem group) {
            devices.addAll(group.getAllMembers());
        }
        devices.add(item);
        String normalized = command.trim().toUpperCase(Locale.ROOT);
        for (Item device : devices) {
            if (isAccessDevice(device) && !isClosing(device, normalized)) {
                return "Refused for safety: '" + device.getName() + "' is a door, lock or gate, and the interpreter "
                        + "may only lock or close it, not open or unlock it. Tell the user to use the openHAB app "
                        + "or a key for that.";
            }
        }
        return null;
    }

    private boolean isClosing(Item device, String command) {
        if (CLOSING_COMMANDS.contains(command)) {
            return true;
        }
        // a command option labelled as locking, e.g. "2" = "Lock" on a car's lock channel
        CommandDescription description = device.getCommandDescription(null);
        if (description != null) {
            for (CommandOption option : description.getCommandOptions()) {
                String label = option.getLabel();
                if (option.getCommand().equalsIgnoreCase(command) && label != null
                        && Set.of("lock", "locked").containsAll(labelWords(label))) {
                    return true;
                }
            }
        }
        // lock Items such as Nuki's are switches that lock with ON
        return "ON".equals(command)
                && hasTagOrWord(device, Set.of("lock"), Set.of("lock", "locks", "locking", "doorlock"))
                && !words(device).contains("opener");
    }

    private static Set<String> labelWords(String label) {
        Set<String> words = new HashSet<>();
        for (String word : label.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (!word.isEmpty()) {
                words.add(word);
            }
        }
        return words.isEmpty() ? Set.of("") : words;
    }

    boolean isLight(Item item) {
        return hasTagOrWord(item, LIGHT_TAGS, LIGHT_WORDS);
    }

    /**
     * Returns whether a device is a light that may be switched together with other lights without asking: a switch,
     * dimmer or color Item that is tagged or named as a light, or is in a light group (a switch, dimmer or color group
     * named after lights, such as "Kitchen Lights"). Appliances such as a coffee maker never count.
     */
    boolean isSwitchableLight(Item item) {
        if (item instanceof GroupItem || !LIGHT_TYPES.contains(item.getType())) {
            return false;
        }
        Set<String> words = words(item);
        if (words.stream().anyMatch(APPLIANCE_WORDS::contains) && words.stream().noneMatch(LIGHT_WORDS::contains)) {
            return false;
        }
        return "Color".equals(item.getType()) || isLight(item) || isInLightGroup(item);
    }

    private boolean isInLightGroup(Item item) {
        Deque<String> pending = new ArrayDeque<>(item.getGroupNames());
        Set<String> visited = new HashSet<>();
        while (!pending.isEmpty() && visited.size() < MAX_GROUP_DEPTH * 10) {
            String name = pending.removeFirst();
            if (!visited.add(name) || !(itemRegistry.get(name) instanceof GroupItem group)) {
                continue;
            }
            Item base = group.getBaseItem();
            if (base != null && LIGHT_TYPES.contains(base.getType())
                    && words(group).stream().anyMatch(Set.of("light", "lights")::contains)) {
                return true;
            }
            pending.addAll(group.getGroupNames());
        }
        return false;
    }

    boolean isAccessDevice(Item item) {
        return !EXCLUDED_TYPES.contains(item.getType()) && !hasTagOrWord(item, EXCLUDED_TAGS, EXCLUDED_WORDS)
                && !isPartOfLight(item) && hasTagOrWord(item, ACCESS_TAGS, ACCESS_WORDS);
    }

    /**
     * Returns whether the Item belongs to an equipment group that also holds a color or dimmer channel, such as a
     * lamp that is named "Door" but has no light tag.
     */
    private boolean isPartOfLight(Item item) {
        for (String groupName : item.getGroupNames()) {
            if (itemRegistry.get(groupName) instanceof GroupItem group && group.getMembers().stream()
                    .anyMatch(member -> "Color".equals(member.getType()) || "Dimmer".equals(member.getType()))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasTagOrWord(Item item, Set<String> tags, Set<String> words) {
        if (words(item).stream().anyMatch(words::contains)) {
            return true;
        }
        Deque<Item> pending = new ArrayDeque<>(List.of(item));
        Set<String> visited = new HashSet<>();
        int depth = 0;
        while (!pending.isEmpty() && depth++ < MAX_GROUP_DEPTH * 10) {
            Item current = pending.removeFirst();
            if (!visited.add(current.getName())) {
                continue;
            }
            for (String tag : current.getTags()) {
                String lower = tag.toLowerCase(Locale.ROOT);
                // semantic tags may be written with their parents, e.g. Equipment_Door_GarageDoor
                if (tags.contains(lower.substring(lower.lastIndexOf('_') + 1))) {
                    return true;
                }
            }
            for (String groupName : current.getGroupNames()) {
                Item group = itemRegistry.get(groupName);
                if (group != null) {
                    pending.addLast(group);
                }
            }
        }
        return false;
    }

    /**
     * Splits the name and label into lower case words, at non-letters and camel case boundaries.
     */
    private static Set<String> words(Item item) {
        Set<String> words = new HashSet<>();
        String label = item.getLabel();
        for (String text : new String[] { item.getName(), label != null ? label : "" }) {
            for (String word : text.split("[^\\p{L}]+|(?<=\\p{Ll})(?=\\p{Lu})")) {
                if (!word.isEmpty()) {
                    words.add(word.toLowerCase(Locale.ROOT));
                }
            }
        }
        return words;
    }
}
