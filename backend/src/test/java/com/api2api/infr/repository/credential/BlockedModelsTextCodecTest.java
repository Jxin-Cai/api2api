package com.api2api.infr.repository.credential;

import static org.assertj.core.api.Assertions.assertThat;

import com.api2api.domain.credential.model.BlockedModels;
import com.api2api.domain.credential.model.ModelName;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BlockedModelsTextCodecTest {
    @Test
    void test_preserves_channel_names_when_round_tripping_exclusions() {
        // Arrange
        var exclusions = BlockedModels.of(Set.of(ModelName.of("a".repeat(255)), ModelName.of("provider/a,b")));

        // Act
        var restored = BlockedModelsTextCodec.decode(BlockedModelsTextCodec.encode(exclusions));

        // Assert
        assertThat(restored).isEqualTo(exclusions);
    }
}
