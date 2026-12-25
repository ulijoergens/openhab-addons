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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.console.extensions.AbstractConsoleCommandExtension;
import org.openhab.core.io.console.extensions.ConsoleCommandExtension;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Console commands to link existing users with accounts at the provider and to show the public key.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
@Component(service = ConsoleCommandExtension.class)
public class OidcConsoleCommandExtension extends AbstractConsoleCommandExtension {

    private static final String LIST = "list";
    private static final String LINK = "link";
    private static final String UNLINK = "unlink";
    private static final String KEY = "key";

    private final OidcService service;

    @Activate
    public OidcConsoleCommandExtension(@Reference OidcService service) {
        super("oidc", "Manage the login through the identity provider.");
        this.service = service;
    }

    @Override
    public List<String> getUsages() {
        return List.of(buildCommandUsage(LIST, "lists the users that are linked to an account at the provider"),
                buildCommandUsage(LINK + " <user> <subject>",
                        "lets the account with this subject (the user ID at the provider) sign in as an existing user"),
                buildCommandUsage(UNLINK + " <user>", "removes the link of a user, but not the user"),
                buildCommandUsage(KEY, "shows the public key that the provider has to know"));
    }

    @Override
    public void execute(String[] args, Console console) {
        if (args.length == 1 && LIST.equals(args[0])) {
            service.getUserMapper().getLinks()
                    .forEach((account, userName) -> console.println(userName + " <- " + account));
        } else if (args.length == 3 && LINK.equals(args[0])) {
            link(args[1], args[2], console);
        } else if (args.length == 2 && UNLINK.equals(args[0])) {
            console.println(service.getUserMapper().unlink(args[1]) ? "Link removed." : "This user has no link.");
        } else if (args.length == 1 && KEY.equals(args[0])) {
            String keySet = service.getPublicKeySet();
            console.println(keySet != null ? keySet : "The key is not usable. The openHAB log has the details.");
        } else {
            printUsage(console);
        }
    }

    private void link(String userName, String subject, Console console) {
        String issuer = service.getIssuer();
        if (issuer.isEmpty()) {
            console.println("Configure the add-on first.");
            return;
        }
        try {
            service.getUserMapper().link(userName, issuer, subject);
            console.println("Link created. The roles of the user now come from the provider.");
        } catch (IllegalArgumentException e) {
            console.println(String.valueOf(e.getMessage()));
        }
    }
}
