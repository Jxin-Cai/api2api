package com.api2api.application.channel.dto;

import com.api2api.application.BusinessException;
import com.api2api.domain.channel.model.ProviderChannelId;
import com.api2api.domain.credential.model.BlockedModels;
import com.api2api.domain.credential.model.ModelGroup;
import com.api2api.domain.credential.model.ModelName;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** All non-deleted channels are keys, even when none of their models can currently route. */
public record ProviderModelCatalog(Set<ModelName> configuredModels,
                                   Map<ProviderChannelId, Set<ModelName>> availableByChannel) {
    public Set<ModelName> availableModels(ModelGroup group) {
        return availableByChannel.entrySet().stream()
                .filter(entry -> group.allowsChannel(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    public void assertExclusionsExist(BlockedModels models, Set<ProviderChannelId> channelIds) {
        if (!availableByChannel.keySet().containsAll(channelIds)) {
            throw new BusinessException("PROVIDER_CHANNEL_NOT_FOUND", "所选渠道不存在或已删除，请刷新后重试");
        }
        if (!configuredModels.containsAll(models.models())) {
            throw new BusinessException("PROVIDER_MODEL_NOT_FOUND", "所选模型已不在任何渠道中，请刷新后重试");
        }
    }
}
