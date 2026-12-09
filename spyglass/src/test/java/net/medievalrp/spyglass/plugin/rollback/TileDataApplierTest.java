package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.medievalrp.spyglass.api.capture.TileData;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Campfire;
import org.bukkit.block.CommandBlock;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Lectern;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.EntityFactory;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

/**
 * #383: {@link TileDataApplier} writes the generic payload back, and a
 * capture -> apply round trip through {@link TileData} restores the data the
 * issue's TNT test lost (head profile, spawner, lectern book, sign style).
 */
class TileDataApplierTest {

    private static final UUID OWNER = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @Test
    void nullBlankOrMalformedPayloadTouchesNothing() {
        Sign sign = mock(Sign.class);
        TileDataApplier.apply(sign, null);
        TileDataApplier.apply(sign, " ");
        TileDataApplier.apply(sign, "{not json");
        TileDataApplier.apply(sign, "[1,2]");
        verifyNoInteractions(sign);
    }

    // Captures what the applier hands the ResolvableProfile builder (#390),
    // so a test can assert which parts were set without a running server.
    private static final class RecordingBuilder {
        final ResolvableProfile.Builder builder = mock(ResolvableProfile.Builder.class);
        final ResolvableProfile built = mock(ResolvableProfile.class);

        RecordingBuilder() {
            when(builder.build()).thenReturn(built);
        }
    }

    private static RecordingBuilder applyWithRecordingBuilder(Skull target, String payload) {
        RecordingBuilder recording = new RecordingBuilder();
        java.util.function.Supplier<ResolvableProfile.Builder> previous = TileDataApplier.profileBuilder;
        TileDataApplier.profileBuilder = () -> recording.builder;
        try {
            TileDataApplier.apply(target, payload);
        } finally {
            TileDataApplier.profileBuilder = previous;
        }
        return recording;
    }

    @Test
    void playerHeadRoundTripsProfileAndNoteSound() {
        Skull source = mock(Skull.class);
        ResolvableProfile profile = mock(ResolvableProfile.class);
        when(profile.uuid()).thenReturn(OWNER);
        when(profile.name()).thenReturn("Notch");
        when(profile.properties()).thenReturn(Set.of(new ProfileProperty("textures", "tex", "sig")));
        when(source.getProfile()).thenReturn(profile);
        when(source.getNoteBlockSound()).thenReturn(NamespacedKey.minecraft("entity.zombie.ambient"));
        String payload = TileData.capture(source);

        Skull target = mock(Skull.class);
        RecordingBuilder recording = applyWithRecordingBuilder(target, payload);

        verify(recording.builder).uuid(OWNER);
        verify(recording.builder).name("Notch");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<ProfileProperty>> props = ArgumentCaptor.forClass(Collection.class);
        verify(recording.builder).addProperties(props.capture());
        assertThat(props.getValue()).containsExactly(new ProfileProperty("textures", "tex", "sig"));
        verify(target).setProfile(recording.built);
        verify(target, never()).setPlayerProfile(any());
        verify(target).setNoteBlockSound(NamespacedKey.minecraft("entity.zombie.ambient"));
    }

    @Test
    void textureOnlyHeadIsRestoredWithoutAnIdOrName() {
        // #390: the old path went through Bukkit.createProfile and came back
        // with the nil UUID and an empty name. Only the textures are set.
        Skull target = mock(Skull.class);
        RecordingBuilder recording = applyWithRecordingBuilder(target,
                "{\"v\":1,\"profile\":{\"props\":[{\"name\":\"textures\",\"value\":\"tex\"}]}}");

        verify(recording.builder, never()).uuid(any());
        verify(recording.builder, never()).name(any());
        verify(recording.builder).addProperties(List.of(new ProfileProperty("textures", "tex", null)));
        verify(target).setProfile(recording.built);
    }

    @Test
    void nameOnlyHeadGetsNoId() {
        Skull target = mock(Skull.class);
        RecordingBuilder recording = applyWithRecordingBuilder(target,
                "{\"v\":1,\"profile\":{\"name\":\"Notch\"}}");

        verify(recording.builder).name("Notch");
        verify(recording.builder, never()).uuid(any());
        verify(recording.builder, never()).addProperties(any());
        verify(target).setProfile(recording.built);
    }

    @Test
    void olderPayloadWithNilIdAndEmptyNameKeepsThemAbsent() {
        // A payload re-captured from a head the old applier restored holds
        // the invented nil id and empty name; both read as absent.
        Skull target = mock(Skull.class);
        RecordingBuilder recording = applyWithRecordingBuilder(target,
                "{\"v\":1,\"profile\":{\"id\":\"00000000-0000-0000-0000-000000000000\",\"name\":\"\","
                        + "\"props\":[{\"name\":\"textures\",\"value\":\"tex\",\"sig\":\"s\"}]}}");

        verify(recording.builder, never()).uuid(any());
        verify(recording.builder, never()).name(any());
        verify(recording.builder).addProperties(List.of(new ProfileProperty("textures", "tex", "s")));
    }

    @Test
    void emptyProfileSetsNothing() {
        Skull target = mock(Skull.class);
        RecordingBuilder recording = applyWithRecordingBuilder(target, "{\"v\":1,\"profile\":{}}");

        verifyNoInteractions(recording.builder);
        verify(target, never()).setProfile(any());
    }

    @Test
    void spawnerRoundTripsEntityAndSettings() {
        CreatureSpawner source = spawner(111, 800);
        when(source.getSpawnedType()).thenReturn(EntityType.BLAZE);
        EntitySnapshot snapshot = mock(EntitySnapshot.class);
        when(snapshot.getAsString()).thenReturn("{id:\"minecraft:blaze\"}");
        when(source.getSpawnedEntity()).thenReturn(snapshot);
        String payload = TileData.capture(source);

        CreatureSpawner target = mock(CreatureSpawner.class);
        when(target.getMaxSpawnDelay()).thenReturn(800);  // fresh spawner defaults
        EntitySnapshot rebuilt = mock(EntitySnapshot.class);
        EntityFactory factory = mock(EntityFactory.class);
        when(factory.createEntitySnapshot("{id:\"minecraft:blaze\"}")).thenReturn(rebuilt);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getEntityFactory).thenReturn(factory);
            TileDataApplier.apply(target, payload);
        }

        verify(target).setSpawnedEntity(rebuilt);
        InOrder order = inOrder(target);
        order.verify(target).setMinSpawnDelay(111);
        order.verify(target).setMaxSpawnDelay(800);
        verify(target).setDelay(20);
        verify(target).setSpawnCount(4);
        verify(target).setMaxNearbyEntities(6);
        verify(target).setRequiredPlayerRange(16);
        verify(target).setSpawnRange(4);
    }

    @Test
    void spawnerRaisesMaxBeforeMinWhenTheNewMinExceedsTheCurrentMax() {
        String payload = TileData.capture(spawner(900, 1000));
        CreatureSpawner target = mock(CreatureSpawner.class);
        when(target.getMaxSpawnDelay()).thenReturn(800);

        TileDataApplier.apply(target, payload);

        InOrder order = inOrder(target);
        order.verify(target).setMaxSpawnDelay(1000);
        order.verify(target).setMinSpawnDelay(900);
    }

    @Test
    void lecternRoundTripsBookAndPage() {
        Lectern source = lectern();
        ItemStack book = mock(ItemStack.class);
        when(book.getType()).thenReturn(Material.WRITTEN_BOOK);
        when(book.serializeAsBytes()).thenReturn(new byte[]{7, 7});
        when(source.getSnapshotInventory().getContents()).thenReturn(new ItemStack[]{book});
        when(source.getPage()).thenReturn(2);
        String payload = TileData.capture(source);

        Lectern target = lectern();
        Inventory inventory = target.getSnapshotInventory();
        when(inventory.getSize()).thenReturn(1);
        ItemStack restored = mock(ItemStack.class);
        try (MockedStatic<ItemStack> items = mockStatic(ItemStack.class)) {
            items.when(() -> ItemStack.deserializeBytes(new byte[]{7, 7})).thenReturn(restored);
            TileDataApplier.apply(target, payload);
        }

        InOrder order = inOrder(inventory, target);
        order.verify(inventory).clear();
        order.verify(inventory).setItem(0, restored);
        order.verify(target).setPage(2);
    }

    @Test
    void signRoundTripsColourGlowAndWax() {
        Sign source = sign();
        when(source.getSide(Side.FRONT).getColor()).thenReturn(DyeColor.RED);
        when(source.getSide(Side.FRONT).isGlowingText()).thenReturn(true);
        when(source.getSide(Side.BACK).getColor()).thenReturn(DyeColor.BLACK);
        when(source.isWaxed()).thenReturn(true);
        String payload = TileData.capture(source);

        Sign target = sign();
        TileDataApplier.apply(target, payload);

        verify(target.getSide(Side.FRONT)).setColor(DyeColor.RED);
        verify(target.getSide(Side.FRONT)).setGlowingText(true);
        verify(target.getSide(Side.BACK)).setColor(DyeColor.BLACK);
        verify(target.getSide(Side.BACK)).setGlowingText(false);
        verify(target).setWaxed(true);
    }

    @Test
    void campfireAndCommandBlockApply() {
        Campfire campfire = mock(Campfire.class);
        when(campfire.getSize()).thenReturn(4);
        ItemStack restored = mock(ItemStack.class);
        try (MockedStatic<ItemStack> items = mockStatic(ItemStack.class)) {
            items.when(() -> ItemStack.deserializeBytes(any())).thenReturn(restored);
            TileDataApplier.apply(campfire,
                    "{\"v\":1,\"campfire\":[{\"slot\":1,\"item\":\"AQ==\",\"time\":5,\"total\":600}]}");
        }
        verify(campfire).setItem(1, restored);
        verify(campfire).setCookTime(1, 5);
        verify(campfire).setCookTimeTotal(1, 600);

        CommandBlock command = mock(CommandBlock.class);
        TileDataApplier.apply(command, "{\"v\":1,\"command\":{\"command\":\"say hi\"}}");
        verify(command).setCommand("say hi");
    }

    @Test
    void unknownKeysAndBrokenSectionsDoNotBlockTheRest() {
        Sign target = sign();
        Skull skull = mock(Skull.class);
        // future key + an unparseable profile id: ignored, other sections still apply
        TileDataApplier.apply(skull, "{\"v\":9,\"future\":{\"x\":1},"
                + "\"profile\":{\"id\":\"not-a-uuid\"},\"noteSound\":\"minecraft:block.bell.use\"}");
        verify(skull, never()).setProfile(any());
        verify(skull).setNoteBlockSound(NamespacedKey.minecraft("block.bell.use"));

        TileDataApplier.apply(target, "{\"v\":1,\"sign\":{\"front\":{\"color\":\"NOT_A_DYE\"}}}");
        verify(target.getSide(Side.FRONT)).setColor(eq(DyeColor.BLACK));
    }

    private static CreatureSpawner spawner(int min, int max) {
        CreatureSpawner spawner = mock(CreatureSpawner.class);
        when(spawner.getDelay()).thenReturn(20);
        when(spawner.getMinSpawnDelay()).thenReturn(min);
        when(spawner.getMaxSpawnDelay()).thenReturn(max);
        when(spawner.getSpawnCount()).thenReturn(4);
        when(spawner.getMaxNearbyEntities()).thenReturn(6);
        when(spawner.getRequiredPlayerRange()).thenReturn(16);
        when(spawner.getSpawnRange()).thenReturn(4);
        return spawner;
    }

    private static Lectern lectern() {
        Lectern lectern = mock(Lectern.class);
        Inventory inventory = mock(Inventory.class);
        when(lectern.isSnapshot()).thenReturn(true);
        when(lectern.getSnapshotInventory()).thenReturn(inventory);
        return lectern;
    }

    private static Sign sign() {
        Sign sign = mock(Sign.class);
        SignSide front = mock(SignSide.class);
        SignSide back = mock(SignSide.class);
        when(sign.getSide(Side.FRONT)).thenReturn(front);
        when(sign.getSide(Side.BACK)).thenReturn(back);
        return sign;
    }
}
