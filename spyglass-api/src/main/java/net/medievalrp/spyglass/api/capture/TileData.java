package net.medievalrp.spyglass.api.capture;

import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.papermc.paper.block.TileStateInventoryHolder;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Nameable;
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
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;
import org.bukkit.potion.PotionEffect;
import org.jetbrains.annotations.Nullable;

/**
 * Builds the generic block-entity payload carried in
 * {@link net.medievalrp.spyglass.api.event.BlockSnapshot#tileData()}.
 *
 * <p>The payload is a compact JSON object. Every value in it comes from the
 * Bukkit / Paper API (enum names, namespaced keys, Adventure JSON text,
 * {@link ItemStack#serializeAsBytes()} blobs), never from raw block-entity
 * NBT. That keeps it stable across the supported Minecraft targets: NBT
 * layouts are renamed between versions without notice (spawner
 * {@code SpawnData}, profile and text components all moved in recent
 * releases), while the API values are kept compatible by Paper, and the item
 * blobs carry their own data version so Paper upgrades them on read. Readers
 * must ignore keys they don't know, so new block-entity types extend the
 * object without a storage change.
 *
 * <p>Schema version 1 ({@code "v": 1}); every key except {@code v} is
 * optional and present only when it differs from a fresh block's default:
 * <ul>
 *   <li>{@code name} - custom name, Adventure JSON ({@link Nameable} block
 *       entities: containers, banners, beacons, ...; player heads).</li>
 *   <li>{@code loot} - {@code {"table": key, "seed": long}}, a pending loot
 *       table ({@link Lootable}).</li>
 *   <li>{@code items} - {@code [{"slot": n, "item": base64}]}, the inventory
 *       of a block-inventory holder that is not a {@link Container} or
 *       jukebox: lectern book, chiseled bookshelf, decorated pot, shelf.</li>
 *   <li>{@code page} - lectern page. {@code lastSlot} - chiseled bookshelf
 *       last interacted slot.</li>
 *   <li>{@code profile} - player-head profile:
 *       {@code {"id", "name", "props": [{"name", "value", "sig"}]}}.
 *       {@code noteSound} - player-head note-block sound key.</li>
 *   <li>{@code spawner} - {@code {"type", "entity", "delay", "minDelay",
 *       "maxDelay", "count", "maxNearby", "playerRange", "range"}};
 *       {@code entity} is the spawned-entity snapshot string, used when it
 *       still parses, else {@code type} is applied.</li>
 *   <li>{@code sign} - {@code {"waxed": bool, "front": {"color", "glow"},
 *       "back": {...}}}. Line text stays in the typed sign fields.</li>
 *   <li>{@code campfire} - {@code [{"slot", "item", "time", "total"}]}.</li>
 *   <li>{@code beacon} - {@code {"primary": key, "secondary": key}}.</li>
 *   <li>{@code command} - {@code {"command": text, "name": json}}.</li>
 *   <li>{@code hive} - {@code {"flower": [x, y, z]}} (the bees themselves
 *       are entities and are not captured).</li>
 *   <li>{@code brush} - {@code {"item": base64}}, suspicious sand/gravel.</li>
 *   <li>{@code crafter} - {@code {"disabled": [slot, ...]}}.</li>
 * </ul>
 *
 * <p>Reads live block state; call it where {@link BlockSnapshots#captureRaw}
 * is called (main thread).
 */
public final class TileData {

    /** Schema version written into every payload's {@code v} key. */
    public static final int VERSION = 1;

    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    private TileData() {
    }

    /**
     * Whether {@link #capture} may produce a payload for this state. Part of
     * {@link BlockSnapshots#isDataBearing}.
     */
    public static boolean covers(BlockState state) {
        if (!(state instanceof TileState)) {
            return false;
        }
        return state instanceof Nameable
                || state instanceof Lootable
                || state instanceof TileStateInventoryHolder
                || state instanceof Skull
                || state instanceof CreatureSpawner
                || state instanceof Sign
                || state instanceof Campfire
                || state instanceof Beacon
                || state instanceof CommandBlock
                || state instanceof Beehive
                || state instanceof BrushableBlock;
    }

    /**
     * The generic block-entity payload for {@code state}, or {@code null}
     * when it carries nothing beyond what the typed snapshot fields hold.
     * Never throws: a section whose read fails is left out.
     */
    public static @Nullable String capture(BlockState state) {
        if (!covers(state)) {
            return null;
        }
        JsonObject out = new JsonObject();
        section(out, () -> customName(state, out));
        section(out, () -> loot(state, out));
        section(out, () -> inventory(state, out));
        section(out, () -> skull(state, out));
        section(out, () -> spawner(state, out));
        section(out, () -> sign(state, out));
        section(out, () -> campfire(state, out));
        section(out, () -> beacon(state, out));
        section(out, () -> command(state, out));
        section(out, () -> hive(state, out));
        section(out, () -> brush(state, out));
        section(out, () -> crafter(state, out));
        if (out.isEmpty()) {
            return null;
        }
        JsonObject versioned = new JsonObject();
        versioned.addProperty("v", VERSION);
        for (var entry : out.entrySet()) {
            versioned.add(entry.getKey(), entry.getValue());
        }
        return versioned.toString();
    }

    private static void section(JsonObject out, Runnable reader) {
        try {
            reader.run();
        } catch (RuntimeException | LinkageError ignored) {
            // A missing API on this server or a half-loaded block entity
            // costs that one section, never the whole snapshot.
        }
    }

    private static void customName(BlockState state, JsonObject out) {
        Component name = null;
        if (state instanceof Nameable nameable) {
            name = nameable.customName();
        } else if (state instanceof Skull skull) {
            name = skull.customName();
        }
        if (name != null) {
            out.addProperty("name", GSON.serialize(name));
        }
    }

    private static void loot(BlockState state, JsonObject out) {
        if (state instanceof Lootable lootable) {
            LootTable table = lootable.getLootTable();
            if (table != null && table.getKey() != null) {
                JsonObject loot = new JsonObject();
                loot.addProperty("table", table.getKey().toString());
                loot.addProperty("seed", lootable.getSeed());
                out.add("loot", loot);
            }
        }
    }

    private static void inventory(BlockState state, JsonObject out) {
        // Containers ride the typed containerItems field and jukeboxes the
        // jukeboxRecord field; everything else that holds items lands here.
        if (!(state instanceof TileStateInventoryHolder holder)
                || state instanceof Container || state instanceof Jukebox) {
            return;
        }
        Inventory inventory = holder.isSnapshot() ? holder.getSnapshotInventory() : holder.getInventory();
        JsonArray items = itemsArray(inventory.getContents());
        if (!items.isEmpty()) {
            out.add("items", items);
        }
        if (state instanceof Lectern lectern && !items.isEmpty() && lectern.getPage() != 0) {
            out.addProperty("page", lectern.getPage());
        }
        if (state instanceof ChiseledBookshelf shelf && shelf.getLastInteractedSlot() >= 0) {
            out.addProperty("lastSlot", shelf.getLastInteractedSlot());
        }
    }

    private static void skull(BlockState state, JsonObject out) {
        if (!(state instanceof Skull skull)) {
            return;
        }
        // The profile component as stored on the head (#390): uuid and name
        // are null when the head has none. getPlayerProfile() goes through a
        // full game profile, which can fill in a nil id / empty name; those
        // are dropped too, so absent stays absent in the payload.
        ResolvableProfile profile = skull.getProfile();
        UUID id = profile == null ? null : profile.uuid();
        if (id != null && id.getMostSignificantBits() == 0L && id.getLeastSignificantBits() == 0L) {
            id = null;
        }
        String name = profile == null ? null : profile.name();
        if (name != null && name.isEmpty()) {
            name = null;
        }
        java.util.Collection<ProfileProperty> properties =
                profile == null || profile.properties() == null ? List.of() : profile.properties();
        if (id != null || name != null || !properties.isEmpty()) {
            JsonObject json = new JsonObject();
            if (id != null) {
                json.addProperty("id", id.toString());
            }
            if (name != null) {
                json.addProperty("name", name);
            }
            JsonArray props = new JsonArray();
            for (ProfileProperty property : properties) {
                JsonObject prop = new JsonObject();
                prop.addProperty("name", property.getName());
                prop.addProperty("value", property.getValue());
                if (property.getSignature() != null) {
                    prop.addProperty("sig", property.getSignature());
                }
                props.add(prop);
            }
            if (!props.isEmpty()) {
                json.add("props", props);
            }
            out.add("profile", json);
        }
        NamespacedKey sound = skull.getNoteBlockSound();
        if (sound != null) {
            out.addProperty("noteSound", sound.toString());
        }
    }

    private static void spawner(BlockState state, JsonObject out) {
        if (!(state instanceof CreatureSpawner spawner)) {
            return;
        }
        JsonObject json = new JsonObject();
        EntityType type = spawner.getSpawnedType();
        if (type != null && type.getKey() != null) {
            json.addProperty("type", type.getKey().toString());
        }
        try {
            EntitySnapshot entity = spawner.getSpawnedEntity();
            if (entity != null) {
                json.addProperty("entity", entity.getAsString());
            }
        } catch (RuntimeException ignored) {
            // The type alone still restores the spawned mob.
        }
        json.addProperty("delay", spawner.getDelay());
        json.addProperty("minDelay", spawner.getMinSpawnDelay());
        json.addProperty("maxDelay", spawner.getMaxSpawnDelay());
        json.addProperty("count", spawner.getSpawnCount());
        json.addProperty("maxNearby", spawner.getMaxNearbyEntities());
        json.addProperty("playerRange", spawner.getRequiredPlayerRange());
        json.addProperty("range", spawner.getSpawnRange());
        out.add("spawner", json);
    }

    private static void sign(BlockState state, JsonObject out) {
        if (!(state instanceof Sign sign)) {
            return;
        }
        JsonObject json = new JsonObject();
        if (sign.isWaxed()) {
            json.addProperty("waxed", true);
        }
        signSide(sign.getSide(Side.FRONT), "front", json);
        signSide(sign.getSide(Side.BACK), "back", json);
        if (!json.isEmpty()) {
            out.add("sign", json);
        }
    }

    private static void signSide(SignSide side, String key, JsonObject sign) {
        if (side == null) {
            return;
        }
        JsonObject json = new JsonObject();
        DyeColor color = side.getColor();
        if (color != null && color != DyeColor.BLACK) {
            json.addProperty("color", color.name());
        }
        if (side.isGlowingText()) {
            json.addProperty("glow", true);
        }
        if (!json.isEmpty()) {
            sign.add(key, json);
        }
    }

    private static void campfire(BlockState state, JsonObject out) {
        if (!(state instanceof Campfire campfire)) {
            return;
        }
        JsonArray slots = new JsonArray();
        for (int slot = 0; slot < campfire.getSize(); slot++) {
            String item = encode(campfire.getItem(slot));
            if (item == null) {
                continue;
            }
            JsonObject json = new JsonObject();
            json.addProperty("slot", slot);
            json.addProperty("item", item);
            json.addProperty("time", campfire.getCookTime(slot));
            json.addProperty("total", campfire.getCookTimeTotal(slot));
            slots.add(json);
        }
        if (!slots.isEmpty()) {
            out.add("campfire", slots);
        }
    }

    private static void beacon(BlockState state, JsonObject out) {
        if (!(state instanceof Beacon beacon)) {
            return;
        }
        JsonObject json = new JsonObject();
        effect(beacon.getPrimaryEffect(), "primary", json);
        effect(beacon.getSecondaryEffect(), "secondary", json);
        if (!json.isEmpty()) {
            out.add("beacon", json);
        }
    }

    private static void effect(PotionEffect effect, String key, JsonObject json) {
        if (effect != null && effect.getType() != null) {
            json.addProperty(key, effect.getType().getKey().toString());
        }
    }

    private static void command(BlockState state, JsonObject out) {
        if (!(state instanceof CommandBlock commandBlock)) {
            return;
        }
        JsonObject json = new JsonObject();
        String command = commandBlock.getCommand();
        if (command != null && !command.isEmpty()) {
            json.addProperty("command", command);
        }
        Component name = commandBlock.name();
        if (name != null) {
            json.addProperty("name", GSON.serialize(name));
        }
        if (json.has("command")) {
            out.add("command", json);
        }
    }

    private static void hive(BlockState state, JsonObject out) {
        if (!(state instanceof Beehive hive)) {
            return;
        }
        Location flower = hive.getFlower();
        if (flower != null) {
            JsonArray pos = new JsonArray();
            pos.add(flower.getBlockX());
            pos.add(flower.getBlockY());
            pos.add(flower.getBlockZ());
            JsonObject json = new JsonObject();
            json.add("flower", pos);
            out.add("hive", json);
        }
    }

    private static void brush(BlockState state, JsonObject out) {
        if (!(state instanceof BrushableBlock brushable)) {
            return;
        }
        String item = encode(brushable.getItem());
        if (item != null) {
            JsonObject json = new JsonObject();
            json.addProperty("item", item);
            out.add("brush", json);
        }
    }

    private static void crafter(BlockState state, JsonObject out) {
        if (!(state instanceof Crafter crafter)) {
            return;
        }
        JsonArray disabled = new JsonArray();
        for (int slot = 0; slot < 9; slot++) {
            if (crafter.isSlotDisabled(slot)) {
                disabled.add(slot);
            }
        }
        if (!disabled.isEmpty()) {
            JsonObject json = new JsonObject();
            json.add("disabled", disabled);
            out.add("crafter", json);
        }
    }

    private static JsonArray itemsArray(ItemStack[] contents) {
        JsonArray items = new JsonArray();
        if (contents == null) {
            return items;
        }
        for (int slot = 0; slot < contents.length; slot++) {
            String item = encode(contents[slot]);
            if (item == null) {
                continue;
            }
            JsonObject json = new JsonObject();
            json.addProperty("slot", slot);
            json.addProperty("item", item);
            items.add(json);
        }
        return items;
    }

    private static @Nullable String encode(@Nullable ItemStack stack) {
        if (stack == null) {
            return null;
        }
        // Compare to the air constants rather than Material#isAir, which
        // resolves through the server's block registry.
        Material type = stack.getType();
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR
                || type == Material.VOID_AIR) {
            return null;
        }
        return ItemSerialization.encode(stack);
    }
}
