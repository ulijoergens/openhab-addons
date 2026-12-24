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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.StringRequestContent;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.MimeTypes;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicModel;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicModelsResponse;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicRequest;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicTool;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The {@link AnthropicApiClient} class encapsulates the HTTP communication with the Anthropic Messages and Models
 * APIs.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicApiClient {
    private static final String API_BASE_URL = "https://api.anthropic.com/v1";
    private static final String HEADER_API_KEY = "x-api-key";
    private static final String HEADER_VERSION = "anthropic-version";
    private static final String HEADER_BETA = "anthropic-beta";
    private static final String API_VERSION = "2023-06-01";
    private static final String CACHE_EPHEMERAL = "ephemeral";
    private static final String BETA_SERVER_SIDE_FALLBACK = "server-side-fallback-2026-07-01";
    private static final int MAX_ATTEMPTS = 3;
    private static final int MODELS_PAGE_SIZE = 100;
    private static final int MAX_MODEL_PAGES = 10;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(HttpStatus.TOO_MANY_REQUESTS_429,
            HttpStatus.INTERNAL_SERVER_ERROR_500, HttpStatus.BAD_GATEWAY_502, HttpStatus.SERVICE_UNAVAILABLE_503,
            HttpStatus.GATEWAY_TIMEOUT_504, 529);
    /**
     * Model families known to accept the server-side refusal fallback ({@code fallbacks: "default"}). Other models
     * are tried with the fallback once; if the API rejects the request, the model is remembered as not supporting it.
     */
    private static final List<String> FALLBACK_MODEL_PREFIXES = List.of("claude-opus-5", "claude-sonnet-5-5",
            "claude-fable-5-1", "claude-fable-5-2", "claude-mythos-5-1", "claude-mythos-5-2");
    /**
     * Models that think unless told otherwise, with the thinking type that turns it off. Models that always think
     * (such as Claude Opus 5.5) and models that only think on request are not listed: the parameter is left out.
     */
    private static final Map<String, String> THINKING_OFF_TYPES = Map.of("claude-haiku-5-5", "disabled",
            "claude-sonnet-5", "disabled", "claude-opus-5", "disabled", "claude-sonnet-5-5", "between_tools");
    /** Effort levels at which the API rejects turning thinking off. */
    private static final Set<String> THINKING_ONLY_EFFORTS = Set.of("xhigh", "max");

    private final Logger logger = LoggerFactory.getLogger(AnthropicApiClient.class);

    private final HttpClient httpClient;
    private final String apiKey;
    private final Gson gson = new Gson();
    private final Set<String> modelsWithoutRefusalFallback = ConcurrentHashMap.newKeySet();

    public AnthropicApiClient(HttpClient httpClient, String apiKey) {
        this.httpClient = httpClient;
        this.apiKey = apiKey;
    }

    /**
     * Settings applied to a Messages API request.
     *
     * @param model the model id
     * @param maxTokens the maximum number of output tokens, including thinking
     * @param effort the effort level, or null to use the model's default
     * @param thinking true to request adaptive thinking with summarized output, false to turn thinking off where
     *            the model allows it
     * @param refusalFallback whether to let the API retry a refused request on a fallback model
     * @param timeoutSeconds the request timeout in seconds; no retry is started once this time has passed
     */
    public record Settings(String model, int maxTokens, @Nullable String effort, boolean thinking,
            boolean refusalFallback, int timeoutSeconds) {

        /**
         * @return these settings with the timeout lowered to {@code maxTimeoutSeconds} if it is higher
         */
        public Settings withMaxTimeout(int maxTimeoutSeconds) {
            return timeoutSeconds <= maxTimeoutSeconds ? this
                    : new Settings(model, maxTokens, effort, thinking, refusalFallback, maxTimeoutSeconds);
        }

        /**
         * @return these settings with adaptive thinking requested at the given effort
         */
        public Settings withThinking(String thinkingEffort) {
            return new Settings(model, maxTokens, thinkingEffort, true, refusalFallback, timeoutSeconds);
        }
    }

    /**
     * Sends a single prompt without tools.
     *
     * @param prompt the user prompt
     * @param systemMessage the system prompt, or null
     * @param settings the request settings
     * @return the response
     * @throws AnthropicApiException if the request fails
     */
    public AnthropicResponse sendPrompt(String prompt, @Nullable String systemMessage, Settings settings)
            throws AnthropicApiException {
        List<AnthropicMessage> messages = List
                .of(AnthropicMessage.of(AnthropicMessage.ROLE_USER, List.of(AnthropicContentBlock.text(prompt))));
        return sendMessages(messages, List.of(), systemMessage, settings);
    }

    /**
     * Sends a conversation with tools to the Messages API.
     *
     * @param messages the conversation, ending with a user message
     * @param tools the tools the model may call
     * @param systemMessage the system prompt, or null
     * @param settings the request settings
     * @return the response
     * @throws AnthropicApiException if the request fails
     */
    public AnthropicResponse sendMessages(List<AnthropicMessage> messages, List<AnthropicTool> tools,
            @Nullable String systemMessage, Settings settings) throws AnthropicApiException {
        return sendMessages(messages, tools, systemMessage, null, settings);
    }

    /**
     * Sends a conversation with tools to the Messages API, with a part of the system prompt that differs between
     * callers.
     * <p>
     * The {@code uncachedSystemSuffix} (e.g. the location of a voice satellite) is sent as a separate system block
     * after a cache breakpoint, so that callers with different suffixes share the cached tools and system prompt.
     *
     * @param messages the conversation, ending with a user message
     * @param tools the tools the model may call
     * @param systemMessage the system prompt, or null
     * @param uncachedSystemSuffix text to add to the system prompt behind the cache breakpoint, or null
     * @param settings the request settings
     * @return the response
     * @throws AnthropicApiException if the request fails
     */
    public AnthropicResponse sendMessages(List<AnthropicMessage> messages, List<AnthropicTool> tools,
            @Nullable String systemMessage, @Nullable String uncachedSystemSuffix, Settings settings)
            throws AnthropicApiException {
        String model = settings.model();
        boolean knownFallbackModel = supportsRefusalFallback(model);
        boolean fallback = settings.refusalFallback()
                && (knownFallbackModel || !modelsWithoutRefusalFallback.contains(model));
        Object system = system(systemMessage, uncachedSystemSuffix);
        String body = requestBody(messages, tools, system, settings, fallback);
        String url = API_BASE_URL + "/messages";
        logger.debug("Request to {} (POST): model = {}, payload size = {} bytes", url, model,
                body.getBytes(StandardCharsets.UTF_8).length);
        logger.trace("Request payload to {} (POST):\n{}", url, body);

        long start = System.nanoTime();
        for (int attempt = 1;; attempt++) {
            ContentResponse response = send(messagesRequest(url, body, fallback, settings.timeoutSeconds()));
            int status = response.getStatus();
            String responseBody = response.getContentAsString();
            if (status == HttpStatus.OK_200) {
                logger.trace("Response payload from {} (POST):\n{}", url, responseBody);
                AnthropicResponse result = parse(responseBody, AnthropicResponse.class);
                logUsage(result);
                return result;
            }
            logger.debug("Error response from {} (POST) on attempt {}: HTTP {}: {}", url, attempt, status,
                    responseBody);
            if (status == HttpStatus.BAD_REQUEST_400 && fallback && !knownFallbackModel) {
                // the model may not accept the refusal fallback; try once without it
                AnthropicResponse result = sendWithoutFallback(messages, tools, system, settings, url);
                modelsWithoutRefusalFallback.add(model);
                logger.debug("Model {} does not accept the refusal fallback; sending requests without it", model);
                return result;
            }
            long sleepMillis = 1000L * attempt;
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (!RETRYABLE_STATUSES.contains(status) || attempt >= MAX_ATTEMPTS
                    || elapsedMillis + sleepMillis >= TimeUnit.SECONDS.toMillis(settings.timeoutSeconds())) {
                throw errorResponse("Messages request failed", status, responseBody);
            }
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AnthropicApiException("Interrupted while waiting to retry the request", e);
            }
        }
    }

    /**
     * Sends a request without the refusal fallback and without retries, after a request with it was rejected.
     */
    private AnthropicResponse sendWithoutFallback(List<AnthropicMessage> messages, List<AnthropicTool> tools,
            @Nullable Object system, Settings settings, String url) throws AnthropicApiException {
        String body = requestBody(messages, tools, system, settings, false);
        ContentResponse response = send(messagesRequest(url, body, false, settings.timeoutSeconds()));
        String responseBody = response.getContentAsString();
        if (response.getStatus() != HttpStatus.OK_200) {
            logger.debug("Error response from {} (POST) without refusal fallback: HTTP {}: {}", url,
                    response.getStatus(), responseBody);
            throw errorResponse("Messages request failed", response.getStatus(), responseBody);
        }
        logger.trace("Response payload from {} (POST):\n{}", url, responseBody);
        AnthropicResponse result = parse(responseBody, AnthropicResponse.class);
        logUsage(result);
        return result;
    }

    private String requestBody(List<AnthropicMessage> messages, List<AnthropicTool> tools, @Nullable Object system,
            Settings settings, boolean fallback) {
        String effort = settings.effort();
        AnthropicRequest request = new AnthropicRequest(settings.model(), settings.maxTokens(), system, messages,
                tools.isEmpty() ? null : tools, thinking(settings),
                effort != null && !effort.isBlank() ? new AnthropicRequest.OutputConfig(effort) : null,
                new AnthropicRequest.CacheControl(CACHE_EPHEMERAL), fallback ? "default" : null);
        return gson.toJson(request);
    }

    private Request messagesRequest(String url, String body, boolean fallback, int timeoutSeconds) {
        return httpClient.newRequest(url).method(HttpMethod.POST).timeout(timeoutSeconds, TimeUnit.SECONDS)
                .headers(h -> {
                    h.put(HEADER_API_KEY, apiKey);
                    h.put(HEADER_VERSION, API_VERSION);
                    if (fallback) {
                        h.put(HEADER_BETA, BETA_SERVER_SIDE_FALLBACK);
                    }
                }).body(new StringRequestContent(MimeTypes.Type.APPLICATION_JSON.asString(), body,
                        StandardCharsets.UTF_8));
    }

    /**
     * Fetches the models available to the API key, newest first.
     *
     * @param timeoutSeconds the request timeout in seconds
     * @return the models
     * @throws AnthropicApiException if the request fails
     */
    public List<AnthropicModel> fetchModels(int timeoutSeconds) throws AnthropicApiException {
        List<AnthropicModel> models = new ArrayList<>();
        String afterId = null;
        for (int page = 0; page < MAX_MODEL_PAGES; page++) {
            String url = API_BASE_URL + "/models?limit=" + MODELS_PAGE_SIZE;
            if (afterId != null) {
                url += "&after_id=" + afterId;
            }
            Request httpRequest = httpClient.newRequest(url).method(HttpMethod.GET)
                    .timeout(timeoutSeconds, TimeUnit.SECONDS).headers(h -> {
                        h.put(HEADER_API_KEY, apiKey);
                        h.put(HEADER_VERSION, API_VERSION);
                    });
            logger.debug("Request to {} (GET)", url);
            ContentResponse response = send(httpRequest);
            String responseBody = response.getContentAsString();
            if (response.getStatus() != HttpStatus.OK_200) {
                throw errorResponse("Fetching models failed", response.getStatus(), responseBody);
            }
            AnthropicModelsResponse modelsPage = parse(responseBody, AnthropicModelsResponse.class);
            List<AnthropicModel> data = modelsPage.data();
            if (data != null) {
                models.addAll(data);
            }
            afterId = modelsPage.lastId();
            if (!modelsPage.hasMore() || afterId == null) {
                break;
            }
        }
        return models;
    }

    /**
     * Builds the system prompt. It always ends its cached part with an explicit breakpoint, so that new
     * conversations reuse the cached tools and system prompt (which holds the Items) instead of writing them again;
     * the top-level automatic breakpoint only caches up to the end of each conversation.
     */
    private static @Nullable Object system(@Nullable String systemMessage, @Nullable String uncachedSystemSuffix) {
        boolean hasSuffix = uncachedSystemSuffix != null && !uncachedSystemSuffix.isBlank();
        if (systemMessage == null || systemMessage.isBlank()) {
            return hasSuffix ? uncachedSystemSuffix : null;
        }
        AnthropicRequest.SystemBlock cached = AnthropicRequest.SystemBlock.text(systemMessage,
                new AnthropicRequest.CacheControl(CACHE_EPHEMERAL));
        return hasSuffix && uncachedSystemSuffix != null
                ? List.of(cached, AnthropicRequest.SystemBlock.text(uncachedSystemSuffix, null))
                : List.of(cached);
    }

    private static AnthropicRequest.@Nullable Thinking thinking(Settings settings) {
        if (settings.thinking()) {
            return new AnthropicRequest.Thinking("adaptive", "summarized");
        }
        String effort = settings.effort();
        String offType = THINKING_OFF_TYPES.get(settings.model());
        return offType == null || effort != null && THINKING_ONLY_EFFORTS.contains(effort) ? null
                : new AnthropicRequest.Thinking(offType, null);
    }

    static boolean supportsRefusalFallback(String model) {
        return FALLBACK_MODEL_PREFIXES.stream().anyMatch(model::startsWith);
    }

    private ContentResponse send(Request request) throws AnthropicApiException {
        try {
            return request.send();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AnthropicApiException("Interrupted while communicating with the Anthropic API", e);
        } catch (TimeoutException | ExecutionException e) {
            throw new AnthropicApiException("Could not connect to the Anthropic API: " + e.getMessage(), e);
        }
    }

    private <T> T parse(String body, Class<T> type) throws AnthropicApiException {
        @Nullable
        T result;
        try {
            result = gson.fromJson(body, type);
        } catch (JsonParseException e) {
            throw new AnthropicApiException("Failed to parse response: " + e.getMessage(), e);
        }
        if (result == null) {
            throw new AnthropicApiException("Failed to parse response: response was empty");
        }
        return result;
    }

    private AnthropicApiException errorResponse(String prefix, int status, String body) {
        String apiMessage = apiErrorMessage(body);
        String detail = apiMessage != null ? apiMessage : body.length() > 200 ? body.substring(0, 200) : body;
        return new AnthropicApiException(prefix + " with HTTP " + status + ": " + detail, status, apiMessage);
    }

    private @Nullable String apiErrorMessage(String body) {
        try {
            JsonElement root = JsonParser.parseString(body);
            if (root.isJsonObject() && root.getAsJsonObject().get("error") instanceof JsonObject error) {
                String message = AnthropicResponse.stringField(error, "message");
                if (!message.isEmpty()) {
                    return message;
                }
            }
        } catch (JsonParseException e) {
            // not a JSON error body
        }
        return null;
    }

    private void logUsage(AnthropicResponse response) {
        AnthropicUsage usage = response.usage();
        if (usage != null) {
            logger.debug(
                    "Response: stop reason = {}, input tokens = {}, cache read tokens = {}, cache write tokens = {}, output tokens = {}",
                    response.stopReason(), usage.inputTokens(), usage.cacheReadInputTokens(),
                    usage.cacheCreationInputTokens(), usage.outputTokens());
        }
    }
}
