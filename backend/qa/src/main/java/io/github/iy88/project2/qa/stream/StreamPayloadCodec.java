package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Objects;

/** JSON projection codec used for persisted stream payloads and image-free SSE frames. */
public final class StreamPayloadCodec {
    private final ObjectMapper mapper;

    public StreamPayloadCodec() {
        this(new ObjectMapper().findAndRegisterModules());
    }

    public StreamPayloadCodec(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper is required");
    }

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("stream payload could not be serialized", failure);
        }
    }

    public JsonNode readTree(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("stream payload is not valid JSON", failure);
        }
    }

    public <T> T read(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("stream payload could not be read", failure);
        }
    }
}
