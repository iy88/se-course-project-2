package io.github.iy88.project2.llm;

import com.alibaba.dashscope.api.SynchronizeHalfDuplexApi;
import com.alibaba.dashscope.common.DashScopeResult;
import com.alibaba.dashscope.common.Function;
import com.alibaba.dashscope.common.OutputMode;
import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.common.Task;
import com.alibaba.dashscope.common.TaskGroup;
import com.alibaba.dashscope.embeddings.TextEmbeddingParam;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.protocol.ApiServiceOption;
import com.alibaba.dashscope.protocol.ConnectionOptions;
import com.alibaba.dashscope.protocol.HttpMethod;
import com.alibaba.dashscope.protocol.Protocol;
import com.alibaba.dashscope.protocol.StreamingMode;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** DashScope native synchronous embedding call that retains the outer request and usage fields. */
public final class DashScopeTextEmbeddingModel implements TextEmbeddingModel {
    private final SynchronizeHalfDuplexApi<TextEmbeddingParam> api;

    public DashScopeTextEmbeddingModel(String endpoint, String apiKey, int timeoutMillis) {
        validateEndpoint(endpoint);
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("DashScope embedding requires an API key");
        }
        if (timeoutMillis < 1 || timeoutMillis > 60_000) {
            throw new IllegalArgumentException("Embedding timeout must be within 1-60000 ms");
        }
        Duration timeout = Duration.ofMillis(timeoutMillis);
        var connection = ConnectionOptions.builder().connectTimeout(timeout).readTimeout(timeout)
                .writeTimeout(timeout).build();
        var service = ApiServiceOption.builder().protocol(Protocol.HTTP).httpMethod(HttpMethod.POST)
                .streamingMode(StreamingMode.NONE).outputMode(OutputMode.DIVIDE)
                .taskGroup(TaskGroup.EMBEDDINGS.getValue()).task(Task.TEXT_EMBEDDING.getValue())
                .function(Function.TEXT_EMBEDDING.getValue()).baseHttpUrl(endpoint).build();
        api = new SynchronizeHalfDuplexApi<>(connection, service);
        this.apiKey = apiKey;
    }

    private final String apiKey;

    @Override
    public Result embed(Request request) {
        var parameter = TextEmbeddingParam.builder().apiKey(apiKey).model(request.model())
                .texts(request.texts()).dimension(request.dimensions())
                .textType(request.textType() == TextType.QUERY
                        ? TextEmbeddingParam.TextType.QUERY : TextEmbeddingParam.TextType.DOCUMENT)
                .build();
        DashScopeResult result;
        try {
            result = api.call(parameter);
        } catch (ApiException failure) {
            throw providerFailure(failure);
        } catch (NoApiKeyException failure) {
            throw new CallFailure(false, false, "EMBEDDING_AUTHENTICATION", null, null, null, failure);
        } catch (RuntimeException failure) {
            throw new CallFailure(true, true, "EMBEDDING_RESULT_UNKNOWN", null, null, null, failure);
        }
        var usage = usage(result.getUsage());
        if (result.getStatusCode() != null && result.getStatusCode() >= 400) {
            throw new CallFailure(true, false, "EMBEDDING_REJECTED", result.getRequestId(),
                    usage.promptTokens(), usage.totalTokens(), null);
        }
        if (result.getCode() != null && !result.getCode().isBlank()) {
            throw new CallFailure(true, false, stableCode(result.getCode()), result.getRequestId(),
                    usage.promptTokens(), usage.totalTokens(), null);
        }
        try {
            return new Result(result.getRequestId(), usage.promptTokens(), usage.totalTokens(),
                    items((JsonElement) result.getOutput()));
        } catch (CallFailure malformed) {
            throw new CallFailure(true, false, malformed.errorCode(), result.getRequestId(),
                    usage.promptTokens(), usage.totalTokens(), malformed);
        }
    }

    private static CallFailure providerFailure(ApiException failure) {
        Status status = failure.getStatus();
        if (status == null) {
            return new CallFailure(true, true, "EMBEDDING_RESULT_UNKNOWN", null, null, null, failure);
        }
        var usage = usage(status.getUsage());
        int httpStatus = status.getStatusCode();
        boolean authentication = httpStatus == 401 || "InvalidApiKey".equals(status.getCode());
        boolean unavailable = httpStatus == 429 || httpStatus >= 500;
        String code = authentication ? "EMBEDDING_AUTHENTICATION"
                : unavailable ? "EMBEDDING_UNAVAILABLE" : stableCode(status.getCode());
        return new CallFailure(true, false, code, status.getRequestId(),
                usage.promptTokens(), usage.totalTokens(), failure);
    }

    private static String stableCode(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            return "EMBEDDING_REJECTED";
        }
        return "EMBEDDING_PROVIDER_" + providerCode.replaceAll("[^A-Za-z0-9_]", "_").toUpperCase(java.util.Locale.ROOT);
    }

    private static Usage usage(JsonElement usage) {
        if (usage == null || !usage.isJsonObject()) {
            return new Usage(null, null);
        }
        JsonObject object = usage.getAsJsonObject();
        return new Usage(number(object, "prompt_tokens"), number(object, "total_tokens"));
    }

    private static Long number(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        long parsed = value.getAsLong();
        return parsed < 0 ? null : parsed;
    }

    private static List<Item> items(JsonElement output) {
        if (output == null || !output.isJsonObject()) {
            throw new CallFailure(true, false, "EMBEDDING_RESPONSE_INVALID", null, null, null, null);
        }
        JsonElement embeddings = output.getAsJsonObject().get("embeddings");
        if (embeddings == null || !embeddings.isJsonArray()) {
            throw new CallFailure(true, false, "EMBEDDING_RESPONSE_INVALID", null, null, null, null);
        }
        JsonArray array = embeddings.getAsJsonArray();
        List<Item> items = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                throw new CallFailure(true, false, "EMBEDDING_RESPONSE_INVALID", null, null, null, null);
            }
            JsonObject object = element.getAsJsonObject();
            JsonElement index = object.has("index") ? object.get("index") : object.get("text_index");
            JsonElement vector = object.get("embedding");
            if (index == null || vector == null || !vector.isJsonArray()) {
                throw new CallFailure(true, false, "EMBEDDING_RESPONSE_INVALID", null, null, null, null);
            }
            float[] values = new float[vector.getAsJsonArray().size()];
            for (int position = 0; position < values.length; position++) {
                values[position] = vector.getAsJsonArray().get(position).getAsFloat();
            }
            items.add(new Item(index.getAsInt(), values));
        }
        return items;
    }

    private static void validateEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("DashScope embedding endpoint must be a valid URL", failure);
        }
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null
                || !(host.matches("dashscope(-intl|-us)?\\.aliyuncs\\.com")
                        || host.endsWith(".maas.aliyuncs.com"))
                || !"/api/v1".equals(uri.getPath()) || uri.getRawUserInfo() != null
                || uri.getPort() != -1 || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Expected an Alibaba Cloud DashScope HTTPS /api/v1 endpoint");
        }
    }

    private record Usage(Long promptTokens, Long totalTokens) {
    }
}
