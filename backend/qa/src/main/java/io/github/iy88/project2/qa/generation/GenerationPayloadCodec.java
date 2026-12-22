package io.github.iy88.project2.qa.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.Objects;

/** Encodes and strictly decodes the identifier-only payloads stored in payloadRef. */
public final class GenerationPayloadCodec {
    private final ObjectMapper mapper;

    public GenerationPayloadCodec() {
        this(JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build());
    }

    public GenerationPayloadCodec(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper);
    }

    public String encodeTask(GenerationPayloads.GenerationTask payload) {
        return write(payload);
    }

    public GenerationPayloads.GenerationTask decodeTask(String payloadRef) {
        return read(payloadRef, GenerationPayloads.GenerationTask.class);
    }

    public String encodeDeadline(GenerationPayloads.Deadline payload) {
        return write(payload);
    }

    public GenerationPayloads.Deadline decodeDeadline(String payloadRef) {
        return read(payloadRef, GenerationPayloads.Deadline.class);
    }

    public String encodeModelTask(GenerationPayloads.ModelTask payload) {
        return write(payload);
    }

    public GenerationPayloads.ModelTask decodeModelTask(String payloadRef) {
        return read(payloadRef, GenerationPayloads.ModelTask.class);
    }

    public String encodeModelCompleted(GenerationPayloads.ModelCompleted payload) {
        return write(payload);
    }

    public GenerationPayloads.ModelCompleted decodeModelCompleted(String payloadRef) {
        return read(payloadRef, GenerationPayloads.ModelCompleted.class);
    }

    private String write(Object payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Generation payload cannot be encoded", failure);
        }
    }

    private <T> T read(String payloadRef, Class<T> type) {
        if (payloadRef == null || payloadRef.isBlank()) {
            throw new IllegalArgumentException("Generation payload is blank");
        }
        try {
            return mapper.readValue(payloadRef, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Generation payload is invalid", failure);
        }
    }
}
