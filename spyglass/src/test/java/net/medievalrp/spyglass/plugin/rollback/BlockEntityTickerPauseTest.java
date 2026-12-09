package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.medievalrp.spyglass.plugin.util.ChunkDirectWriter;
import org.junit.jupiter.api.Test;

/**
 * #394: before an off-main palette write, the engine detaches the tickers of
 * block entities on the cells it will overwrite. The NMS half needs a live
 * server; this covers the engine's cell set (built lazily, only for chunks
 * that have block entities) and the writer's no-op contract without one.
 */
class BlockEntityTickerPauseTest {

    @Test
    void writtenCellsMatchOnlyTheCellsAdded() {
        RollbackEngine.WrittenCells cells = new RollbackEngine.WrittenCells(-64, set -> {
            set.add(17, -64, 33);
            set.add(31, 319, 47);
            set.add(-1, 70, -16);
        });

        assertThat(cells.test(17, -64, 33)).isTrue();
        assertThat(cells.test(31, 319, 47)).isTrue();
        assertThat(cells.test(-1, 70, -16)).isTrue();
        assertThat(cells.test(17, -63, 33)).isFalse();
        assertThat(cells.test(18, -64, 33)).isFalse();
        assertThat(cells.test(17, -64, 34)).isFalse();
        // Below the world floor never matches (and never throws).
        assertThat(cells.test(17, -65, 33)).isFalse();
    }

    @Test
    void writtenCellsAreBuiltOnFirstTestOnly() {
        AtomicInteger fills = new AtomicInteger();
        RollbackEngine.WrittenCells cells = new RollbackEngine.WrittenCells(0, set -> {
            fills.incrementAndGet();
            set.add(1, 2, 3);
        });

        assertThat(fills).hasValue(0);
        cells.test(1, 2, 3);
        cells.test(4, 5, 6);
        assertThat(fills).hasValue(1);
    }

    @Test
    void pauseAndResumeAreNoOpsWithoutAChunkContext() {
        AtomicInteger fills = new AtomicInteger();
        List<Object> paused = ChunkDirectWriter.pauseTickers(null,
                new RollbackEngine.WrittenCells(0, set -> fills.incrementAndGet()));

        assertThat(paused).isEmpty();
        assertThat(fills).as("no chunk, no cell set").hasValue(0);
        ChunkDirectWriter.resumeTickers(null, paused);
        ChunkDirectWriter.resumeTickers(null, null);
    }
}
