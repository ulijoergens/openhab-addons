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
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.transform.util.ItemDisplayStateUtil;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParamType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link ItemStatesLLMTool} returns the states of many Items in one call, so that a question such as "Which
 * lights are on?" does not need one model turn per Item.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = LLMTool.class, immediate = true)
public class ItemStatesLLMTool implements LLMTool {
    public static final String ID = "item-get-states";
    static final int MAX_ITEMS = 200;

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
        return "Get States of Items";
    }

    @Override
    public String getShortDescription(@Nullable Locale locale) {
        return "Gets the states of several items, or of all members of a group, in one call.";
    }

    @Override
    public String getDescription(@Nullable Locale locale) {
        return """
                Gets the current states of several items in one call. Prefer it over getting states one by one \
                when a question concerns more than one item, e.g. "Which lights are on?" or "Are all windows closed?".
                Name the items, or a group (e.g. a location or equipment) whose direct members are returned; a \
                nested group is returned as one entry with its combined state. An optional state filter returns only \
                matching items.""";
    }

    @Override
    public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
        return List.of(
                new LLMToolParam("itemNames", LLMToolParamType.STRING,
                        "Comma-separated names of the items, e.g. 'Kitchen_Light,Hall_Light'", List.of(), false),
                new LLMToolParam("group", LLMToolParamType.STRING, "Name of a group item whose members are returned",
                        List.of(), false),
                new LLMToolParam("state", LLMToolParamType.STRING,
                        "Only return items in this state, e.g. 'ON' or 'OPEN'", List.of(), false));
    }

    @Override
    public String call(Map<String, Object> params, @Nullable Locale locale) throws LLMToolException {
        String itemNames = params.get("itemNames") instanceof String s ? s : "";
        String groupName = params.get("group") instanceof String s ? itemName(s) : "";
        String stateFilter = params.get("state") instanceof String s ? s.trim() : "";
        if (itemNames.isBlank() && groupName.isEmpty()) {
            throw new LLMToolException("Either 'itemNames' or 'group' is required");
        }

        Set<Item> items = new LinkedHashSet<>();
        List<String> notFound = new ArrayList<>();
        for (String name : itemNames.split(",")) {
            String itemName = itemName(name);
            if (itemName.isEmpty()) {
                continue;
            }
            Item item = accessibleItem(itemName);
            if (item != null) {
                items.add(item);
            } else {
                notFound.add(itemName);
            }
        }
        if (!groupName.isEmpty()) {
            if (accessibleItem(groupName) instanceof GroupItem group) {
                // like core's item-get-state: nested groups are answered by their combined state, which keeps
                // spoken answers at the level of rooms
                group.getMembers().stream()
                        .filter(member -> itemPermissionResolver.getPermission(member) != ItemPermission.NO_ACCESS)
                        .sorted(Comparator.comparing(Item::getName)).forEach(items::add);
            } else {
                notFound.add(groupName);
            }
        }

        StringBuilder result = new StringBuilder();
        int count = 0;
        for (Item item : items) {
            String rawState = item.getState().toString();
            String displayState = ItemDisplayStateUtil.getDisplayState(item, locale, timeZoneProvider.getTimeZone());
            if (!stateFilter.isEmpty() && !stateFilter.equalsIgnoreCase(rawState)
                    && !stateFilter.equalsIgnoreCase(displayState)) {
                continue;
            }
            if (count == MAX_ITEMS) {
                result.append("(more items not shown, ask for fewer)\n");
                break;
            }
            count++;
            result.append(item.getName());
            String label = item.getLabel();
            if (label != null && !label.isBlank()) {
                result.append(" (").append(label).append(')');
            }
            result.append(": ");
            if (displayState != null && !displayState.equals(rawState)) {
                result.append(displayState).append(" (").append(rawState).append(')');
            } else {
                result.append(rawState);
            }
            result.append('\n');
        }
        if (count == 0) {
            result.append(stateFilter.isEmpty() ? "No items found.\n" : "No items in state " + stateFilter + ".\n");
        }
        if (!notFound.isEmpty()) {
            result.append("Not found: ").append(String.join(", ", notFound)).append('\n');
        }
        return result.toString().trim();
    }

    private @Nullable Item accessibleItem(String name) {
        Item item = itemRegistry.get(name);
        return item != null && itemPermissionResolver.getPermission(item) != ItemPermission.NO_ACCESS ? item : null;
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
