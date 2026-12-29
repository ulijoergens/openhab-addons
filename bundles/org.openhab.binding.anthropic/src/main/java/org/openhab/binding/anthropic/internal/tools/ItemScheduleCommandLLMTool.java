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

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParamType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link ItemScheduleCommandLLMTool} sends a command to an Item at a later time.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = LLMTool.class, immediate = true)
public class ItemScheduleCommandLLMTool implements LLMTool {
    public static final String ID = "item-schedule-command";

    private final ScheduledItemCommands scheduledCommands;

    @Activate
    public ItemScheduleCommandLLMTool(final @Reference ScheduledItemCommands scheduledCommands) {
        this.scheduledCommands = scheduledCommands;
    }

    @Override
    public String getUID() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return "Schedule Command to Item";
    }

    @Override
    public String getShortDescription(@Nullable Locale locale) {
        return "Sends a command to an item at a later time.";
    }

    @Override
    public String getDescription(@Nullable Locale locale) {
        return """
                Sends a command to an item at a later time, e.g. "turn off the light in ten minutes" or "open the \
                blinds at 7". The command must be valid for the item, as for sending a command right away. For \
                "for ten minutes", send the command now and schedule the opposite command. Use the scheduled \
                commands tool to list or cancel them.""";
    }

    @Override
    public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
        return List.of(
                new LLMToolParam("itemName", LLMToolParamType.STRING, "The name of the item to control", List.of(),
                        true),
                new LLMToolParam("command", LLMToolParamType.STRING, "The command to send, e.g. ON, OFF, UP or 50",
                        List.of(), true),
                new LLMToolParam("time", LLMToolParamType.STRING,
                        "When to send it: an ISO-8601 duration from now (e.g. 'PT10M', 'PT1H30M'), a local date-time "
                                + "(e.g. '2026-12-24T07:00') or a time of day (e.g. '07:00', its next occurrence)",
                        List.of(), true));
    }

    @Override
    public String call(Map<String, Object> params, @Nullable Locale locale) throws LLMToolException {
        if (!(params.get("itemName") instanceof String itemName) || !(params.get("command") instanceof String command)
                || !(params.get("time") instanceof String time)) {
            throw new LLMToolException("Missing or invalid required parameters 'itemName', 'command' and 'time'");
        }
        return scheduledCommands.schedule(itemName(itemName), command.trim(), time);
    }

    /**
     * Strips a qualifier such as "Location." that models sometimes copy from the item list in the system prompt,
     * like the core item tools do.
     */
    private static String itemName(String name) {
        String trimmed = name.trim();
        int lastDot = trimmed.lastIndexOf('.');
        return lastDot != -1 ? trimmed.substring(lastDot + 1) : trimmed;
    }
}
