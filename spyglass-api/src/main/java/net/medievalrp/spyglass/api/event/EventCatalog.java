package net.medievalrp.spyglass.api.event;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.medievalrp.spyglass.api.rollback.Rollbackable;

/**
 * Single source of truth for event-name -> record-type mapping. The plugin's
 * storage layer uses this to decide which Mongo collection/codec to decode a
 * query result with; the plugin's command layer uses the key set as the
 * authoritative list of event names known to the build.
 *
 * <p>Adding a new event name means: (1) declare it here, (2) register an
 * extractor that emits the matching record type, (3) add a default setting
 * in the plugin's {@code config.conf}. Mirroring two of those three is
 * unavoidable — the config knob, and the extractor that knows which Bukkit
 * event to hook. The name -> record type map no longer needs a third copy
 * inside the storage layer.
 */
public final class EventCatalog {

    /**
     * Runtime-registered custom event names → display verb (past tense). All
     * custom events map to {@link CustomRecord}. Populated by {@link
     * net.medievalrp.spyglass.api.SpyglassApi#registerEvent} at integrator
     * startup; consulted by the storage layer's {@link #recordClassOf} on
     * every read, so it must be thread-safe.
     */
    private static final Map<String, String> CUSTOM = new java.util.concurrent.ConcurrentHashMap<>();

    private static final Map<String, Class<? extends EventRecord>> TYPES;

    static {
        Map<String, Class<? extends EventRecord>> m = new LinkedHashMap<>();
        m.put("break", BlockBreakRecord.class);
        m.put("place", BlockPlaceRecord.class);
        m.put("say", ChatRecord.class);
        m.put("command", CommandRecord.class);
        m.put("join", JoinRecord.class);
        m.put("quit", QuitRecord.class);
        m.put("deposit", ContainerDepositRecord.class);
        m.put("withdraw", ContainerWithdrawRecord.class);
        m.put("open", ContainerInteractRecord.class);
        m.put("close", ContainerInteractRecord.class);
        m.put("shulker-open", ContainerInteractRecord.class);
        m.put("shulker-close", ContainerInteractRecord.class);
        m.put("use", BlockUseRecord.class);
        m.put("useSign", BlockUseRecord.class);
        m.put("decay", BlockBreakRecord.class);
        m.put("form", BlockPlaceRecord.class);
        m.put("grow", BlockPlaceRecord.class);
        m.put("ignite", BlockPlaceRecord.class);
        m.put("drop", ItemDropRecord.class);
        m.put("pickup", ItemPickupRecord.class);
        m.put("clone", ItemPickupRecord.class);
        // Automated container-to-container movement by a hopper / dropper /
        // dispenser (InventoryMoveItemEvent). Slot-accurate since #354: the
        // source loses items (transfer-withdraw) and the destination gains
        // them (transfer-deposit), each carrying the slot's exact (before,
        // after) state pair so a container snapshot can replay hopper traffic
        // instead of flagging it uncertain. Reuses the container record
        // shapes - no codec/schema change - but is deliberately NOT
        // rollbackable (NON_ROLLBACKABLE below): an area rollback must not
        // try to reverse thousands of hopper ticks (#226).
        m.put("transfer-uncertain", CustomRecord.class);
        m.put("transfer-withdraw", ContainerWithdrawRecord.class);
        m.put("transfer-deposit", ContainerDepositRecord.class);
        // The pre-#354 lean transfer shapes: coalesced, no slot state. No
        // longer emitted, kept so historical rows still decode; a container
        // snapshot cannot replay them and flags the window uncertain instead.
        m.put("transfer-out", ItemDropRecord.class);
        m.put("transfer-in", ItemPickupRecord.class);
        // Bucket-placed / bucket-picked-up fluid (#228). A poured water/lava/
        // powder-snow source fires no BlockPlaceEvent, so without these it is
        // invisible and unrollbackable. They reuse the block place/break record
        // shapes - already rollbackable and persisted by every backend, no
        // codec/schema change - so bucket-empty rolls back like a place (removes
        // the fluid) and bucket-fill like a break (restores it).
        m.put("bucket-empty", BlockPlaceRecord.class);
        m.put("bucket-fill", BlockBreakRecord.class);
        m.put("teleport", TeleportRecord.class);
        m.put("death", EntityDeathRecord.class);
        // Killer-perspective mirror of a death. Reuses EntityHitRecord
        // (source = killer, victimType/victimId = victim) so both storage
        // backends already persist it — no codec/schema change. "kill" is a
        // player killer; "mob-kill" is a mob killer, split so a:kill stays
        // PvP/player-vs-mob and a:mob-kill is independently toggleable.
        m.put("kill", EntityHitRecord.class);
        m.put("mob-kill", EntityHitRecord.class);
        m.put("hit", EntityHitRecord.class);
        m.put("shot", EntityHitRecord.class);
        m.put("mount", EntityMountRecord.class);
        m.put("dismount", EntityMountRecord.class);
        m.put("named", EntityNameRecord.class);
        m.put("cushion-place", EntityLifecycleRecord.class);
        m.put("cushion-break", EntityLifecycleRecord.class);
        // Paintings and (glow) item frames (#379); same record shape as the
        // cushion pair, so every backend already persists the snapshot.
        m.put("hanging-place", EntityLifecycleRecord.class);
        m.put("hanging-break", EntityLifecycleRecord.class);
        // Armor stands broken by anything but a player, and destroyed
        // minecarts and boats (#399); the same shape again, so they restore
        // from their snapshot on every backend with no codec change.
        m.put("armor-stand-break", EntityLifecycleRecord.class);
        m.put("vehicle-break", EntityLifecycleRecord.class);
        m.put("sulfur-ignite", CustomRecord.class);
        m.put("sulfur-content", CustomRecord.class);
        m.put("sulfur-growth", CustomRecord.class);
        m.put("sulfur-bucket", CustomRecord.class);
        m.put("age-lock", CustomRecord.class);
        m.put("straw-bed-consume", BlockBreakRecord.class);
        m.put("entity-deposit", ContainerDepositRecord.class);
        m.put("entity-withdraw", ContainerWithdrawRecord.class);
        // Emitted when an operator takes an item out of a rollback-salvage
        // snapshot via /sg inventory (#76). Reuses the withdraw record shape,
        // so both storage backends already persist it.
        m.put("salvage-withdraw", ContainerWithdrawRecord.class);
        // Emitted when an operator takes an item out of a /sg snapshot view
        // (a past-instant player inventory or container, #341). Reuses the
        // pickup record shape - already persisted by every backend - with
        // its extensions channel naming the snapshot subject and as-of time.
        m.put("snapshot-take", ItemPickupRecord.class);
        m.put("bookshelf-insert", ContainerDepositRecord.class);
        m.put("bookshelf-remove", ContainerWithdrawRecord.class);
        m.put("pot-insert", ContainerDepositRecord.class);
        m.put("pot-remove", ContainerWithdrawRecord.class);
        m.put("shulker-deposit", ContainerDepositRecord.class);
        m.put("shulker-withdraw", ContainerWithdrawRecord.class);
        m.put("bundle-insert", ContainerDepositRecord.class);
        m.put("bundle-extract", ContainerWithdrawRecord.class);
        m.put("brush", BlockBreakRecord.class);
        m.put("sculk", BlockUseRecord.class);
        m.put("crafter", ContainerWithdrawRecord.class);
        m.put("vault", BlockBreakRecord.class);
        // Synthesized rollback-source records — emitted by RollbackEngine
        // every time it successfully restores a block, so the wand on a
        // rolled-back block reads "ROLLBACK placed STONE" / "ROLLBACK
        // broke STONE". Lightweight: just context + target material, no
        // BlockSnapshot blobs (those would dump megabytes into the
        // recorder queue on big rollbacks).
        m.put("rolled-place", BlockUseRecord.class);
        m.put("rolled-break", BlockUseRecord.class);
        // Synthesized-only (#265): the rolled audit of a reverted container
        // transaction. Never persisted or emitted by a listener.
        m.put("rolled-deposit", BlockUseRecord.class);
        m.put("rolled-withdraw", BlockUseRecord.class);
        // One per completed rollback/restore/undo operation: the durable
        // identity the per-block rolled-* entries are synthesized from
        // at search time (#22).
        m.put("rollback-op", RollbackOpRecord.class);
        // A player rewriting a sign (#378): before/after snapshots carry the
        // text of both sides, so rollback restores the old text.
        m.put("sign-edit", BlockPlaceRecord.class);
        // A block destroyed by flowing water or lava (#380).
        m.put("flow", BlockBreakRecord.class);
        // A cell whose block a piston moved or destroyed, coalesced so a
        // clock nets to nothing (#384); piston-flood marks a chunk where the
        // per-minute cap stopped piston logging.
        m.put("piston", BlockPlaceRecord.class);
        m.put("piston-flood", CustomRecord.class);
        TYPES = Map.copyOf(m);
    }

    /**
     * Event names whose record class is technically rollbackable but which a
     * rollback must never replay: automated hopper/dropper flow, where
     * reversing thousands of per-tick moves inside an area rollback is
     * exactly what #226 ruled out. Also {@code salvage-withdraw}: an audit of
     * an operator taking an item out of a rollback-salvage snapshot, located
     * at the original container. The item never left that world container,
     * so replaying the withdraw would put a copy into whatever container now
     * stands there (#395). Consulted by {@link #isRollbackable}, which every
     * store's rollback filter is built from.
     */
    private static final Set<String> NON_ROLLBACKABLE =
            Set.of("transfer-withdraw", "transfer-deposit", "salvage-withdraw");

    private EventCatalog() {
    }

    /**
     * Whether records under this event name participate in rollback/restore:
     * the record class implements {@link Rollbackable} and the name is not
     * explicitly excluded (see {@link #NON_ROLLBACKABLE}).
     */
    public static boolean isRollbackable(String eventName) {
        Class<? extends EventRecord> clazz = recordClassOf(eventName);
        return clazz != null
                && Rollbackable.class.isAssignableFrom(clazz)
                && !NON_ROLLBACKABLE.contains(eventName == null ? "" : eventName.toLowerCase(java.util.Locale.ROOT));
    }

    /** The full name -> record class map. */
    public static Map<String, Class<? extends EventRecord>> recordTypes() {
        return TYPES;
    }

    /** Every known event name — built-ins plus runtime-registered customs. */
    public static Set<String> eventNames() {
        if (CUSTOM.isEmpty()) {
            return TYPES.keySet();
        }
        Set<String> names = new java.util.LinkedHashSet<>(TYPES.keySet());
        names.addAll(CUSTOM.keySet());
        return Set.copyOf(names);
    }

    /**
     * The record class that encodes the given event name, or null when
     * unknown. Built-ins resolve from the static map; a runtime-registered
     * custom name resolves to {@link CustomRecord}.
     */
    public static Class<? extends EventRecord> recordClassOf(String eventName) {
        if (eventName == null) {
            return null;
        }
        String key = eventName.toLowerCase(java.util.Locale.ROOT);
        Class<? extends EventRecord> builtin = TYPES.get(key);
        if (builtin != null) {
            return builtin;
        }
        return CUSTOM.containsKey(key) ? CustomRecord.class : null;
    }

    /**
     * Register a custom event name (idempotent, case-insensitive). All custom
     * events are stored as {@link CustomRecord}. A name that collides with a
     * built-in is ignored — built-ins can't be redefined.
     */
    public static void register(String eventName, String pastTense) {
        if (eventName == null || eventName.isBlank()) {
            return;
        }
        String key = eventName.toLowerCase(java.util.Locale.ROOT);
        if (TYPES.containsKey(key)) {
            return;
        }
        CUSTOM.put(key, pastTense == null || pastTense.isBlank() ? key : pastTense);
    }

    /** True when {@code eventName} is a known event — built-in or registered custom. */
    public static boolean isRegistered(String eventName) {
        return recordClassOf(eventName) != null;
    }

    /** The display verb for a registered custom event, or null for built-ins
     *  / unknown names (built-in verbs come from config). */
    public static String pastTenseOf(String eventName) {
        return eventName == null ? null : CUSTOM.get(eventName.toLowerCase(java.util.Locale.ROOT));
    }

    /** Every event name that's stored as the given record class. */
    public static Set<String> eventsStoredAs(Class<? extends EventRecord> type) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Class<? extends EventRecord>> entry : TYPES.entrySet()) {
            if (entry.getValue().equals(type)) {
                out.add(entry.getKey());
            }
        }
        return Set.copyOf(out);
    }

    /** Distinct record classes, preserving declaration order. Always includes
     *  {@link CustomRecord} — the backing type for any runtime-registered
     *  custom event — so storage codecs are built for it even before the first
     *  custom event is registered. */
    public static Collection<Class<? extends EventRecord>> recordClasses() {
        java.util.LinkedHashSet<Class<? extends EventRecord>> classes =
                new java.util.LinkedHashSet<>(TYPES.values());
        classes.add(CustomRecord.class);
        return classes;
    }
}
