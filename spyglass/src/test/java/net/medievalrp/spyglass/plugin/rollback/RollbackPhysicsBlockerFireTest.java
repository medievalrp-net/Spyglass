package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.junit.jupiter.api.Test;

/** #400: fire may not spread or burn inside an area a rollback is writing. */
class RollbackPhysicsBlockerFireTest {

    private static final UUID WORLD_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");

    @Test
    void spreadAndBurnInsideAnActiveRegionAreCancelled() {
        RollbackPhysicsBlocker blocker = new RollbackPhysicsBlocker();
        long handle = blocker.enter(WORLD_ID, 0, 60, 0, 10, 70, 10);

        BlockIgniteEvent spread = new BlockIgniteEvent(block(5, 65, 5),
                BlockIgniteEvent.IgniteCause.SPREAD, block(5, 65, 6));
        BlockIgniteEvent flint = new BlockIgniteEvent(block(5, 65, 5),
                BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, (org.bukkit.entity.Entity) null);
        BlockBurnEvent burn = new BlockBurnEvent(block(5, 65, 5), block(5, 65, 6));
        BlockBurnEvent outside = new BlockBurnEvent(block(50, 65, 5), block(50, 65, 6));
        blocker.onFireSpread(spread);
        blocker.onFireSpread(flint);
        blocker.onBurn(burn);
        blocker.onBurn(outside);

        assertThat(spread.isCancelled()).isTrue();
        assertThat(flint.isCancelled()).as("only spread is held back").isFalse();
        assertThat(burn.isCancelled()).isTrue();
        assertThat(outside.isCancelled()).isFalse();

        blocker.exit(handle);
        BlockBurnEvent after = new BlockBurnEvent(block(5, 65, 5), block(5, 65, 6));
        blocker.onBurn(after);
        assertThat(after.isCancelled()).as("released with the region").isFalse();
    }

    private static Block block(int x, int y, int z) {
        World world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        return block;
    }
}
