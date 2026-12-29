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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.transform.util.ItemDisplayStateUtil;
import org.openhab.core.types.State;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParamType;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link ItemStatesLLMTool} returns the states of several Items, or of the members of a group, in one call. It
 * behaves like core's {@code item-get-state} tool in openHAB 5.4 (openhab-core #6180), so that this add-on works the
 * same on openHAB 5.3, whose {@code item-get-state} only reads one Item.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = LLMTool.class, immediate = true)
public class ItemStatesLLMTool implements LLMTool {
    public static final String ID = "item-get-states";

    private final ItemRegistry itemRegistry;
    private final ItemPermissionResolver itemPermissionResolver;
    private final TimeZoneProvider timeZoneProvider;

    @Activate
    public ItemStatesLLMTool(final @Reference ItemRegistry itemRegistry,
            final @Reference ItemPermissionResolver itemPermissionResolver,
            final @Reference TimeZoneProvider timeZoneProvider) {
        this.itemRegistry = itemRegistry;
        this.itemPermissionResolver = itemPermissionResolver;
        this.timeZoneProvider = timeZoneProvider;
    }

    @Override
    public String getUID() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return "Get States";
    }

    @Override
    public String getShortDescription(@Nullable Locale locale) {
        return "Returns current state of Item(s).";
    }

    @Override
    public String getDescription(@Nullable Locale locale) {
        return """
                Returns the current state of Item(s).
                Item states can be retrieved by:
                - Item name(s)
                - Group name: returns members' states
                Optionally, returned Item states can be filtered by a specified state.
                """;
    }

    @Override
    public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
        return List.of(
                new LLMToolParam("itemNames", LLMToolParamType.STRING, "Comma-separated list of Item names", List.of(),
                        false),
                new LLMToolParam("groupName", LLMToolParamType.STRING, "Name of Group Item whose members to return",
                        List.of(), false),
                new LLMToolParam("stateFilter", LLMToolParamType.STRING,
                        "Filter returned Items by this state, e.g. \"ON\", \"OPEN\"", List.of(), false));
    }

    @Override
    public String call(Map<String, Object> params, @Nullable Locale locale) throws LLMToolException {
        Object itemNamesObj = params.get("itemNames");
        Object groupNameObj = params.get("groupName");
        if (!(itemNamesObj instanceof String) && !(groupNameObj instanceof String)) {
            throw new LLMToolException("Parameter 'itemNames' or 'groupName' must be specified.");
        }
        if (itemNamesObj instanceof String && groupNameObj instanceof String) {
            throw new LLMToolException("Either parameter 'itemNames' or 'groupName' must be specified, but not both.");
        }

        String stateFilter = params.get("stateFilter") instanceof String stateFilterStr ? stateFilterStr : null;

        List<Item> items = new ArrayList<>();
        if (itemNamesObj instanceof String itemNamesStr) {
            Set<String> itemNames = Arrays.stream(itemNamesStr.split(",")) //
                    .map(String::trim) //
                    .map(ItemStatesLLMTool::itemName) //
                    .collect(Collectors.toCollection(LinkedHashSet::new)); // keeps the order
            for (String itemName : itemNames) {
                items.add(accessibleItem(itemName));
            }
        } else if (groupNameObj instanceof String groupNameStr) {
            if (!(accessibleItem(groupNameStr) instanceof GroupItem groupItem)) {
                throw new LLMToolException("Parameter 'groupName' must name a Group Item.");
            }
            items.addAll(groupItem.getMembers().stream()
                    .filter(member -> itemPermissionResolver.getPermission(member) != ItemPermission.NO_ACCESS)
                    .toList());
        }

        if (items.isEmpty()) {
            throw new LLMToolException("No items found.");
        }

        // the caller already knows the name of a single requested Item, whereas it needs the names of Group members
        boolean stateOnly = itemNamesObj instanceof String && items.size() == 1;

        StringBuilder sb = new StringBuilder();
        for (Item item : items) {
            State state = item.getState();
            if (stateFilter != null && !stateFilter.equals(state.toString())) {
                continue;
            }
            String formattedState = formatItemState(item, state, locale);
            if (stateOnly) {
                return formattedState;
            }
            // escape line breaks, so a multi-line state cannot be mistaken for the state of another Item
            sb.append(item.getName()).append(": ").append(formattedState.replaceAll("\\R", "\\\\n")).append("\n");
        }
        return sb.toString();
    }

    private Item accessibleItem(String itemName) throws LLMToolException {
        Item item;
        try {
            item = itemRegistry.getItem(itemName(itemName));
        } catch (ItemNotFoundException e) {
            throw new UnrecoverableLLMToolException("Item not found: " + itemName, e);
        }
        if (itemPermissionResolver.getPermission(item) == ItemPermission.NO_ACCESS) {
            throw new UnrecoverableLLMToolException("Item not found: " + itemName);
        }
        return item;
    }

    private String formatItemState(Item item, State state, @Nullable Locale locale) {
        String rawState = state.toString();
        String displayState = ItemDisplayStateUtil.getDisplayState(item, locale, timeZoneProvider.getTimeZone());
        return displayState != null && !displayState.equals(rawState) ? displayState + " (" + rawState + ")" : rawState;
    }

    /**
     * Strips a qualifier such as "Location." that models sometimes copy from the item list in the system prompt,
     * like the core item tools do.
     */
    public static String itemName(String name) {
        String trimmed = name.trim();
        int lastDot = trimmed.lastIndexOf('.');
        return lastDot != -1 ? trimmed.substring(lastDot + 1) : trimmed;
    }
}
