package net.medievalrp.spyglass.plugin.listener.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.plugin.util.PlayerSourceMetadata;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** TNT primed without a player igniter is credited to the traced player (#382). */
class TntAttributionListenerTest {

    private static final UUID PLACER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final Plugin plugin = mock(Plugin.class);
    private final AtomicInteger tick = new AtomicInteger(100);
    private final World world = mock(World.class);
    private MockedStatic<Bukkit> bukkit;
    private TntAttributionListener listener;

    @BeforeEach
    void setUp() {
        when(world.getUID()).thenReturn(UUID.fromString("22222222-2222-2222-2222-222222222222"));
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("Griefer");
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(offline);
        listener = new TntAttributionListener(plugin, tick::get);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    private Block block(int x, int y, int z, String key, UUID taggedBy) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getMetadata(anyString())).thenReturn(List.of());
        if (taggedBy != null) {
            when(block.getMetadata(key)).thenReturn(
                    List.of(new FixedMetadataValue(plugin, taggedBy.toString())));
        }
        return block;
    }

    private TNTPrimed primed(PersistentDataContainer data) {
        TNTPrimed primed = mock(TNTPrimed.class);
        when(primed.getPersistentDataContainer()).thenReturn(data);
        return primed;
    }

    private Location at(int x, int y, int z) {
        return new Location(world, x + 0.5, y, z + 0.5);
    }

    @Test
    void redstonePrimedTntIsCreditedToItsPlacer() {
        Block tnt = block(10, 64, 10, PlayerSourceMetadata.KEY, PLACER);
        PersistentDataContainer data = mock(PersistentDataContainer.class);

        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.REDSTONE, null, null));
        listener.claim(primed(data), at(10, 64, 10));

        verify(data).set(TntAttributionListener.PLACER_KEY, PersistentDataType.STRING,
                PLACER + "|Griefer");
        verify(tnt).removeMetadata(PlayerSourceMetadata.KEY, plugin);
        assertThat(listener.pendingCount()).isZero();
    }

    @Test
    void untaggedTntGetsNothing() {
        Block tnt = block(10, 64, 10, PlayerSourceMetadata.KEY, null);
        PersistentDataContainer data = mock(PersistentDataContainer.class);

        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.REDSTONE, null, null));
        listener.claim(primed(data), at(10, 64, 10));

        verify(data, never()).set(any(), any(), any());
    }

    @Test
    void playerLitTntKeepsVanillaAttribution() {
        Block tnt = block(10, 64, 10, PlayerSourceMetadata.KEY, PLACER);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        TNTPrimed lit = primed(data);
        when(lit.getSource()).thenReturn(mock(Player.class));

        // Even a REDSTONE-caused prime never overrides a player source.
        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.REDSTONE, null, null));
        listener.claim(lit, at(10, 64, 10));
        verify(data, never()).set(any(), any(), any());

        // And PLAYER-caused primes are not touched at all.
        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.PLAYER, null, null));
        assertThat(listener.pendingCount()).isZero();
    }

    @Test
    void creditDoesNotCarryIntoALaterTick() {
        Block tnt = block(10, 64, 10, PlayerSourceMetadata.KEY, PLACER);
        PersistentDataContainer data = mock(PersistentDataContainer.class);

        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.REDSTONE, null, null));
        tick.incrementAndGet();
        listener.claim(primed(data), at(10, 64, 10));

        verify(data, never()).set(any(), any(), any());
    }

    @Test
    void chainReactionCarriesTheCreditOfThePrimingTnt() {
        PersistentDataContainer upstream = mock(PersistentDataContainer.class);
        when(upstream.get(TntAttributionListener.PLACER_KEY, PersistentDataType.STRING))
                .thenReturn(PLACER + "|Griefer");
        TNTPrimed priming = primed(upstream);
        Block chained = block(12, 64, 10, PlayerSourceMetadata.KEY, null);
        PersistentDataContainer data = mock(PersistentDataContainer.class);

        listener.onPrime(new TNTPrimeEvent(chained, TNTPrimeEvent.PrimeCause.EXPLOSION, priming, null));
        listener.claim(primed(data), at(12, 64, 10));

        verify(data).set(TntAttributionListener.PLACER_KEY, PersistentDataType.STRING,
                PLACER + "|Griefer");
    }

    @Test
    void fireCreditsTheArsonistBeforeThePlacer() {
        UUID arsonist = UUID.fromString("33333333-3333-3333-3333-333333333333");
        Block fire = block(10, 65, 10, PlayerSourceMetadata.KEY, arsonist);
        Block tnt = block(10, 64, 10, PlayerSourceMetadata.KEY, PLACER);
        PersistentDataContainer data = mock(PersistentDataContainer.class);

        listener.onPrime(new TNTPrimeEvent(tnt, TNTPrimeEvent.PrimeCause.FIRE, null, fire));
        listener.claim(primed(data), at(10, 64, 10));

        verify(data).set(eq(TntAttributionListener.PLACER_KEY), eq(PersistentDataType.STRING),
                org.mockito.ArgumentMatchers.startsWith(arsonist.toString()));
    }

    @Test
    void dispenserTntIsCreditedToThePlayerWhoLoadedIt() {
        Block dispenser = block(0, 64, 0, TntAttributionListener.LOADER_KEY, null);
        Inventory inventory = mock(Inventory.class);
        when(inventory.getHolder(false)).thenReturn(mock(org.bukkit.block.Dispenser.class));
        Location dispenserAt = mock(Location.class);
        when(dispenserAt.getBlock()).thenReturn(dispenser);
        when(inventory.getLocation()).thenReturn(dispenserAt);
        Player loader = mock(Player.class);
        when(loader.getUniqueId()).thenReturn(PLACER);
        InventoryView view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(inventory);
        when(view.getPlayer()).thenReturn(loader);

        when(inventory.getContents()).thenReturn(new ItemStack[9]);
        listener.onOpen(new InventoryOpenEvent(view));
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.TNT);
        when(stack.getAmount()).thenReturn(4);
        when(inventory.getContents()).thenReturn(new ItemStack[] {stack});
        listener.onClose(new InventoryCloseEvent(view));

        verify(dispenser).setMetadata(eq(TntAttributionListener.LOADER_KEY), any());
    }

    @Test
    void storedCreditBecomesAPlayerSource() {
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(data.get(TntAttributionListener.PLACER_KEY, PersistentDataType.STRING))
                .thenReturn(PLACER + "|Griefer");

        Source source = TntAttributionListener.playerSourceOf(primed(data));

        assertThat(source).isEqualTo(Source.player(PLACER, "Griefer"));
        assertThat(TntAttributionListener.playerSourceOf(primed(mock(PersistentDataContainer.class))))
                .isNull();
    }
}
