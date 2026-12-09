package net.medievalrp.spyglass.api.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.papermc.paper.datacomponent.item.ResolvableProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Campfire;
import org.bukkit.block.Chest;
import org.bukkit.block.CommandBlock;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Lectern;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

/**
 * #383: {@link TileData#capture} builds the generic block-entity payload from
 * Bukkit API values, and {@link BlockSnapshots} threads it into the snapshot.
 */
class TileDataTest {

    private static final UUID OWNER = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @Test
    void playerHeadCapturesProfileTexturesAndNoteSound() {
        Skull skull = mock(Skull.class);
        ResolvableProfile profile = mock(ResolvableProfile.class);
        when(profile.uuid()).thenReturn(OWNER);
        when(profile.name()).thenReturn("Notch");
        when(profile.properties()).thenReturn(Set.of(new ProfileProperty("textures", "tex", "sig")));
        when(skull.getProfile()).thenReturn(profile);
        when(skull.getNoteBlockSound()).thenReturn(NamespacedKey.minecraft("entity.zombie.ambient"));

        JsonObject json = parse(TileData.capture(skull));

        assertThat(json.get("v").getAsInt()).isEqualTo(TileData.VERSION);
        JsonObject p = json.getAsJsonObject("profile");
        assertThat(p.get("id").getAsString()).isEqualTo(OWNER.toString());
        assertThat(p.get("name").getAsString()).isEqualTo("Notch");
        JsonObject prop = p.getAsJsonArray("props").get(0).getAsJsonObject();
        assertThat(prop.get("name").getAsString()).isEqualTo("textures");
        assertThat(prop.get("value").getAsString()).isEqualTo("tex");
        assertThat(prop.get("sig").getAsString()).isEqualTo("sig");
        assertThat(json.get("noteSound").getAsString()).isEqualTo("minecraft:entity.zombie.ambient");
    }

    @Test
    void textureOnlyHeadCapturesNoIdOrName() {
        // #390: a custom head has textures but no owner id or name; the
        // payload must not invent either (nil UUID / "" count as absent).
        Skull skull = mock(Skull.class);
        ResolvableProfile profile = mock(ResolvableProfile.class);
        when(profile.uuid()).thenReturn(new UUID(0L, 0L));
        when(profile.name()).thenReturn("");
        when(profile.properties()).thenReturn(List.of(new ProfileProperty("textures", "tex", null)));
        when(skull.getProfile()).thenReturn(profile);

        JsonObject p = parse(TileData.capture(skull)).getAsJsonObject("profile");

        assertThat(p.has("id")).isFalse();
        assertThat(p.has("name")).isFalse();
        assertThat(p.getAsJsonArray("props")).hasSize(1);
        assertThat(p.getAsJsonArray("props").get(0).getAsJsonObject().has("sig")).isFalse();
    }

    @Test
    void ownerlessSkullHasNoPayload() {
        assertThat(TileData.capture(mock(Skull.class))).isNull();
    }

    @Test
    void spawnerCapturesTypeEntityAndSettings() {
        CreatureSpawner spawner = mock(CreatureSpawner.class);
        when(spawner.getSpawnedType()).thenReturn(EntityType.BLAZE);
        EntitySnapshot entity = mock(EntitySnapshot.class);
        when(entity.getAsString()).thenReturn("{id:\"minecraft:blaze\"}");
        when(spawner.getSpawnedEntity()).thenReturn(entity);
        when(spawner.getDelay()).thenReturn(20);
        when(spawner.getMinSpawnDelay()).thenReturn(111);
        when(spawner.getMaxSpawnDelay()).thenReturn(800);
        when(spawner.getSpawnCount()).thenReturn(4);
        when(spawner.getMaxNearbyEntities()).thenReturn(6);
        when(spawner.getRequiredPlayerRange()).thenReturn(16);
        when(spawner.getSpawnRange()).thenReturn(4);

        JsonObject s = parse(TileData.capture(spawner)).getAsJsonObject("spawner");

        assertThat(s.get("type").getAsString()).isEqualTo("minecraft:blaze");
        assertThat(s.get("entity").getAsString()).isEqualTo("{id:\"minecraft:blaze\"}");
        assertThat(s.get("minDelay").getAsInt()).isEqualTo(111);
        assertThat(s.get("maxDelay").getAsInt()).isEqualTo(800);
        assertThat(s.get("count").getAsInt()).isEqualTo(4);
        assertThat(s.get("maxNearby").getAsInt()).isEqualTo(6);
        assertThat(s.get("playerRange").getAsInt()).isEqualTo(16);
        assertThat(s.get("range").getAsInt()).isEqualTo(4);
        assertThat(s.get("delay").getAsInt()).isEqualTo(20);
    }

    @Test
    void lecternCapturesBookAndPage() {
        Lectern lectern = lectern(book());
        when(lectern.getPage()).thenReturn(3);

        JsonObject json = parse(TileData.capture(lectern));

        JsonObject item = json.getAsJsonArray("items").get(0).getAsJsonObject();
        assertThat(item.get("slot").getAsInt()).isZero();
        assertThat(Base64.getDecoder().decode(item.get("item").getAsString()))
                .containsExactly(1, 2, 3);
        assertThat(json.get("page").getAsInt()).isEqualTo(3);
    }

    @Test
    void emptyLecternHasNoPayload() {
        assertThat(TileData.capture(lectern(null))).isNull();
    }

    @Test
    void signCapturesColourGlowAndWaxOnlyWhenNotDefault() {
        Sign sign = mock(Sign.class);
        SignSide front = mock(SignSide.class);
        when(front.getColor()).thenReturn(DyeColor.RED);
        when(front.isGlowingText()).thenReturn(true);
        SignSide back = mock(SignSide.class);
        when(back.getColor()).thenReturn(DyeColor.BLACK);
        when(sign.getSide(Side.FRONT)).thenReturn(front);
        when(sign.getSide(Side.BACK)).thenReturn(back);
        when(sign.isWaxed()).thenReturn(true);

        JsonObject s = parse(TileData.capture(sign)).getAsJsonObject("sign");

        assertThat(s.get("waxed").getAsBoolean()).isTrue();
        assertThat(s.getAsJsonObject("front").get("color").getAsString()).isEqualTo("RED");
        assertThat(s.getAsJsonObject("front").get("glow").getAsBoolean()).isTrue();
        assertThat(s.has("back")).as("default back side is left out").isFalse();
    }

    @Test
    void plainSignHasNoPayload() {
        Sign sign = mock(Sign.class);
        SignSide side = mock(SignSide.class);
        when(side.getColor()).thenReturn(DyeColor.BLACK);
        when(sign.getSide(Side.FRONT)).thenReturn(side);
        when(sign.getSide(Side.BACK)).thenReturn(side);
        assertThat(TileData.capture(sign)).isNull();
    }

    @Test
    void campfireCapturesItemsAndCookTimes() {
        Campfire campfire = mock(Campfire.class);
        when(campfire.getSize()).thenReturn(4);
        ItemStack beef = book();
        when(campfire.getItem(2)).thenReturn(beef);
        when(campfire.getCookTime(2)).thenReturn(40);
        when(campfire.getCookTimeTotal(2)).thenReturn(600);

        JsonObject slot = parse(TileData.capture(campfire)).getAsJsonArray("campfire").get(0).getAsJsonObject();

        assertThat(slot.get("slot").getAsInt()).isEqualTo(2);
        assertThat(slot.get("time").getAsInt()).isEqualTo(40);
        assertThat(slot.get("total").getAsInt()).isEqualTo(600);
    }

    @Test
    void commandBlockCapturesCommand() {
        CommandBlock block = mock(CommandBlock.class);
        when(block.getCommand()).thenReturn("say hi");
        JsonObject c = parse(TileData.capture(block)).getAsJsonObject("command");
        assertThat(c.get("command").getAsString()).isEqualTo("say hi");
    }

    @Test
    void renamedChestCapturesNameButPlainChestHasNoPayload() {
        Chest plain = mock(Chest.class);
        assertThat(TileData.capture(plain)).isNull();

        Chest named = mock(Chest.class);
        when(named.customName()).thenReturn(Component.text("Loot"));
        assertThat(parse(TileData.capture(named)).get("name").getAsString()).contains("Loot");
    }

    @Test
    void plainBlockStateIsNotCovered() {
        BlockState state = mock(BlockState.class);
        assertThat(TileData.covers(state)).isFalse();
        assertThat(TileData.capture(state)).isNull();
        assertThat(BlockSnapshots.isDataBearing(state)).isFalse();
    }

    @Test
    void newTypesAreDataBearing() {
        assertThat(BlockSnapshots.isDataBearing(mock(Skull.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(CreatureSpawner.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(Lectern.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(Campfire.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(CommandBlock.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(org.bukkit.block.Beacon.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(org.bukkit.block.Beehive.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(org.bukkit.block.ChiseledBookshelf.class))).isTrue();
        assertThat(BlockSnapshots.isDataBearing(mock(org.bukkit.block.BrushableBlock.class))).isTrue();
    }

    @Test
    void captureThreadsTileDataIntoTheSnapshot() {
        Lectern lectern = lectern(book());
        when(lectern.getType()).thenReturn(Material.LECTERN);
        BlockData data = mock(BlockData.class);
        when(data.getAsString()).thenReturn("minecraft:lectern[facing=north,has_book=true,powered=false]");
        when(lectern.getBlockData()).thenReturn(data);

        BlockSnapshots.RawCapture raw = BlockSnapshots.captureRaw(lectern);
        BlockSnapshot snapshot = BlockSnapshots.finishCapture(raw);

        assertThat(raw.tileData()).isNotNull();
        assertThat(snapshot.tileData()).isEqualTo(raw.tileData());
        assertThat(snapshot.simple()).as("payload forces the tile-entity rollback path").isFalse();
    }

    @Test
    void legacyConstructorsStillCompileAndCarryNoPayload() {
        BlockSnapshot seven = new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null);
        BlockSnapshot eight = new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null, List.of());
        BlockSnapshot nine = new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null, List.of(), true);
        BlockSnapshots.RawCapture raw = new BlockSnapshots.RawCapture(Material.STONE, null, null,
                List.of(), List.of(), List.of(), null, List.of());
        assertThat(List.of(seven, eight, nine)).allSatisfy(s -> {
            assertThat(s.tileData()).isNull();
            assertThat(s.simple()).isTrue();
        });
        assertThat(seven).isEqualTo(eight).isEqualTo(nine);
        assertThat(raw.tileData()).isNull();
    }

    private static Lectern lectern(ItemStack book) {
        Lectern lectern = mock(Lectern.class);
        Inventory inventory = mock(Inventory.class);
        when(inventory.getContents()).thenReturn(new ItemStack[]{book});
        when(lectern.isSnapshot()).thenReturn(true);
        when(lectern.getSnapshotInventory()).thenReturn(inventory);
        return lectern;
    }

    private static ItemStack book() {
        ItemStack book = mock(ItemStack.class);
        when(book.getType()).thenReturn(Material.WRITTEN_BOOK);
        when(book.serializeAsBytes()).thenReturn(new byte[]{1, 2, 3});
        return book;
    }

    private static JsonObject parse(String json) {
        assertThat(json).isNotNull();
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
