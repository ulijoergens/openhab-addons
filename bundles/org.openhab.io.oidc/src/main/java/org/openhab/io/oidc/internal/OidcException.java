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
package org.openhab.io.oidc.internal;

import java.io.Serial;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Signals that a login at the identity provider did not succeed. The message is meant for the log and never contains
 * codes, tokens or claims.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class OidcException extends Exception {

    /**
     * What the user can be told about the failure.
     */
    public enum Reason {
        /** The login was not started in this browser, or it took too long. */
        LOGIN_EXPIRED,
        /** The user or the provider ended the login. */
        REFUSED_BY_PROVIDER,
        /** The provider cannot be reached, or its response cannot be used. */
        PROVIDER_FAILURE,
        /** The user may not use openHAB. */
        NOT_PERMITTED
    }

    @Serial
    private static final long serialVersionUID = 1L;

    private final Reason reason;

    public OidcException(Reason reason, String message) {
        this(reason, message, null);
    }

    public OidcException(Reason reason, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
