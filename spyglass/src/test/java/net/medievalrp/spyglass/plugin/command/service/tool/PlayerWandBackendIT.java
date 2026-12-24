package net.medievalrp.spyglass.plugin.command.service.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.BlockUseRecord;
import net.medievalrp.spyglass.api.event.ChatRecord;
import net.medievalrp.spyglass.api.event.CommandRecord;
import net.medievalrp.spyglass.api.event.ContainerDepositRecord;
import net.medievalrp.spyglass.api.event.ContainerInteractRecord;
import net.medievalrp.spyglass.api.event.ContainerWithdrawRecord;
import net.medievalrp.spyglass.api.event.CustomRecord;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.event.EntityMountRecord;
import net.medievalrp.spyglass.api.event.EntityNameRecord;
import net.medievalrp.spyglass.api.event.EventCatalog;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.ItemDropRecord;
import net.medievalrp.spyglass.api.event.ItemPickupRecord;
import net.medievalrp.spyglass.api.event.JoinRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.QuitRecord;
import net.medievalrp.spyglass.api.event.RollbackOpRecord;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.event.StoredItem;
import net.medievalrp.spyglass.api.event.TeleportRecord;
import net.medievalrp.spyglass.api.query.Flag;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import net.medievalrp.spyglass.api.query.QueryRequest;
import net.medievalrp.spyglass.api.query.Sort;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.api.util.EventIds;
import net.medievalrp.spyglass.plugin.command.service.PlayerToolService;
import net.medievalrp.spyglass.plugin.command.service.SearchService;
import net.medievalrp.spyglass.plugin.command.service.ToolService;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import net.medievalrp.spyglass.plugin.storage.ClickHouseRecordStore;
import net.medievalrp.spyglass.plugin.storage.IndexManager;
import net.medievalrp.spyglass.plugin.storage.MariaDbRecordStore;
import net.medievalrp.spyglass.plugin.storage.MongoRecordStore;
import net.medievalrp.spyglass.plugin.storage.RecordStore;
import net.medievalrp.spyglass.plugin.storage.SqliteRecordStore;
import net.medievalrp.spyglass.plugin.storage.SynthesizingRecordStore;
import net.medievalrp.spyglass.plugin.storage.UndoReferenceBson;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.MongoDBContainer;

/**
 * Runs the query a real /sg ptool click sends (#402) on every backend,
 * against a block holding one row of every event Spyglass can store. Requires
 * Docker for everything but SQLite.
 */
class PlayerWandBackendIT {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000ab");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final BlockLocation AT = new BlockLocation(WORLD, "world", 10, 64, 20);
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private static final Instant LOGGED = NOW.minusSeconds(600);
    private static final Instant ROLLED_BACK = NOW.minusSeconds(300);
    private static final Instant EXPIRES = NOW.plus(30, ChronoUnit.DAYS);
    private static final long RETENTION = 30L * 24 * 3600;
    private static final String CUSTOM = "ptool-it-voice";

    @Test
    void sqlite(@TempDir Path dir) {
        try (RecordStore store = new SqliteRecordStore(dir.resolve("spyglass.db"), false, RETENTION)) {
            check(store, () -> { }, true);
        }
    }

    @Test
    void mariaDb() {
        requireDocker();
        try (MariaDBContainer<?> db = new MariaDBContainer<>("mariadb:11")) {
            db.start();
            try (RecordStore store = new MariaDbRecordStore(db.getHost(), db.getFirstMappedPort(),
                    db.getDatabaseName(), db.getUsername(), db.getPassword(), false, RETENTION)) {
                check(store, () -> { }, true);
            }
        }
    }

    @Test
    void clickHouse() {
        requireDocker();
        try (ClickHouseContainer db =
                new ClickHouseContainer("clickhouse/clickhouse-server:24.8-alpine")) {
            db.start();
            try (ClickHouseRecordStore store = new ClickHouseRecordStore(db.getHost(),
                    db.getMappedPort(8123), "ptool", "event_records",
                    db.getUsername(), db.getPassword(), false)) {
                // querySummary cannot read decoration rows on ClickHouse yet
                // (it asks for entity_nbt, which it did not select).
                check(store, store::flushPendingWrites, false);
            }
        }
    }

    @Test
    void mongo() {
        requireDocker();
        try (MongoDBContainer db = new MongoDBContainer("mongo:7.0")) {
            db.start();
            try (RecordStore store = new MongoRecordStore(
                    db.getReplicaSetUrl(), "ptool", "EventRecords", new IndexManager())) {
                check(store, () -> { }, true);
            }
        }
    }

    private static void requireDocker() {
        assumeThat(DockerClientFactory.instance().isDockerAvailable())
                .as("docker not available")
                .isTrue();
    }

    private static void check(RecordStore store, Runnable flush, boolean summaryReadsDecorations) {
        QueryRequest wand = wandRequest();
        SynthesizingRecordStore live = new SynthesizingRecordStore(store, true);
        Set<String> visible = Set.copyOf(PlayerToolService.VISIBLE_EVENTS);
        // Only private events so far: the filter names no event the store has
        // seen, which must not turn into "no filter".
        store.save(rows(name -> !visible.contains(name)));
        flush.run();
        assertThat(store.query(wand).records()).isEmpty();
        assertThat(store.querySummary(wand).records()).isEmpty();

        store.save(rows(name -> visible.contains(name) && !isDecoration(name)));
        flush.run();
        assertThat(events(live.querySummary(wand).records())).isEqualTo(visible.stream()
                .filter(name -> !isDecoration(name)).collect(Collectors.toSet()));
        // Entries made up from a rollback: the block one shows, the container
        // one and the operation itself do not.
        assertThat(synthesized(live.querySummary(unfiltered(wand)).records()))
                .containsExactlyInAnyOrder("rolled-place", "rolled-withdraw");
        assertThat(synthesized(live.querySummary(wand).records())).containsExactly("rolled-place");

        store.save(rows(name -> visible.contains(name) && isDecoration(name)));
        flush.run();
        // Every row is there, and without the filter all of them come back.
        assertThat(events(store.query(unfiltered(wand)).records())).isEqualTo(Set.copyOf(names()));
        assertThat(events(live.query(wand).records())).isEqualTo(visible);
        assertThat(synthesized(live.query(wand).records())).containsExactly("rolled-place");
        if (summaryReadsDecorations) {
            assertThat(events(live.querySummary(wand).records())).isEqualTo(visible);
        }
    }

    private static boolean isDecoration(String event) {
        return EventCatalog.recordClassOf(event) == EntityLifecycleRecord.class;
    }

    private static Set<String> events(List<EventRecord> records) {
        return records.stream().map(EventRecord::event).collect(Collectors.toSet());
    }

    private static List<String> synthesized(List<EventRecord> records) {
        return records.stream()
                .filter(record -> "ROLLBACK".equals(record.sourceName()))
                .map(EventRecord::event)
                .toList();
    }

    /** The request {@link WandInteractListener} builds for a left click at {@link #AT}. */
    private static QueryRequest wandRequest() {
        SpyglassConfig config = mock(SpyglassConfig.class);
        when(config.limits()).thenReturn(new SpyglassConfig.Limits(
                250, 1_000, 50, 4_000, Duration.parse("30s"), 40L));
        when(config.tool()).thenReturn(new SpyglassConfig.Tool(
                Material.GLOWSTONE, Duration.parse("26w")));
        World world = mock(World.class);
        Block block = mock(Block.class);
        when(world.getUID()).thenReturn(WORLD);
        when(world.getName()).thenReturn("world");
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(block.getType()).thenReturn(Material.CHEST);
        when(block.getLocation()).thenReturn(new Location(world, AT.x(), AT.y(), AT.z()));
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        when(data.has(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(true);
        when(data.get(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(ToolService.PLAYER_WAND);
        Player player = mock(Player.class);
        when(player.hasPermission(PlayerToolService.PERMISSION)).thenReturn(true);
        PlayerInteractEvent click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getItem()).thenReturn(item);
        when(click.getClickedBlock()).thenReturn(block);
        when(click.getAction()).thenReturn(Action.LEFT_CLICK_BLOCK);
        when(click.getHand()).thenReturn(EquipmentSlot.HAND);

        SearchService search = mock(SearchService.class);
        new WandInteractListener(mock(ToolService.class), search, config).onInteract(click);
        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(search).executePlayerRequest(any(), request.capture());
        return request.getValue();
    }

    private static QueryRequest unfiltered(QueryRequest wand) {
        return new QueryRequest(wand.predicates().stream()
                .filter(p -> !(p instanceof QueryPredicate.In in && "event".equals(in.field())))
                .toList(), wand.sort(), wand.limit(), wand.flags(), wand.grouping());
    }

    /** Every event name the catalog resolves, and one registered by a plugin. */
    private static List<String> names() {
        EventCatalog.register(CUSTOM, "spoke");
        return EventCatalog.eventNames().stream()
                .filter(name -> EventCatalog.recordClassOf(name) != null)
                .toList();
    }

    private static List<EventRecord> rows(Predicate<String> wanted) {
        List<EventRecord> rows = new ArrayList<>();
        for (String name : names()) {
            if (wanted.test(name)) {
                rows.add(row(name));
            }
        }
        return rows;
    }

    private static BlockSnapshot snapshot(Material material) {
        return new BlockSnapshot(material, "minecraft:" + material.name().toLowerCase(java.util.Locale.ROOT),
                List.of(), List.of(), List.of(), List.of(), null);
    }

    private static EventRecord row(String event) {
        UUID id = EventIds.newId();
        Class<? extends EventRecord> type = EventCatalog.recordClassOf(event);
        Origin origin = Origin.player();
        Source source = Source.player(ALICE, "Alice");
        BlockSnapshot stone = snapshot(Material.STONE);
        BlockSnapshot air = snapshot(Material.AIR);
        StoredItem item = new StoredItem(0, "DIAMOND", null);
        if (type == BlockBreakRecord.class) {
            return new BlockBreakRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "STONE", stone, air);
        } else if (type == BlockPlaceRecord.class) {
            return new BlockPlaceRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "STONE", air, stone);
        } else if (type == BlockUseRecord.class) {
            return new BlockUseRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "STONE");
        } else if (type == ContainerInteractRecord.class) {
            return new ContainerInteractRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "CHEST");
        } else if (type == ContainerDepositRecord.class) {
            return new ContainerDepositRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "DIAMOND", "CHEST", 0, 1, null, item);
        } else if (type == ContainerWithdrawRecord.class) {
            return new ContainerWithdrawRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "DIAMOND", "CHEST", 0, 1, item, null);
        } else if (type == ChatRecord.class) {
            return new ChatRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "#dm", "secret", List.of(ALICE), Map.of("channel", "dm"));
        } else if (type == CommandRecord.class) {
            return new CommandRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "msg", "/msg Bob secret");
        } else if (type == JoinRecord.class) {
            return new JoinRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "Alice", "203.0.113.9");
        } else if (type == QuitRecord.class) {
            return new QuitRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "Alice");
        } else if (type == ItemDropRecord.class) {
            return new ItemDropRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "DIAMOND", 1, item);
        } else if (type == ItemPickupRecord.class) {
            return new ItemPickupRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "DIAMOND", 1, item, Map.of());
        } else if (type == TeleportRecord.class) {
            return new TeleportRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t", "world", AT, AT, "COMMAND");
        } else if (type == EntityDeathRecord.class) {
            return new EntityDeathRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "ZOMBIE", "ZOMBIE", UUID.randomUUID(), "player", "ENTITY_ATTACK", null);
        } else if (type == EntityHitRecord.class) {
            return new EntityHitRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "ZOMBIE", "ZOMBIE", UUID.randomUUID(), 1.0, false, null);
        } else if (type == EntityMountRecord.class) {
            return new EntityMountRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "HORSE", "HORSE", UUID.randomUUID(), "dismount".equals(event));
        } else if (type == EntityNameRecord.class) {
            return new EntityNameRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "HORSE", "HORSE", UUID.randomUUID(), null, "Shadowfax");
        } else if (type == EntityLifecycleRecord.class) {
            return new EntityLifecycleRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "PAINTING", "PAINTING", UUID.randomUUID(), "{}");
        } else if (type == CustomRecord.class) {
            return new CustomRecord(id, event, LOGGED, EXPIRES, origin, source, AT, "t",
                    "voice", "secret", Map.of("channel", "dm"));
        } else if (type == RollbackOpRecord.class) {
            // Covers the break and the deposit above, containers included.
            QueryRequest covered = new QueryRequest(
                    List.of(new QueryPredicate.In("event", List.of("break", "deposit"))),
                    Sort.NEWEST_FIRST, 100, EnumSet.of(Flag.NO_GROUP, Flag.INCLUDE_CONTAINERS), false);
            return new RollbackOpRecord(id, event, ROLLED_BACK, EXPIRES, Origin.rollback("Operator"),
                    Source.player(UUID.randomUUID(), "Operator"), AT, "t", "ROLLBACK",
                    UndoReferenceBson.encodeBase64(covered, "ROLLBACK", ROLLED_BACK));
        }
        throw new AssertionError("no row for record type " + type + "; add one above");
    }
}
