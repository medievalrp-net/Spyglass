package net.medievalrp.spyglass.plugin.worldedit;

import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.SideEffectSet;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * A WorldEdit {@link World} that behaves exactly like the real one, except that
 * block writes pass through a logging extent first. For code that writes to the
 * world directly instead of through an edit session ({@link PlotSquaredHook}).
 *
 * <p>A proxy rather than a subclass, because {@code World} differs between
 * WorldEdit and FAWE. Logging never costs a write: if it fails before the block
 * was set, the block is set without it.
 */
@ApiStatus.Internal
final class LoggedWorld implements InvocationHandler {

    private final World real;
    private final Writer writer;
    private final Extent logging;
    private final BooleanSupplier canLog;
    private final Consumer<Throwable> onFailure;

    private LoggedWorld(World real, UnaryOperator<Extent> logger, BooleanSupplier canLog,
                        Consumer<Throwable> onFailure) {
        this.real = real;
        this.writer = new Writer(real);
        this.logging = logger.apply(writer);
        this.canLog = canLog;
        this.onFailure = onFailure;
    }

    /**
     * @param logger wraps the extent that does the writing in one that logs
     * @param canLog whether the calling thread may read the world
     */
    static World wrap(World real, UnaryOperator<Extent> logger, BooleanSupplier canLog,
                      Consumer<Throwable> onFailure) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                new LoggedWorld(real, logger, canLog, onFailure));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (args != null && args.length == 3 && method.getName().equals("setBlock")
                && args[0] instanceof BlockVector3 position
                && args[1] instanceof BlockStateHolder<?> block
                && args[2] instanceof SideEffectSet effects
                && canLog.getAsBoolean()) {
            return write(position, block.toBaseBlock(), effects);
        }
        try {
            return method.invoke(real, args);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    private boolean write(BlockVector3 position, BaseBlock block, SideEffectSet effects)
            throws WorldEditException {
        writer.begin(effects);
        try {
            if (unchanged(position, block)) {
                return writer.setBlock(position, block);
            }
            return logging.setBlock(position, block);
        } catch (RuntimeException | LinkageError ex) {
            if (writer.started && writer.result == null) {
                throw ex; // the write itself failed, as it would have without us
            }
            onFailure.accept(ex);
            return writer.result != null ? writer.result : writer.setBlock(position, block);
        }
    }

    /** Resetting a road rewrites every cell, most of them with what is there. */
    private boolean unchanged(BlockVector3 position, BaseBlock block) {
        BaseBlock before = real.getFullBlock(position);
        return before.getNbtReference() == null && block.getNbtReference() == null
                && before.toImmutableState().equals(block.toImmutableState());
    }

    /** The end of the chain: sets the block with the side effects asked for. */
    private static final class Writer extends AbstractDelegateExtent {

        private final World world;
        private SideEffectSet effects;
        private boolean started;
        @Nullable
        private Boolean result;

        Writer(World world) {
            super(world);
            this.world = world;
        }

        void begin(SideEffectSet effects) {
            this.effects = effects;
            this.started = false;
            this.result = null;
        }

        @Override
        public <B extends BlockStateHolder<B>> boolean setBlock(BlockVector3 position, B block)
                throws WorldEditException {
            started = true;
            boolean set = world.setBlock(position, block, effects);
            result = set;
            return set;
        }
    }
}
