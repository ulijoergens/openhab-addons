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

import static org.openhab.io.oidc.internal.OidcException.Reason.PROVIDER_FAILURE;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.FormRequestContent;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.util.Fields;
import org.jose4j.json.JsonUtil;
import org.jose4j.jwa.AlgorithmConstraints.ConstraintType;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.VerificationJwkSelector;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.lang.JoseException;
import org.jose4j.lang.UnresolvableKeyException;

/**
 * Talks to an OpenID Connect provider: finds its endpoints, exchanges the code and validates the ID token.
 *
 * @author Uli Joergens - Initial contribution
 */
@NonNullByDefault
public class OidcClient {

    private static final String DISCOVERY_PATH = "/.well-known/openid-configuration";
    private static final String ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
    private static final int REQUEST_TIMEOUT_SECONDS = 10;
    private static final int CLOCK_SKEW_SECONDS = 30;
    private static final int MAX_TOKEN_AGE_SECONDS = 300;
    private static final Duration DISCOVERY_LIFETIME = Duration.ofHours(1);
    // limits how often tokens with an unknown key can cause a request to the provider
    private static final Duration MIN_KEY_REFRESH_INTERVAL = Duration.ofSeconds(30);

    private record Endpoints(String authorization, String token, String keySet, Instant fetched) {
    }

    private record Keys(List<JsonWebKey> keys, Instant fetched) {
    }

    private final HttpClient httpClient;
    private final OidcConfiguration config;
    private final ClientKey clientKey;

    private volatile @Nullable Endpoints endpoints;
    private volatile @Nullable Keys keys;

    public OidcClient(HttpClient httpClient, OidcConfiguration config, ClientKey clientKey) {
        this.httpClient = httpClient;
        this.config = config;
        this.clientKey = clientKey;
    }

    /**
     * Builds the address where the user signs in.
     */
    public URI createAuthorizationUri(String state, String nonce, String codeChallenge) throws OidcException {
        String endpoint = getEndpoints().authorization();
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("response_type", "code");
        parameters.put("client_id", config.clientId());
        parameters.put("redirect_uri", config.redirectUri());
        parameters.put("scope", Stream.concat(Stream.of("openid"), config.scopes().stream()).distinct()
                .collect(Collectors.joining(" ")));
        parameters.put("state", state);
        parameters.put("nonce", nonce);
        parameters.put("code_challenge", codeChallenge);
        parameters.put("code_challenge_method", "S256");
        return URI.create(endpoint + (endpoint.contains("?") ? "&" : "?")
                + parameters.entrySet().stream().map(
                        entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                        .collect(Collectors.joining("&")));
    }

    /**
     * Exchanges the code for an ID token and validates the token.
     *
     * @return the claims about the user
     */
    public JwtClaims redeemCode(String code, String codeVerifier, String nonce) throws OidcException {
        Fields form = new Fields();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", config.redirectUri());
        form.put("client_id", config.clientId());
        form.put("code_verifier", codeVerifier);
        form.put("client_assertion_type", ASSERTION_TYPE);
        try {
            form.put("client_assertion", clientKey.createAssertion(config.clientId(), config.issuer()));
        } catch (JoseException e) {
            throw new OidcException(PROVIDER_FAILURE, "Could not sign the request to the provider", e);
        }
        Map<String, Object> response = request(httpClient.newRequest(getEndpoints().token()).method(HttpMethod.POST)
                .body(new FormRequestContent(form)));
        if (!(response.get("id_token") instanceof String idToken)) {
            throw new OidcException(PROVIDER_FAILURE, "The provider did not send an ID token");
        }
        return validateIdToken(idToken, nonce);
    }

    private JwtClaims validateIdToken(String idToken, String nonce) throws OidcException {
        try {
            JwtClaims claims = new JwtConsumerBuilder()
                    .setJwsAlgorithmConstraints(ConstraintType.PERMIT, AlgorithmIdentifiers.RSA_USING_SHA256,
                            AlgorithmIdentifiers.RSA_PSS_USING_SHA256,
                            AlgorithmIdentifiers.ECDSA_USING_P256_CURVE_AND_SHA256)
                    .setVerificationKeyResolver((jws, nestingContext) -> resolveKey(jws))
                    .setExpectedIssuer(config.issuer()).setExpectedAudience(config.clientId()).setRequireSubject()
                    .setRequireExpirationTime().setRequireIssuedAt()
                    .setIssuedAtRestrictions(CLOCK_SKEW_SECONDS, MAX_TOKEN_AGE_SECONDS)
                    .setAllowedClockSkewInSeconds(CLOCK_SKEW_SECONDS).build().processToClaims(idToken);
            String authorizedParty = claims.getStringClaimValue("azp");
            if (authorizedParty == null ? claims.getAudience().size() > 1
                    : !authorizedParty.equals(config.clientId())) {
                throw new OidcException(PROVIDER_FAILURE, "The ID token was issued to another client");
            }
            if (!nonce.equals(claims.getStringClaimValue("nonce"))) {
                throw new OidcException(PROVIDER_FAILURE, "The ID token belongs to another login");
            }
            return claims;
        } catch (InvalidJwtException e) {
            // the exception's message contains the token, so only the error codes are used
            throw new OidcException(PROVIDER_FAILURE,
                    "The ID token is not valid, error codes "
                            + e.getErrorDetails().stream().map(error -> String.valueOf(error.getErrorCode())).toList()
                            + " of jose4j");
        } catch (MalformedClaimException e) {
            throw new OidcException(PROVIDER_FAILURE, "The ID token has a malformed claim");
        }
    }

    private Key resolveKey(JsonWebSignature jws) throws UnresolvableKeyException {
        try {
            Key key = selectKey(jws, getKeys(false));
            if (key == null) {
                // the provider can have started to use a new key
                key = selectKey(jws, getKeys(true));
            }
            if (key != null) {
                return key;
            }
        } catch (JoseException | OidcException e) {
            throw new UnresolvableKeyException("Could not get the keys of the provider", e);
        }
        throw new UnresolvableKeyException("The provider does not publish the key of the token");
    }

    private static @Nullable Key selectKey(JsonWebSignature jws, List<JsonWebKey> candidates) throws JoseException {
        JsonWebKey selected = new VerificationJwkSelector().select(jws, candidates);
        return selected == null ? null : selected.getKey();
    }

    private synchronized List<JsonWebKey> getKeys(boolean refresh) throws OidcException {
        Keys known = keys;
        if (known != null && (!refresh || known.fetched().plus(MIN_KEY_REFRESH_INTERVAL).isAfter(Instant.now()))) {
            return known.keys();
        }
        Map<String, Object> response = request(httpClient.newRequest(getEndpoints().keySet()));
        try {
            List<JsonWebKey> fetched = new JsonWebKeySet(JsonUtil.toJson(response)).getJsonWebKeys();
            keys = new Keys(fetched, Instant.now());
            return fetched;
        } catch (JoseException e) {
            throw new OidcException(PROVIDER_FAILURE, "The keys of the provider cannot be read", e);
        }
    }

    private synchronized Endpoints getEndpoints() throws OidcException {
        Endpoints known = endpoints;
        if (known != null && known.fetched().plus(DISCOVERY_LIFETIME).isAfter(Instant.now())) {
            return known;
        }
        String issuer = config.issuer();
        String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        Map<String, Object> metadata = request(httpClient.newRequest(base + DISCOVERY_PATH));
        if (!issuer.equals(metadata.get("issuer"))) {
            throw new OidcException(PROVIDER_FAILURE,
                    "The provider calls itself '" + metadata.get("issuer") + "', but 'issuer' is '" + issuer + "'");
        }
        Endpoints found = new Endpoints(getEndpoint(metadata, "authorization_endpoint"),
                getEndpoint(metadata, "token_endpoint"), getEndpoint(metadata, "jwks_uri"), Instant.now());
        endpoints = found;
        return found;
    }

    private static String getEndpoint(Map<String, Object> metadata, String name) throws OidcException {
        if (metadata.get(name) instanceof String endpoint && endpoint.startsWith("https://")) {
            return endpoint;
        }
        throw new OidcException(PROVIDER_FAILURE, "The provider does not state an https address for " + name);
    }

    private static Map<String, Object> request(Request request) throws OidcException {
        String target = request.getURI().toString();
        try {
            ContentResponse response = request.timeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).followRedirects(false)
                    .headers(headers -> headers.put("Accept", "application/json")).send();
            if (response.getStatus() != HttpStatus.OK_200) {
                throw new OidcException(PROVIDER_FAILURE, "%s answered with status %d%s".formatted(target,
                        response.getStatus(), describeError(response)));
            }
            return JsonUtil.parseJson(response.getContentAsString());
        } catch (JoseException e) {
            throw new OidcException(PROVIDER_FAILURE, target + " did not answer with JSON");
        } catch (ExecutionException e) {
            throw new OidcException(PROVIDER_FAILURE, "%s cannot be reached: %s".formatted(target, e.getCause()), e);
        } catch (TimeoutException e) {
            throw new OidcException(PROVIDER_FAILURE, target + " did not answer in time", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcException(PROVIDER_FAILURE, "The request to " + target + " was interrupted");
        }
    }

    private static String describeError(ContentResponse response) {
        try {
            Map<String, Object> error = JsonUtil.parseJson(response.getContentAsString());
            return ": " + OidcServlet.printable(error.get("error") + ", " + error.get("error_description"));
        } catch (JoseException e) {
            return "";
        }
    }
}
