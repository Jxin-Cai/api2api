package com.api2api.infr.repository.credential;

import com.api2api.domain.credential.model.BlockedModels;
import com.api2api.domain.credential.model.ModelName;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.stream.Collectors;

/** JSON array shared by credential and group persistence. Invalid data must not grant access. */
public final class BlockedModelsTextCodec {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private BlockedModelsTextCodec() {
    }

    public static String encode(BlockedModels exclusions) {
        try {
            return MAPPER.writeValueAsString(exclusions.models().stream().map(ModelName::value).sorted().toList());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to encode blocked models", exception);
        }
    }

    public static BlockedModels decode(String text) {
        try {
            String[] names = MAPPER.readValue(text, String[].class);
            return BlockedModels.of(Arrays.stream(names).map(ModelName::of).collect(Collectors.toSet()));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to decode blocked models", exception);
        }
    }
}
