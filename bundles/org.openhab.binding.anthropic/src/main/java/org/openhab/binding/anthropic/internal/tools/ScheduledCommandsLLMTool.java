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
 * The {@link ScheduledCommandsLLMTool} lists or cancels the commands scheduled with the
 * {@link ItemScheduleCommandLLMTool}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = LLMTool.class, immediate = true)
public class ScheduledCommandsLLMTool implements LLMTool {
    public static final String ID = "item-scheduled-commands";

    private final ScheduledItemCommands scheduledCommands;

    @Activate
    public ScheduledCommandsLLMTool(final @Reference ScheduledItemCommands scheduledCommands) {
        this.scheduledCommands = scheduledCommands;
    }

    @Override
    public String getUID() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return "Scheduled Commands";
    }

    @Override
    public String getShortDescription(@Nullable Locale locale) {
        return "Lists or cancels scheduled item commands.";
    }

    @Override
    public String getDescription(@Nullable Locale locale) {
        return """
                Lists the item commands scheduled for later, with their ids. With 'cancel', cancels the command \
                with that id, or all of them with 'all'.""";
    }

    @Override
    public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
        return List.of(new LLMToolParam("cancel", LLMToolParamType.STRING,
                "The id of the command to cancel, or 'all'. Omit it to list the commands.", List.of(), false));
    }

    @Override
    public String call(Map<String, Object> params, @Nullable Locale locale) throws LLMToolException {
        Object cancel = params.get("cancel");
        if (cancel == null || (cancel instanceof String s && s.isBlank())) {
            return scheduledCommands.list();
        }
        String value = cancel instanceof Number n ? String.valueOf(n.intValue()) : cancel.toString().trim();
        if ("all".equalsIgnoreCase(value)) {
            return scheduledCommands.cancel(null);
        }
        try {
            return scheduledCommands.cancel(Integer.valueOf(value));
        } catch (NumberFormatException e) {
            throw new LLMToolException("Invalid id '" + value + "'", e);
        }
    }
}
