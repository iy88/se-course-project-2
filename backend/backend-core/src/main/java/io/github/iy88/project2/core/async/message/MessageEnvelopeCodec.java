package io.github.iy88.project2.core.async.message;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;

public final class MessageEnvelopeCodec {

    private final ObjectMapper mapper;

    public MessageEnvelopeCodec() {
        this(new ObjectMapper().findAndRegisterModules());
    }

    public MessageEnvelopeCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public byte[] encode(MessageEnvelope envelope) {
        try {
            return mapper.writeValueAsBytes(envelope);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Message envelope cannot be encoded", exception);
        }
    }

    public MessageEnvelope decode(byte[] encoded) {
        try {
            return mapper.readValue(encoded, MessageEnvelope.class);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Message envelope is invalid", exception);
        }
    }
}
