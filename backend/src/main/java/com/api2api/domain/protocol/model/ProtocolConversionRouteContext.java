package com.api2api.domain.protocol.model;

import java.util.Map;

/** Identifies the concrete upstream route that owns provider-bound protocol state. */
public record ProtocolConversionRouteContext(long providerChannelId, String upstreamModel,
                                             Map<String, ToolIdentity> tools) {
    public ProtocolConversionRouteContext(long providerChannelId, String upstreamModel) {
        this(providerChannelId, upstreamModel, Map.of());
    }

    public ProtocolConversionRouteContext {
        tools = Map.copyOf(tools);
        if (providerChannelId <= 0) {
            throw new IllegalArgumentException("Provider channel id must be greater than 0");
        }
        if (upstreamModel == null || upstreamModel.isBlank()) {
            throw new IllegalArgumentException("Upstream model must not be blank");
        }
    }
}
