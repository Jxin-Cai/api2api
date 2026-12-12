package com.api2api.application.channel;

import com.api2api.application.channel.dto.ProviderModelCatalog;
import com.api2api.domain.channel.model.ChannelModelStatus;
import com.api2api.domain.channel.model.ChannelModelSupport;
import com.api2api.domain.channel.model.ProviderChannel;
import com.api2api.domain.channel.repository.ProviderChannelRepository;
import com.api2api.domain.credential.model.ModelGroup;
import com.api2api.domain.credential.model.ModelGroupId;
import com.api2api.domain.credential.model.ModelName;
import com.api2api.domain.credential.repository.ModelGroupRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Current provider support, derived without modifying model permissions or explicit switches. */
@Service
@RequiredArgsConstructor
public class ProviderModelAvailabilityService {

    @NonNull private final ProviderChannelRepository channelRepository;
    @NonNull private final Clock clock;
    @NonNull private final ModelGroupRepository groups;

    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public Set<ModelName> availableModels() {
        return availableModels(channelRepository.findAll());
    }

    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public ProviderModelCatalog catalog() {
        List<ProviderChannel> channels = channelRepository.findAll();
        Instant now = Instant.now(clock);
        // Exclusions follow configured request names, independent of routing status or group permissions.
        Set<ModelName> configured = channels.stream()
                .flatMap(channel -> channel.supportedModels().stream())
                .map(model -> ModelName.of(model.requestedModel().value()))
                .collect(Collectors.toUnmodifiableSet());
        return new ProviderModelCatalog(configured, channels.stream().collect(Collectors.toUnmodifiableMap(
                ProviderChannel::id, channel -> availableModels(channel, now).collect(Collectors.toUnmodifiableSet()))));
    }

    public Set<ModelName> availableModels(ModelGroupId groupId) {
        return availableModels(allowedChannels(groupId, channelRepository.findAll()));
    }

    public List<ProviderChannel> allowedChannels(ModelGroupId groupId, List<ProviderChannel> channels) {
        // Fail closed when the group has disappeared; never fall back to global routes.
        return groups.findById(groupId)
                .map(group -> channels.stream().filter(channel -> group.allowsChannel(channel.id())).toList())
                .orElse(List.of());
    }

    private Set<ModelName> availableModels(List<ProviderChannel> channels) {
        Instant now = Instant.now(clock);
        return channels.stream().flatMap(channel -> availableModels(channel, now)).collect(Collectors.toUnmodifiableSet());
    }

    private Stream<ModelName> availableModels(ProviderChannel channel, Instant now) {
        if (!channel.isEnabledForRouting()) return Stream.empty();
        return channel.supportedModels().stream()
                .filter(model -> channel.supportsUpstreamProtocol(model.upstreamProtocol()))
                .filter(model -> isAvailable(model, now))
                .map(model -> ModelName.of(model.requestedModel().value()));
    }

    private boolean isAvailable(ChannelModelSupport model, Instant now) {
        // Routing restores expired isolation before selecting a channel. Model listing must also
        // recover at that instant, without a database write inside this read-only query.
        return model.status() == ChannelModelStatus.ENABLED
                || (model.status() == ChannelModelStatus.RATE_LIMITED
                    && model.rateLimitResetAt() != null
                    && !model.rateLimitResetAt().isAfter(now));
    }
}
