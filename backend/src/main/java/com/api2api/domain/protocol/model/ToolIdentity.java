package com.api2api.domain.protocol.model;

/** Original Responses tool identity scoped to a single conversion attempt. */
public record ToolIdentity(String namespace, String name, boolean custom) {}
