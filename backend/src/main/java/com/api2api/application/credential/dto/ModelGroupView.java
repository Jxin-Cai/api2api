package com.api2api.application.credential.dto;

import com.api2api.application.channel.dto.ProviderModelCatalog;
import com.api2api.domain.channel.model.ProviderChannelId;
import com.api2api.domain.credential.model.ModelGroup;
import com.api2api.domain.credential.model.ModelName;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Configured permissions plus current provider support and today's per-model consumption. */
public record ModelGroupView(
        ModelGroup group,
        Set<ModelName> blockedModels,
        Set<ProviderChannelId> blockedChannelIds,
        Map<ModelName, BigDecimal> todayUsageByModel,
        Set<ModelName> rateLimitedModels,
        Set<ModelName> effectiveModels
) {

    public ModelGroupView {
        Objects.requireNonNull(group, "Model group must not be null");
        blockedModels = Set.copyOf(blockedModels);
        blockedChannelIds = Set.copyOf(blockedChannelIds);
        todayUsageByModel = Map.copyOf(Objects.requireNonNull(todayUsageByModel, "Today usage must not be null"));
        rateLimitedModels = Set.copyOf(Objects.requireNonNull(rateLimitedModels, "Rate limited models must not be null"));
        effectiveModels = Set.copyOf(Objects.requireNonNull(effectiveModels, "Effective models must not be null"));
    }

    public static ModelGroupView of(ModelGroup group, Map<ModelName, BigDecimal> todayUsageByModel,
                                    ProviderModelCatalog catalog) {
        Map<ModelName, BigDecimal> usage = todayUsageByModel == null ? Map.of() : todayUsageByModel;
        Set<ModelName> blockedModels = group.getBlockedModels().models().stream()
                .filter(catalog.configuredModels()::contains).collect(Collectors.toUnmodifiableSet());
        Set<ProviderChannelId> blockedChannels = group.getBlockedChannelIds().stream()
                .filter(catalog.availableByChannel()::containsKey).collect(Collectors.toUnmodifiableSet());
        Set<ModelName> effectiveModels = group.getBlockedModels().filterAllowed(catalog.availableModels(group));
        return new ModelGroupView(group, blockedModels, blockedChannels, usage, group.rateLimitedModels(usage), effectiveModels);
    }
}
