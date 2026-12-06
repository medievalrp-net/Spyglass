package net.medievalrp.spyglass.plugin.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.spongepowered.configurate.BasicConfigurationNode;
import org.spongepowered.configurate.serialize.SerializationException;

/** The piston knobs (#384) read from the {@code events.piston} entry. */
class SpyglassConfigPistonsTest {

    @Test
    void absentKeysDefault() {
        SpyglassConfig.Pistons pistons = SpyglassConfig.parsePistons(BasicConfigurationNode.root());

        assertThat(pistons).isEqualTo(SpyglassConfig.Pistons.DEFAULT);
        assertThat(pistons.chunkCap()).isEqualTo(100);
        assertThat(pistons.quiet().seconds()).isEqualTo(5);
    }

    @Test
    void explicitValuesAreRead() throws SerializationException {
        BasicConfigurationNode root = BasicConfigurationNode.root();
        root.node("events", "piston", "chunk-cap").set(20);
        root.node("events", "piston", "quiet").set("10s");

        SpyglassConfig.Pistons pistons = SpyglassConfig.parsePistons(root);

        assertThat(pistons.chunkCap()).isEqualTo(20);
        assertThat(pistons.quiet().seconds()).isEqualTo(10);
    }

    @Test
    void malformedOrZeroQuietFallsBackSafely() throws SerializationException {
        BasicConfigurationNode root = BasicConfigurationNode.root();
        root.node("events", "piston", "quiet").set("soon");
        assertThat(SpyglassConfig.parsePistons(root).quiet().seconds()).isEqualTo(5);

        root.node("events", "piston", "quiet").set("0s");
        assertThat(SpyglassConfig.parsePistons(root).quiet().seconds()).isEqualTo(1);
    }
}
