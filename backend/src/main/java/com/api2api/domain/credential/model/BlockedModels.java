package com.api2api.domain.credential.model;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Exclusions shared by a group and its keys. New models are allowed by default. */
public record BlockedModels(Set<ModelName> models) {
    public BlockedModels {
        models = Set.copyOf(models);
    }

    public static BlockedModels of(Set<ModelName> models) {
        return new BlockedModels(models);
    }

    public static BlockedModels empty() {
        return of(Set.of());
    }

    public boolean allows(ModelName model) {
        return !models.contains(Objects.requireNonNull(model, "Model name must not be null"));
    }

    public Set<ModelName> filterAllowed(Set<ModelName> candidates) {
        return candidates.stream().filter(this::allows).collect(Collectors.toUnmodifiableSet());
    }
}
