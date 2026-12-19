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
package org.openhab.binding.anthropic.internal.api;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link AnthropicApiException} is thrown when a request to the Anthropic API fails.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicApiException extends Exception {
    private static final long serialVersionUID = 1L;

    private final int httpStatus;
    private final @Nullable String apiMessage;

    public AnthropicApiException(String message) {
        this(message, 0, null);
    }

    public AnthropicApiException(String message, @Nullable Throwable cause) {
        super(message, cause);
        this.httpStatus = 0;
        this.apiMessage = null;
    }

    /**
     * Creates an exception for an error response of the API.
     *
     * @param message the exception message
     * @param httpStatus the HTTP status of the response
     * @param apiMessage the error message from the API's error object, if the response contained one
     */
    public AnthropicApiException(String message, int httpStatus, @Nullable String apiMessage) {
        super(message);
        this.httpStatus = httpStatus;
        this.apiMessage = apiMessage;
    }

    /**
     * @return the HTTP status of the error response, or 0 if no response was received
     */
    public int getHttpStatus() {
        return httpStatus;
    }

    /**
     * @return the error message from the API's error object, or {@code null} if there is none
     */
    public @Nullable String getApiMessage() {
        return apiMessage;
    }

    /**
     * @return whether the API rejected the credentials or their permissions
     */
    public boolean isAuthenticationError() {
        return httpStatus == 401 || httpStatus == 403;
    }
}
