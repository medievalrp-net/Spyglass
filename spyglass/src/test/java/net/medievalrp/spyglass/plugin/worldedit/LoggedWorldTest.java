package net.medievalrp.spyglass.plugin.worldedit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.SideEffectSet;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoggedWorldTest {

    private static final BlockVector3 AT = BlockVector3.at(1, 64, 2);

    private final World real = mock(World.class);
    private final SideEffectSet effects = mock(SideEffectSet.class);
    private final BaseBlock stone = block();
    private final BaseBlock road = block();
    private final List<BlockVector3> logged = new ArrayList<>();
    private final List<Throwable> failures = new ArrayList<>();
    private RuntimeException failBefore;
    private RuntimeException failAfter;
    private boolean mainThread = true;

    private static BaseBlock block() {
        BaseBlock block = mock(BaseBlock.class);
        BlockState state = mock(BlockState.class);
        when(block.toBaseBlock()).thenReturn(block);
        when(block.toImmutableState()).thenReturn(state);
        return block;
    }

    private final class Recording extends AbstractDelegateExtent {
        Recording(Extent extent) {
            super(extent);
        }

        @Override
        public <B extends BlockStateHolder<B>> boolean setBlock(BlockVector3 position, B block)
                throws WorldEditException {
            if (failBefore != null) {
                throw failBefore;
            }
            boolean result = super.setBlock(position, block);
            if (failAfter != null) {
                throw failAfter;
            }
            logged.add(position);
            return result;
        }
    }

    private World world() {
        return LoggedWorld.wrap(real, Recording::new, () -> mainThread, failures::add);
    }

    @BeforeEach
    void stoneInTheWorld() throws Exception {
        when(real.getFullBlock(AT)).thenReturn(stone);
        when(real.setBlock(AT, road, effects)).thenReturn(true);
        when(real.setBlock(AT, stone, effects)).thenReturn(true);
    }

    @Test
    void logsAWriteAndKeepsItsSideEffects() throws Exception {
        assertThat(world().setBlock(AT, road, effects)).isTrue();
        verify(real, times(1)).setBlock(AT, road, effects);
        assertThat(logged).containsExactly(AT);
    }

    @Test
    void rewritingTheSameBlockIsWrittenButNotLogged() throws Exception {
        assertThat(world().setBlock(AT, stone, effects)).isTrue();
        verify(real, times(1)).setBlock(AT, stone, effects);
        assertThat(logged).isEmpty();
    }

    @Test
    void aLoggingFailureNeverLosesOrRepeatsTheWrite() throws Exception {
        failBefore = new IllegalStateException("before");
        assertThat(world().setBlock(AT, road, effects)).isTrue();
        verify(real, times(1)).setBlock(AT, road, effects);

        failBefore = null;
        failAfter = new IllegalStateException("after");
        assertThat(world().setBlock(AT, road, effects)).isTrue();
        verify(real, times(2)).setBlock(AT, road, effects);
        assertThat(failures).hasSize(2);
    }

    @Test
    void aFailedWriteReachesTheCaller() throws Exception {
        when(real.setBlock(AT, road, effects)).thenThrow(new IllegalArgumentException("world"));
        assertThatThrownBy(() -> world().setBlock(AT, road, effects)).hasMessage("world");
        verify(real, times(1)).setBlock(AT, road, effects);
        assertThat(failures).isEmpty();
    }

    @Test
    void offTheMainThreadItOnlyWrites() throws Exception {
        mainThread = false;
        assertThat(world().setBlock(AT, road, effects)).isTrue();
        assertThat(logged).isEmpty();
        verify(real, never()).getFullBlock(any());
    }

    @Test
    void everythingElseGoesToTheRealWorld() {
        when(real.getName()).thenReturn("plots");
        assertThat(world().getName()).isEqualTo("plots");
    }
}
