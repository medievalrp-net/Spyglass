package net.medievalrp.spyglass.plugin.rollback;

import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.block.TileStateInventoryHolder;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.medievalrp.spyglass.api.capture.ItemSerialization;
import net.medievalrp.spyglass.api.capture.TileData;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Nameable;
import org.bukkit.Registry;
import org.bukkit.block.Beacon;
import org.bukkit.block.Beehive;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrushableBlock;
import org.bukkit.block.Campfire;
import org.bukkit.block.ChiseledBookshelf;
import org.bukkit.block.CommandBlock;
import org.bukkit.block.Container;
import org.bukkit.block.Crafter;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Jukebox;
import org.bukkit.block.Lectern;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Writes a {@link TileData} payload back onto a {@link BlockState} during
 * rollback, before the engine's {@code state.update()}. The inverse of
 * {@link TileData#capture}: each section is applied independently and a
 * section that no longer parses on this server (removed effect, renamed
 * entity, malformed JSON) is skipped rather than failing the block. Unknown
 * keys are ignored so newer payloads still apply their known parts.
 */
@ApiStatus.Internal
public final class TileDataApplier {

    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    /** Profile builder factory; a seam so tests can run without a server. */
    static java.util.function.Supplier<ResolvableProfile.Builder> profileBuilder =
            ResolvableProfile::resolvableProfile;

    private TileDataApplier() {
    }

    /** Parse a payload; {@code null} for a null, blank or malformed one. */
    static @Nullable JsonObject parse(@Nullable String tileData) {
        if (tileData == null || tileData.isBlank()) {
            return null;
        }
        try {
            JsonElement element = JsonParser.parseString(tileData);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /** Apply {@code tileData} onto {@code state}. Does not call {@code update()}. */
    public static void apply(BlockState state, @Nullable String tileData) {
        JsonObject json = parse(tileData);
        if (json == null) {
            return;
        }
        section(() -> customName(state, json));
        section(() -> loot(state, json));
        section(() -> inventory(state, json));
        section(() -> skull(state, json));
        section(() -> spawner(state, json));
        section(() -> sign(state, json));
        section(() -> campfire(state, json));
        section(() -> beacon(state, json));
        section(() -> command(state, json));
        section(() -> hive(state, json));
        section(() -> brush(state, json));
        section(() -> crafter(state, json));
    }

    private static void section(Runnable writer) {
        try {
            writer.run();
        } catch (RuntimeException | LinkageError ignored) {
            // One unrestorable section never blocks the rest of the block.
        }
    }

    private static void customName(BlockState state, JsonObject json) {
        String name = string(json, "name");
        if (name == null) {
            return;
        }
        if (state instanceof Nameable nameable) {
            nameable.customName(GSON.deserialize(name));
        } else if (state instanceof Skull skull) {
            skull.customName(GSON.deserialize(name));
        }
    }

    private static void loot(BlockState state, JsonObject json) {
        JsonObject loot = object(json, "loot");
        if (loot == null || !(state instanceof Lootable lootable)) {
            return;
        }
        NamespacedKey key = key(string(loot, "table"));
        LootTable table = key == null ? null : Bukkit.getLootTable(key);
        if (table != null) {
            lootable.setLootTable(table, loot.has("seed") ? loot.get("seed").getAsLong() : 0L);
        }
    }

    private static void inventory(BlockState state, JsonObject json) {
        if (!(state instanceof TileStateInventoryHolder holder)
                || state instanceof Container || state instanceof Jukebox) {
            return;
        }
        JsonArray items = array(json, "items");
        Inventory inventory = holder.isSnapshot() ? holder.getSnapshotInventory() : holder.getInventory();
        inventory.clear();
        if (items != null) {
            for (JsonElement element : items) {
                JsonObject entry = element.getAsJsonObject();
                int slot = entry.get("slot").getAsInt();
                if (slot >= 0 && slot < inventory.getSize()) {
                    inventory.setItem(slot, ItemSerialization.decode(string(entry, "item")));
                }
            }
        }
        if (state instanceof Lectern lectern && json.has("page")) {
            lectern.setPage(json.get("page").getAsInt());
        }
        if (state instanceof ChiseledBookshelf shelf && json.has("lastSlot")) {
            shelf.setLastInteractedSlot(json.get("lastSlot").getAsInt());
        }
    }

    private static void skull(BlockState state, JsonObject json) {
        if (!(state instanceof Skull skull)) {
            return;
        }
        JsonObject profileJson = object(json, "profile");
        if (profileJson != null) {
            section(() -> profile(skull, profileJson));
        }
        NamespacedKey sound = key(string(json, "noteSound"));
        if (sound != null) {
            skull.setNoteBlockSound(sound);
        }
    }

    // Rebuilds the head's profile component with exactly the parts the
    // original had (#390). Bukkit.createProfile + setPlayerProfile went
    // through a full game profile, which always carries an id and a name, so
    // a texture-only head came back with the nil UUID and an empty name and
    // no longer matched (or stacked with) unrestored copies. A
    // ResolvableProfile takes uuid, name and properties independently. The
    // nil UUID and an empty name, which older payloads re-captured from such
    // a restored head can hold, are treated as absent.
    private static void profile(Skull skull, JsonObject profileJson) {
        String id = string(profileJson, "id");
        String name = string(profileJson, "name");
        UUID uuid = id == null ? null : UUID.fromString(id);
        if (uuid != null && uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() == 0L) {
            uuid = null;
        }
        if (name != null && name.isEmpty()) {
            name = null;
        }
        JsonArray props = array(profileJson, "props");
        List<ProfileProperty> properties = new ArrayList<>(props == null ? 0 : props.size());
        if (props != null) {
            for (JsonElement element : props) {
                JsonObject prop = element.getAsJsonObject();
                properties.add(new ProfileProperty(string(prop, "name"),
                        string(prop, "value"), string(prop, "sig")));
            }
        }
        if (uuid == null && name == null && properties.isEmpty()) {
            return;
        }
        ResolvableProfile.Builder builder = profileBuilder.get();
        if (uuid != null) {
            builder.uuid(uuid);
        }
        if (name != null) {
            builder.name(name);
        }
        if (!properties.isEmpty()) {
            builder.addProperties(properties);
        }
        skull.setProfile(builder.build());
    }

    private static void spawner(BlockState state, JsonObject json) {
        JsonObject spawnerJson = object(json, "spawner");
        if (spawnerJson == null || !(state instanceof CreatureSpawner spawner)) {
            return;
        }
        boolean entitySet = false;
        String entity = string(spawnerJson, "entity");
        if (entity != null) {
            try {
                spawner.setSpawnedEntity(Bukkit.getEntityFactory().createEntitySnapshot(entity));
                entitySet = true;
            } catch (RuntimeException | LinkageError unparseable) {
                // Snapshot string from another version: fall back to the type.
            }
        }
        if (!entitySet) {
            section(() -> {
                NamespacedKey typeKey = key(string(spawnerJson, "type"));
                EntityType type = typeKey == null ? null : Registry.ENTITY_TYPE.get(typeKey);
                if (type != null) {
                    spawner.setSpawnedType(type);
                }
            });
        }
        // Order the delay writes so min <= max holds after each one; Bukkit
        // rejects a min above the current max (and vice versa).
        if (spawnerJson.has("minDelay") && spawnerJson.has("maxDelay")) {
            int min = spawnerJson.get("minDelay").getAsInt();
            int max = spawnerJson.get("maxDelay").getAsInt();
            if (min <= spawner.getMaxSpawnDelay()) {
                spawner.setMinSpawnDelay(min);
                spawner.setMaxSpawnDelay(max);
            } else {
                spawner.setMaxSpawnDelay(max);
                spawner.setMinSpawnDelay(min);
            }
        }
        if (spawnerJson.has("delay")) {
            spawner.setDelay(spawnerJson.get("delay").getAsInt());
        }
        if (spawnerJson.has("count")) {
            spawner.setSpawnCount(spawnerJson.get("count").getAsInt());
        }
        if (spawnerJson.has("maxNearby")) {
            spawner.setMaxNearbyEntities(spawnerJson.get("maxNearby").getAsInt());
        }
        if (spawnerJson.has("playerRange")) {
            spawner.setRequiredPlayerRange(spawnerJson.get("playerRange").getAsInt());
        }
        if (spawnerJson.has("range")) {
            spawner.setSpawnRange(spawnerJson.get("range").getAsInt());
        }
    }

    private static void sign(BlockState state, JsonObject json) {
        if (!(state instanceof Sign sign)) {
            return;
        }
        // A sign always resets to its recorded style: absent keys mean the
        // defaults (black, not glowing, not waxed), so a rollback over a
        // dyed sign put back an undyed one.
        JsonObject signJson = object(json, "sign");
        signSide(sign.getSide(Side.FRONT), signJson == null ? null : object(signJson, "front"));
        signSide(sign.getSide(Side.BACK), signJson == null ? null : object(signJson, "back"));
        sign.setWaxed(signJson != null && signJson.has("waxed") && signJson.get("waxed").getAsBoolean());
    }

    private static void signSide(SignSide side, @Nullable JsonObject json) {
        if (side == null) {
            return;
        }
        DyeColor color = DyeColor.BLACK;
        String colorName = json == null ? null : string(json, "color");
        if (colorName != null) {
            try {
                color = DyeColor.valueOf(colorName);
            } catch (IllegalArgumentException unknown) {
                // Keep black.
            }
        }
        side.setColor(color);
        side.setGlowingText(json != null && json.has("glow") && json.get("glow").getAsBoolean());
    }

    private static void campfire(BlockState state, JsonObject json) {
        JsonArray slots = array(json, "campfire");
        if (slots == null || !(state instanceof Campfire campfire)) {
            return;
        }
        for (JsonElement element : slots) {
            JsonObject entry = element.getAsJsonObject();
            int slot = entry.get("slot").getAsInt();
            if (slot < 0 || slot >= campfire.getSize()) {
                continue;
            }
            ItemStack item = ItemSerialization.decode(string(entry, "item"));
            if (item == null) {
                continue;
            }
            campfire.setItem(slot, item);
            if (entry.has("total")) {
                campfire.setCookTimeTotal(slot, entry.get("total").getAsInt());
            }
            if (entry.has("time")) {
                campfire.setCookTime(slot, entry.get("time").getAsInt());
            }
        }
    }

    private static void beacon(BlockState state, JsonObject json) {
        JsonObject beaconJson = object(json, "beacon");
        if (beaconJson == null || !(state instanceof Beacon beacon)) {
            return;
        }
        PotionEffectType primary = effect(string(beaconJson, "primary"));
        if (primary != null) {
            beacon.setPrimaryEffect(primary);
        }
        PotionEffectType secondary = effect(string(beaconJson, "secondary"));
        if (secondary != null) {
            beacon.setSecondaryEffect(secondary);
        }
    }

    private static @Nullable PotionEffectType effect(@Nullable String key) {
        NamespacedKey parsed = key(key);
        return parsed == null ? null : Registry.EFFECT.get(parsed);
    }

    private static void command(BlockState state, JsonObject json) {
        JsonObject commandJson = object(json, "command");
        if (commandJson == null || !(state instanceof CommandBlock commandBlock)) {
            return;
        }
        String command = string(commandJson, "command");
        if (command != null) {
            commandBlock.setCommand(command);
        }
        String name = string(commandJson, "name");
        if (name != null) {
            commandBlock.name(GSON.deserialize(name));
        }
    }

    private static void hive(BlockState state, JsonObject json) {
        JsonObject hiveJson = object(json, "hive");
        if (hiveJson == null || !(state instanceof Beehive hive)) {
            return;
        }
        JsonArray flower = array(hiveJson, "flower");
        if (flower != null && flower.size() == 3) {
            hive.setFlower(new Location(state.getWorld(),
                    flower.get(0).getAsInt(), flower.get(1).getAsInt(), flower.get(2).getAsInt()));
        }
    }

    private static void brush(BlockState state, JsonObject json) {
        JsonObject brushJson = object(json, "brush");
        if (brushJson == null || !(state instanceof BrushableBlock brushable)) {
            return;
        }
        ItemStack item = ItemSerialization.decode(string(brushJson, "item"));
        if (item != null) {
            brushable.setItem(item);
        }
    }

    private static void crafter(BlockState state, JsonObject json) {
        JsonObject crafterJson = object(json, "crafter");
        if (crafterJson == null || !(state instanceof Crafter crafter)) {
            return;
        }
        JsonArray disabled = array(crafterJson, "disabled");
        if (disabled == null) {
            return;
        }
        for (JsonElement element : disabled) {
            int slot = element.getAsInt();
            if (slot >= 0 && slot < 9) {
                crafter.setSlotDisabled(slot, true);
            }
        }
    }

    // ---- JSON helpers ------------------------------------------------------

    static @Nullable String string(JsonObject json, String key) {
        JsonElement element = json.get(key);
        return element == null || !element.isJsonPrimitive() ? null : element.getAsString();
    }

    static @Nullable JsonObject object(JsonObject json, String key) {
        JsonElement element = json.get(key);
        return element == null || !element.isJsonObject() ? null : element.getAsJsonObject();
    }

    static @Nullable JsonArray array(JsonObject json, String key) {
        JsonElement element = json.get(key);
        return element == null || !element.isJsonArray() ? null : element.getAsJsonArray();
    }

    private static @Nullable NamespacedKey key(@Nullable String value) {
        return value == null ? null : NamespacedKey.fromString(value);
    }
}
