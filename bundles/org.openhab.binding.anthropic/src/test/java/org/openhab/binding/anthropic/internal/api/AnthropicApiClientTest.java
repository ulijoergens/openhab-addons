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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.io.Content;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicContentBlock;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicMessage;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicModel;
import org.openhab.binding.anthropic.internal.api.dto.AnthropicResponse;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests the requests built and the responses parsed by {@link AnthropicApiClient}.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
public class AnthropicApiClientTest {

    private static final String RESPONSE_JSON = """
            {"id":"msg_1","model":"claude-opus-5-5","stop_reason":"end_turn",
             "content":[{"type":"thinking","thinking":"","signature":"sig"},{"type":"text","text":"Lamp1 is on."}],
             "usage":{"input_tokens":10,"output_tokens":5}}""";

    private @NonNullByDefault({}) HttpClient httpClient;
    private @NonNullByDefault({}) Request request;
    private @NonNullByDefault({}) ContentResponse response;
    private @NonNullByDefault({}) AnthropicApiClient apiClient;

    private static <T> T typedMock(Class<T> clazz) {
        return Objects.requireNonNull(mock(clazz));
    }

    @BeforeEach
    public void setUp() throws Exception {
        httpClient = typedMock(HttpClient.class);
        request = typedMock(Request.class);
        response = typedMock(ContentResponse.class);

        when(httpClient.newRequest(anyString())).thenReturn(request);
        when(request.method(any(HttpMethod.class))).thenReturn(request);
        when(request.timeout(anyLong(), any(TimeUnit.class))).thenReturn(request);
        when(request.headers(any())).thenReturn(request);
        when(request.body(any(Request.Content.class))).thenReturn(request);
        when(request.send()).thenReturn(response);
        when(response.getStatus()).thenReturn(HttpStatus.OK_200);
        when(response.getContentAsString()).thenReturn(RESPONSE_JSON);

        apiClient = new AnthropicApiClient(httpClient, "test-key");
    }

    @Test
    public void promptRequestCarriesModelSettingsAndCaching() throws Exception {
        AnthropicResponse result = apiClient.sendPrompt("Is Lamp1 on?", "Be brief.",
                new AnthropicApiClient.Settings("claude-opus-5-5", 1000, "low", true, true, 30));

        assertEquals("Lamp1 is on.", result.getText());
        JsonObject body = captureRequestBody();
        assertEquals("claude-opus-5-5", body.get("model").getAsString());
        assertEquals(1000, body.get("max_tokens").getAsInt());
        JsonObject system = body.getAsJsonArray("system").get(0).getAsJsonObject();
        assertEquals("Be brief.", system.get("text").getAsString());
        // the explicit breakpoint lets new conversations reuse the cached tools and system prompt
        assertEquals("ephemeral", system.getAsJsonObject("cache_control").get("type").getAsString());
        assertEquals("adaptive", body.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("summarized", body.getAsJsonObject("thinking").get("display").getAsString());
        assertEquals("low", body.getAsJsonObject("output_config").get("effort").getAsString());
        assertEquals("ephemeral", body.getAsJsonObject("cache_control").get("type").getAsString());
        assertEquals("default", body.get("fallbacks").getAsString());
        assertFalse(body.has("tools"));
        assertFalse(body.has("temperature"));
        JsonObject message = body.getAsJsonArray("messages").get(0).getAsJsonObject();
        assertEquals("user", message.get("role").getAsString());
        assertEquals("Is Lamp1 on?",
                message.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());

        HttpFields headers = captureHeaders();
        assertEquals("test-key", headers.get("x-api-key"));
        assertEquals("2023-06-01", headers.get("anthropic-version"));
        assertEquals("server-side-fallback-2026-07-01", headers.get("anthropic-beta"));
    }

    @Test
    public void optionalSettingsAreOmitted() throws Exception {
        apiClient.sendPrompt("Hi", null,
                new AnthropicApiClient.Settings("claude-haiku-4-5", 500, "", false, false, 30));

        JsonObject body = captureRequestBody();
        assertFalse(body.has("system"));
        assertFalse(body.has("thinking"));
        assertFalse(body.has("output_config"));
        assertFalse(body.has("fallbacks"));
        assertNull(captureHeaders().get("anthropic-beta"));
    }

    private @Nullable String thinkingType(String model, String effort) throws Exception {
        apiClient.sendPrompt("Hi", null, new AnthropicApiClient.Settings(model, 500, effort, false, false, 30));
        JsonObject thinking = captureRequestBody().getAsJsonObject("thinking");
        if (thinking == null) {
            return null;
        }
        assertFalse(thinking.has("display"));
        return thinking.get("type").getAsString();
    }

    @Test
    public void thinkingIsTurnedOffForAModelThatThinksByDefault() throws Exception {
        assertEquals("disabled", thinkingType("claude-haiku-5-5", "low"));
    }

    @Test
    public void thinkingIsLeftOutIfTheEffortNeedsIt() throws Exception {
        assertNull(thinkingType("claude-haiku-5-5", "max"));
    }

    @Test
    public void thinkingIsLeftOutForAModelThatAlwaysThinks() throws Exception {
        assertNull(thinkingType("claude-opus-5-5", "low"));
    }

    @Test
    public void unknownModelRejectingTheRefusalFallbackIsRetriedAndRemembered() throws Exception {
        when(response.getStatus()).thenReturn(HttpStatus.BAD_REQUEST_400, HttpStatus.OK_200);
        when(response.getContentAsString()).thenReturn("""
                {"type":"error","error":{"type":"invalid_request_error","message":"fallbacks: not supported"}}""",
                RESPONSE_JSON);
        AnthropicApiClient.Settings settings = new AnthropicApiClient.Settings("claude-haiku-4-5", 500, null, false,
                true, 30);

        assertEquals("Lamp1 is on.", apiClient.sendPrompt("Hi", null, settings).getText());
        when(response.getStatus()).thenReturn(HttpStatus.OK_200);
        when(response.getContentAsString()).thenReturn(RESPONSE_JSON);
        apiClient.sendPrompt("Hi again", null, settings);

        List<JsonObject> bodies = captureRequestBodies();
        assertEquals(3, bodies.size());
        assertEquals("default", bodies.get(0).get("fallbacks").getAsString());
        assertFalse(bodies.get(1).has("fallbacks"));
        assertFalse(bodies.get(2).has("fallbacks"), "the model is remembered as not accepting the fallback");
    }

    @Test
    public void knownModelRejectionIsNotRetriedWithoutTheFallback() throws Exception {
        when(response.getStatus()).thenReturn(HttpStatus.BAD_REQUEST_400);
        when(response.getContentAsString()).thenReturn("""
                {"type":"error","error":{"type":"invalid_request_error","message":"bad request"}}""");

        assertThrows(AnthropicApiException.class, () -> apiClient.sendPrompt("Hi", null,
                new AnthropicApiClient.Settings("claude-opus-5-5", 500, null, false, true, 30)));
        verify(request, times(1)).send();
    }

    @Test
    public void settingsTimeoutIsOnlyLowered() {
        AnthropicApiClient.Settings settings = new AnthropicApiClient.Settings("claude-opus-5-5", 500, null, false,
                true, 30);

        assertEquals(10, settings.withMaxTimeout(10).timeoutSeconds());
        assertSame(settings, settings.withMaxTimeout(60));
    }

    @Test
    public void uncachedSystemSuffixIsSentAsSecondSystemBlock() throws Exception {
        apiClient.sendMessages(
                List.of(AnthropicMessage.of(AnthropicMessage.ROLE_USER, List.of(AnthropicContentBlock.text("Hi")))),
                List.of(), "You control a smart home.", "Your location (item name): Kitchen",
                new AnthropicApiClient.Settings("claude-opus-5-5", 1000, "low", true, true, 30));

        JsonObject body = captureRequestBody();
        JsonArray system = body.getAsJsonArray("system");
        assertEquals(2, system.size());
        JsonObject cached = system.get(0).getAsJsonObject();
        assertEquals("text", cached.get("type").getAsString());
        assertEquals("You control a smart home.", cached.get("text").getAsString());
        assertEquals("ephemeral", cached.getAsJsonObject("cache_control").get("type").getAsString());
        JsonObject location = system.get(1).getAsJsonObject();
        assertEquals("Your location (item name): Kitchen", location.get("text").getAsString());
        assertFalse(location.has("cache_control"));
        // the automatic breakpoint still caches the growing conversation
        assertEquals("ephemeral", body.getAsJsonObject("cache_control").get("type").getAsString());
    }

    @Test
    public void refusalFallbackIsLimitedToSupportingModels() {
        assertTrue(AnthropicApiClient.supportsRefusalFallback("claude-opus-5-5"));
        assertTrue(AnthropicApiClient.supportsRefusalFallback("claude-sonnet-5-5"));
        assertFalse(AnthropicApiClient.supportsRefusalFallback("claude-sonnet-5"));
        assertFalse(AnthropicApiClient.supportsRefusalFallback("claude-haiku-5-5"));
    }

    @Test
    public void clientErrorIsNotRetriedAndReportsTheApiMessage() throws Exception {
        when(response.getStatus()).thenReturn(HttpStatus.BAD_REQUEST_400);
        when(response.getContentAsString()).thenReturn("""
                {"type":"error","error":{"type":"invalid_request_error","message":"max_tokens: too large"}}""");

        AnthropicApiException e = assertThrows(AnthropicApiException.class, () -> apiClient.sendPrompt("Hi", null,
                new AnthropicApiClient.Settings("claude-opus-5-5", 1, null, false, false, 30)));

        assertTrue(Objects.requireNonNull(e.getMessage()).contains("max_tokens: too large"));
        assertEquals("max_tokens: too large", e.getApiMessage());
        assertEquals(HttpStatus.BAD_REQUEST_400, e.getHttpStatus());
        assertFalse(e.isAuthenticationError());
        verify(request, times(1)).send();
    }

    @Test
    public void overloadedResponseIsRetried() throws Exception {
        when(response.getStatus()).thenReturn(529, HttpStatus.OK_200);

        AnthropicResponse result = apiClient.sendPrompt("Hi", null,
                new AnthropicApiClient.Settings("claude-opus-5-5", 100, null, false, false, 30));

        assertEquals("Lamp1 is on.", result.getText());
        verify(request, times(2)).send();
    }

    @Test
    public void modelsArePaged() throws Exception {
        when(response.getContentAsString()).thenReturn(
                """
                        {"data":[{"id":"claude-opus-5-5","display_name":"Claude Opus 5.5"}],"has_more":true,"last_id":"claude-opus-5-5"}""",
                """
                        {"data":[{"id":"claude-haiku-5-5","display_name":"Claude Haiku 5.5"}],"has_more":false,"last_id":"claude-haiku-5-5"}""");

        List<AnthropicModel> models = apiClient.fetchModels(30);

        assertEquals(List.of("claude-opus-5-5", "claude-haiku-5-5"), models.stream().map(AnthropicModel::id).toList());
        assertEquals("Claude Opus 5.5", models.getFirst().displayName());
        verify(httpClient).newRequest("https://api.anthropic.com/v1/models?limit=100&after_id=claude-opus-5-5");
    }

    private List<JsonObject> captureRequestBodies() throws Exception {
        ArgumentCaptor<Request.Content> captor = ArgumentCaptor.forClass(Request.Content.class);
        verify(request, atLeastOnce()).body(captor.capture());
        List<JsonObject> bodies = new ArrayList<>();
        for (Request.Content content : captor.getAllValues()) {
            bodies.add(
                    JsonParser.parseString(Content.Source.asString(content, StandardCharsets.UTF_8)).getAsJsonObject());
        }
        return bodies;
    }

    private JsonObject captureRequestBody() throws Exception {
        ArgumentCaptor<Request.Content> captor = ArgumentCaptor.forClass(Request.Content.class);
        verify(request).body(captor.capture());
        String body = Content.Source.asString(Objects.requireNonNull(captor.getValue()), StandardCharsets.UTF_8);
        return JsonParser.parseString(body).getAsJsonObject();
    }

    @SuppressWarnings("unchecked")
    private HttpFields captureHeaders() {
        ArgumentCaptor<Consumer<HttpFields.Mutable>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(request).headers(captor.capture());
        HttpFields.Mutable fields = HttpFields.build();
        Objects.requireNonNull(captor.getValue()).accept(fields);
        return fields;
    }
}
