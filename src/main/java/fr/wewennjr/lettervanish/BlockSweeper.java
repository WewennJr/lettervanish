package fr.wewennjr.lettervanish;

import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.packet.s2c.play.ChunkDeltaUpdateS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

public final class BlockSweeper {

    private static final BlockState AIR = Blocks.AIR.getDefaultState();
    private static final long BUDGET_NANOS = 2_000_000L;

    public record Layer(ServerWorld world, int y) {}

    private static final class ChunkSnapshot {
        final long chunkKey;
        final BlockState[][] sections;
        final int[] minSaved;
        final int[] maxSaved;
        final Map<BlockPos, NbtCompound> blockEntities = new HashMap<>();

        ChunkSnapshot(long chunkKey, int sectionCount) {
            this.chunkKey = chunkKey;
            this.sections = new BlockState[sectionCount][];
            this.minSaved = new int[sectionCount];
            this.maxSaved = new int[sectionCount];
            for (int i = 0; i < sectionCount; i++) {
                this.minSaved[i] = 16;
                this.maxSaved[i] = -1;
            }
        }
    }

    private static final class Job {
        final ServerWorld world;
        final int y;
        final boolean restoring;
        final List<ChunkSnapshot> chunks;
        int index;

        Job(ServerWorld world, int y, boolean restoring, List<ChunkSnapshot> chunks) {
            this.world = world;
            this.y = y;
            this.restoring = restoring;
            this.chunks = chunks;
        }
    }

    private final Map<ServerWorld, Map<Long, ChunkSnapshot>> snapshots = new LinkedHashMap<>();
    private final Map<ServerWorld, Map<Long, ShortOpenHashSet>> pendingBlocks = new LinkedHashMap<>();
    private final Map<ServerWorld, List<BlockEntity>> pendingBlockEntities = new LinkedHashMap<>();
    private final Map<ServerWorld, List<BlockPos>> pendingFluidTicks = new LinkedHashMap<>();
    private final Deque<Layer> layerQueue = new ArrayDeque<>();
    private Job job;
    private long lastFlushNanos;
    private int restoreTotal;

    public void beginVanish(Map<ServerWorld, Set<Long>> targets) {
        snapshots.clear();
        pendingBlocks.clear();
        pendingBlockEntities.clear();
        pendingFluidTicks.clear();
        layerQueue.clear();
        job = null;
        lastFlushNanos = 0;
        restoreTotal = 0;

        List<Layer> built = new ArrayList<>();
        for (Map.Entry<ServerWorld, Set<Long>> entry : targets.entrySet()) {
            ServerWorld world = entry.getKey();
            int sectionCount = world.countVerticalSections();
            int bottomY = world.getBottomY();
            Map<Long, ChunkSnapshot> perWorld = snapshots.computeIfAbsent(world, w -> new LinkedHashMap<>());
            TreeSet<Integer> ys = new TreeSet<>();
            for (long key : entry.getValue()) {
                ChunkPos cp = new ChunkPos(key);
                perWorld.putIfAbsent(key, new ChunkSnapshot(key, sectionCount));
                WorldChunk chunk = world.getChunk(cp.x, cp.z);
                for (int s = 0; s < sectionCount; s++) {
                    if (chunk.getSection(s).isEmpty()) continue;
                    int sectionBottom = bottomY + (s << 4);
                    for (int dy = 0; dy < 16; dy++) {
                        ys.add(sectionBottom + dy);
                    }
                }
            }
            for (int y : ys.descendingSet()) {
                built.add(new Layer(world, y));
            }
        }
        built.sort(Comparator.comparingInt(Layer::y).reversed());
        layerQueue.addAll(built);
    }

    public void beginRestore() {
        layerQueue.clear();
        pendingBlocks.clear();
        pendingBlockEntities.clear();
        pendingFluidTicks.clear();
        job = null;
        lastFlushNanos = 0;

        List<Layer> built = new ArrayList<>();
        for (Map.Entry<ServerWorld, Map<Long, ChunkSnapshot>> entry : snapshots.entrySet()) {
            ServerWorld world = entry.getKey();
            int bottomY = world.getBottomY();
            TreeSet<Integer> ys = new TreeSet<>();
            for (ChunkSnapshot snapshot : entry.getValue().values()) {
                for (int s = 0; s < snapshot.sections.length; s++) {
                    if (snapshot.sections[s] == null) continue;
                    int lo = snapshot.minSaved[s];
                    int hi = snapshot.maxSaved[s];
                    if (hi < 0) continue;
                    int sectionBottom = bottomY + (s << 4);
                    for (int y = sectionBottom + lo; y <= sectionBottom + hi; y++) {
                        ys.add(y);
                    }
                }
            }
            for (int y : ys) {
                built.add(new Layer(world, y));
            }
        }
        built.sort(Comparator.comparingInt(Layer::y));
        layerQueue.addAll(built);
        restoreTotal = built.size();
    }

    public boolean isEmpty() {
        return job == null && layerQueue.isEmpty();
    }

    public int remainingLayers() {
        return layerQueue.size() + (job != null ? 1 : 0);
    }

    public int restoreTotal() {
        return restoreTotal;
    }

    public int process(MinecraftServer server, boolean restoring, Predicate<Block> keep) {
        return processInternal(server, restoring, keep, BUDGET_NANOS);
    }

    public int processAll(MinecraftServer server, boolean restoring, Predicate<Block> keep) {
        return processInternal(server, restoring, keep, Long.MAX_VALUE);
    }

    private int processInternal(MinecraftServer server, boolean restoring, Predicate<Block> keep, long budgetNanos) {
        long start = System.nanoTime();
        long effective = budgetNanos == Long.MAX_VALUE
                ? Long.MAX_VALUE
                : Math.max(BUDGET_NANOS / 5, budgetNanos - lastFlushNanos);
        int chunks = 0;

        while (true) {
            if (job == null) {
                Layer layer = layerQueue.poll();
                if (layer == null) break;
                Map<Long, ChunkSnapshot> perWorld = snapshots.get(layer.world());
                List<ChunkSnapshot> list = perWorld == null
                        ? List.of()
                        : new ArrayList<>(perWorld.values());
                job = new Job(layer.world(), layer.y(), restoring, list);
            }
            if (job.index >= job.chunks.size()) {
                job = null;
                continue;
            }
            if (chunks > 0 && System.nanoTime() - start >= effective) break;

            ChunkSnapshot snapshot = job.chunks.get(job.index++);
            if (job.restoring) {
                restoreChunk(job.world, job.y, snapshot);
            } else {
                vanishChunk(job.world, job.y, snapshot, keep);
            }
            chunks++;
        }

        long flushStart = System.nanoTime();
        flush(server);
        if (budgetNanos != Long.MAX_VALUE) {
            lastFlushNanos = System.nanoTime() - flushStart;
        }
        if (restoring && job == null && layerQueue.isEmpty()) {
            flushFluidTicks();
        }
        return chunks;
    }

    private void vanishChunk(ServerWorld world, int y, ChunkSnapshot snapshot, Predicate<Block> keep) {
        int rel = y - world.getBottomY();
        if (rel < 0) return;
        int sectionIndex = rel >> 4;
        if (sectionIndex >= snapshot.sections.length) return;
        int localY = rel & 15;
        int sectionY = y >> 4;

        ChunkPos cp = new ChunkPos(snapshot.chunkKey);
        WorldChunk chunk = world.getChunk(cp.x, cp.z);
        ChunkSection section = chunk.getSection(sectionIndex);
        if (section.isEmpty()) return;

        BlockState[] saved = snapshot.sections[sectionIndex];
        int lo = snapshot.minSaved[sectionIndex];
        int hi = snapshot.maxSaved[sectionIndex];
        int startX = cp.getStartX();
        int startZ = cp.getStartZ();
        long sectionKey = ChunkSectionPos.asLong(cp.x, sectionY, cp.z);
        Map<Long, ShortOpenHashSet> worldPending = pendingBlocks.computeIfAbsent(world, w -> new HashMap<>());
        ShortOpenHashSet changed = null;
        boolean modified = false;
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int z = 0; z < 16; z++) {
            int worldZ = startZ + z;
            for (int x = 0; x < 16; x++) {
                BlockState state = section.getBlockState(x, localY, z);
                if (state.isAir() || keep.test(state.getBlock())) continue;

                int snapIndex = (localY << 8) | (z << 4) | x;
                if (saved == null) saved = new BlockState[4096];
                saved[snapIndex] = state;
                if (localY < lo) lo = localY;
                if (localY > hi) hi = localY;

                if (state.hasBlockEntity()) {
                    pos.set(startX + x, y, worldZ);
                    BlockEntity blockEntity = chunk.getBlockEntity(pos);
                    if (blockEntity != null) {
                        snapshot.blockEntities.put(pos.toImmutable(),
                                blockEntity.createNbtWithIdentifyingData(world.getRegistryManager()));
                        chunk.removeBlockEntity(pos);
                    }
                }
                section.setBlockState(x, localY, z, AIR, false);
                modified = true;

                if (changed == null) {
                    changed = worldPending.computeIfAbsent(sectionKey, k -> new ShortOpenHashSet(256));
                }
                changed.add((short) ((x << 8) | (z << 4) | localY));
            }
        }

        if (modified) chunk.setNeedsSaving(true);
        if (saved != null) {
            snapshot.sections[sectionIndex] = saved;
            snapshot.minSaved[sectionIndex] = lo;
            snapshot.maxSaved[sectionIndex] = hi;
        }
    }

    private void restoreChunk(ServerWorld world, int y, ChunkSnapshot snapshot) {
        int rel = y - world.getBottomY();
        if (rel < 0) return;
        int sectionIndex = rel >> 4;
        if (sectionIndex >= snapshot.sections.length) return;
        BlockState[] states = snapshot.sections[sectionIndex];
        if (states == null) return;

        int localY = rel & 15;
        int sectionY = y >> 4;
        ChunkPos cp = new ChunkPos(snapshot.chunkKey);
        WorldChunk chunk = world.getChunk(cp.x, cp.z);
        ChunkSection section = chunk.getSection(sectionIndex);
        int startX = cp.getStartX();
        int startZ = cp.getStartZ();
        long sectionKey = ChunkSectionPos.asLong(cp.x, sectionY, cp.z);
        Map<Long, ShortOpenHashSet> worldPending = pendingBlocks.computeIfAbsent(world, w -> new HashMap<>());
        ShortOpenHashSet changed = null;
        boolean modified = false;
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int z = 0; z < 16; z++) {
            int worldZ = startZ + z;
            for (int x = 0; x < 16; x++) {
                int snapIndex = (localY << 8) | (z << 4) | x;
                BlockState state = states[snapIndex];
                if (state == null) continue;

                pos.set(startX + x, y, worldZ);
                section.setBlockState(x, localY, z, state, false);
                modified = true;

                if (state.hasBlockEntity()) {
                    NbtCompound nbt = snapshot.blockEntities.remove(pos);
                    if (nbt != null) {
                        BlockEntity blockEntity = BlockEntity.createFromNbt(pos.toImmutable(), state, nbt,
                                world.getRegistryManager());
                        if (blockEntity != null) {
                            chunk.addBlockEntity(blockEntity);
                            blockEntity.markDirty();
                            pendingBlockEntities.computeIfAbsent(world, w -> new ArrayList<>()).add(blockEntity);
                        }
                    }
                }

                FluidState fluid = state.getFluidState();
                if (!fluid.isEmpty() && !fluid.isStill()) {
                    pendingFluidTicks.computeIfAbsent(world, w -> new ArrayList<>()).add(pos.toImmutable());
                }

                if (changed == null) {
                    changed = worldPending.computeIfAbsent(sectionKey, k -> new ShortOpenHashSet(256));
                }
                changed.add((short) ((x << 8) | (z << 4) | localY));
            }
        }

        if (modified) chunk.setNeedsSaving(true);
    }

    private void flushFluidTicks() {
        if (pendingFluidTicks.isEmpty()) return;
        for (Map.Entry<ServerWorld, List<BlockPos>> entry : pendingFluidTicks.entrySet()) {
            ServerWorld world = entry.getKey();
            for (BlockPos pos : entry.getValue()) {
                FluidState fluid = world.getBlockState(pos).getFluidState();
                if (!fluid.isEmpty() && !fluid.isStill()) {
                    world.scheduleFluidTick(pos, fluid.getFluid(), fluid.getFluid().getTickRate(world));
                }
            }
        }
        pendingFluidTicks.clear();
    }

    private void flush(MinecraftServer server) {
        if (!pendingBlocks.isEmpty()) {
            for (Map.Entry<ServerWorld, Map<Long, ShortOpenHashSet>> worldEntry : pendingBlocks.entrySet()) {
                ServerWorld world = worldEntry.getKey();
                for (Map.Entry<Long, ShortOpenHashSet> sectionEntry : worldEntry.getValue().entrySet()) {
                    ShortOpenHashSet positions = sectionEntry.getValue();
                    if (positions.isEmpty()) continue;

                    ChunkSectionPos sectionPos = ChunkSectionPos.from(sectionEntry.getKey());
                    ChunkPos chunkPos = new ChunkPos(sectionPos.getSectionX(), sectionPos.getSectionZ());
                    var watchers = world.getChunkManager().chunkLoadingManager.getPlayersWatchingChunk(chunkPos, false);
                    if (watchers.isEmpty()) continue;
                    WorldChunk chunk = world.getChunk(chunkPos.x, chunkPos.z);
                    int sectionIndex = world.sectionCoordToIndex(sectionPos.getSectionY());
                    if (sectionIndex < 0 || sectionIndex >= world.countVerticalSections()) continue;

                    ChunkSection section = chunk.getSection(sectionIndex);
                    ChunkDeltaUpdateS2CPacket packet = new ChunkDeltaUpdateS2CPacket(sectionPos, positions, section);
                    for (ServerPlayerEntity player : watchers) {
                        player.networkHandler.sendPacket(packet);
                    }
                }
            }
            pendingBlocks.clear();
        }

        if (!pendingBlockEntities.isEmpty()) {
            for (Map.Entry<ServerWorld, List<BlockEntity>> worldEntry : pendingBlockEntities.entrySet()) {
                ServerWorld world = worldEntry.getKey();
                for (BlockEntity blockEntity : worldEntry.getValue()) {
                    var packet = blockEntity.toUpdatePacket();
                    if (packet == null) continue;
                    ChunkPos chunkPos = new ChunkPos(blockEntity.getPos());
                    for (ServerPlayerEntity player : world.getChunkManager().chunkLoadingManager.getPlayersWatchingChunk(chunkPos, false)) {
                        player.networkHandler.sendPacket(packet);
                    }
                }
            }
            pendingBlockEntities.clear();
        }
    }

    public void clear() {
        snapshots.clear();
        pendingBlocks.clear();
        pendingBlockEntities.clear();
        pendingFluidTicks.clear();
        layerQueue.clear();
        job = null;
        lastFlushNanos = 0;
        restoreTotal = 0;
    }
}
