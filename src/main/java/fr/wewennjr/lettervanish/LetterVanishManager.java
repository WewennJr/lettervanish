package fr.wewennjr.lettervanish;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.boss.ServerBossBar;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.ChunkPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

public class LetterVanishManager {

    private static final int CYCLE_TICKS = 2 * 60 * 20;
    public static final int MAX_CYCLE_SECONDS = 24 * 60 * 60;
    private static final int SPIN_TICKS = 2 * 20;
    private static final int SPIN_INTERVAL = 2;
    private static final int COUNTDOWN_TICKS = 10 * 20;
    private static final int VANISH_TICKS = 10 * 20;
    private static final int CHUNK_RADIUS = 1;
    private static final boolean KEEP_BEDROCK = false;
    private static final int RARE_MAX_BLOCKS = 5;
    private static final int WEIGHT_RARE = 1;
    private static final int WEIGHT_COMMON = 2;

    private enum Phase { IDLE, COUNTDOWN, VANISHED, RESTORING }

    private record LetterEntry(char letter, int weight, int blockCount) {}
    private record Difficulty(String label, Formatting color) {}

    private static final Difficulty DIFFICULTY_HARD = new Difficulty("HARD", Formatting.DARK_RED);
    private static final Difficulty DIFFICULTY_RARE = new Difficulty("RARE", Formatting.RED);
    private static final Difficulty DIFFICULTY_MEDIUM = new Difficulty("MEDIUM", Formatting.GOLD);
    private static final Difficulty DIFFICULTY_EASY = new Difficulty("EASY", Formatting.GREEN);

    private static final Formatting[] SPIN_COLORS = {
            Formatting.AQUA, Formatting.YELLOW, Formatting.GOLD,
            Formatting.LIGHT_PURPLE, Formatting.WHITE
    };

    private static List<LetterEntry> weightedLetters;
    private static List<Character> letters;
    private static int totalWeight;

    private final Random random = new Random();
    private final BlockSweeper sweeper = new BlockSweeper();
    private final Map<Block, Boolean> keepCache = new HashMap<>();

    private Phase phase = Phase.IDLE;
    private boolean enabled = false;
    private int timer = 0;
    private int cycleTicks = CYCLE_TICKS;
    private char letter = 'a';
    private ServerBossBar bossBar;

    public void tick(MinecraftServer server) {
        updateBossBar(server);
        if (!enabled) return;

        boolean hasPlayers = !server.getPlayerManager().getPlayerList().isEmpty();

        switch (phase) {
            case IDLE -> {
                if (!hasPlayers) return;
                if (++timer >= cycleTicks) {
                    startCountdown(server, null);
                }
            }
            case COUNTDOWN -> {
                if (timer < SPIN_TICKS) {
                    if (timer > 0 && timer % SPIN_INTERVAL == 0) {
                        sendSpinTitle(server);
                    }
                } else if (timer == SPIN_TICKS) {
                    revealLetter(server);
                }
                int left = COUNTDOWN_TICKS - timer;
                if (left == 100 || left == 60 || left == 40 || left == 20) {
                    actionBar(server, Text.literal("Vanishing in " + seconds(left)
                            + "s — only " + upper() + " blocks stay").formatted(Formatting.YELLOW));
                }
                if (++timer >= COUNTDOWN_TICKS) {
                    beginVanish(server);
                }
            }
            case VANISHED -> {
                sweeper.process(server, false, this::keep);
                int left = VANISH_TICKS - timer;
                if (left == 100 || left == 60 || left == 40 || left == 20) {
                    actionBar(server, Text.literal("Blocks return in " + seconds(left) + "s")
                            .formatted(Formatting.AQUA));
                }
                timer++;
                if (timer >= VANISH_TICKS && sweeper.isEmpty()) {
                    beginRestore(server);
                }
            }
            case RESTORING -> {
                sweeper.process(server, true, this::keep);
                if (sweeper.isEmpty()) {
                    chat(server, Text.literal("Everything is back to normal.").formatted(Formatting.GREEN));
                    reset();
                }
            }
        }
    }

    private void startCountdown(MinecraftServer server, Character forced) {
        letter = forced != null ? forced : pickWeightedLetter();
        keepCache.clear();
        phase = Phase.COUNTDOWN;
        timer = 0;
        sendSpinTitle(server);
    }

    private void revealLetter(MinecraftServer server) {
        Difficulty difficulty = difficultyFor(letter);
        chat(server, Text.literal("Letter drawn: ").formatted(Formatting.GOLD)
                .append(Text.literal(String.valueOf(upper())).formatted(difficulty.color(), Formatting.BOLD))
                .append(Text.literal(" — " + difficulty.label()).formatted(difficulty.color())));
        chat(server, Text.literal("Only blocks with a word starting with ").formatted(Formatting.GRAY)
                .append(Text.literal(String.valueOf(upper())).formatted(difficulty.color(), Formatting.BOLD))
                .append(Text.literal(" will remain — everything else disappears in "
                        + ((COUNTDOWN_TICKS - SPIN_TICKS) / 20) + "s.").formatted(Formatting.GRAY)));
        sendLetterTitle(server, difficulty);
    }

    private void sendSpinTitle(MinecraftServer server) {
        List<Character> pool = availableLetters();
        if (pool.isEmpty()) return;
        char shown = pool.get(random.nextInt(pool.size()));
        Text title = Text.literal(String.valueOf(Character.toUpperCase(shown)))
                .formatted(SPIN_COLORS[random.nextInt(SPIN_COLORS.length)], Formatting.BOLD);
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            p.networkHandler.sendPacket(new TitleFadeS2CPacket(0, 6, 0));
            p.networkHandler.sendPacket(new TitleS2CPacket(title));
        }
    }

    private void sendLetterTitle(MinecraftServer server, Difficulty difficulty) {
        Text title = Text.literal(String.valueOf(upper())).formatted(difficulty.color(), Formatting.BOLD);
        Text subtitle = Text.literal(difficulty.label()).formatted(difficulty.color(), Formatting.BOLD)
                .append(Text.literal(" — only " + upper() + " blocks stay").formatted(Formatting.GRAY));
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            p.networkHandler.sendPacket(new TitleFadeS2CPacket(5, 40, 10));
            p.networkHandler.sendPacket(new SubtitleS2CPacket(subtitle));
            p.networkHandler.sendPacket(new TitleS2CPacket(title));
        }
    }

    private void beginVanish(MinecraftServer server) {
        Map<ServerWorld, Set<Long>> targets = new LinkedHashMap<>();
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            ServerWorld world = p.getServerWorld();
            ChunkPos c = p.getChunkPos();
            Set<Long> set = targets.computeIfAbsent(world, w -> new LinkedHashSet<>());
            for (int dx = -CHUNK_RADIUS; dx <= CHUNK_RADIUS; dx++) {
                for (int dz = -CHUNK_RADIUS; dz <= CHUNK_RADIUS; dz++) {
                    set.add(ChunkPos.toLong(c.x + dx, c.z + dz));
                }
            }
        }
        VanishProtection.ACTIVE = true;
        VanishProtection.WORLDS = Set.copyOf(targets.keySet());
        sweeper.beginVanish(targets);

        phase = Phase.VANISHED;
        timer = 0;
        chat(server, Text.literal("Everything is vanishing except blocks with a word starting with " + upper() + "!")
                .formatted(Formatting.RED, Formatting.BOLD));
        actionBar(server, Text.literal("VANISH! Only " + upper() + " blocks remain")
                .formatted(Formatting.RED));
    }

    private void beginRestore(MinecraftServer server) {
        sweeper.beginRestore();
        phase = Phase.RESTORING;
        chat(server, Text.literal("The blocks are coming back...").formatted(Formatting.AQUA));
    }

    private void reset() {
        VanishProtection.ACTIVE = false;
        VanishProtection.WORLDS = Set.of();
        phase = Phase.IDLE;
        timer = 0;
        sweeper.clear();
        keepCache.clear();
    }

    private boolean keep(Block block) {
        return keepCache.computeIfAbsent(block, b ->
                (KEEP_BEDROCK && b == Blocks.BEDROCK)
                        || matchesLetter(Registries.BLOCK.getId(b).getPath(), letter));
    }

    private static boolean matchesLetter(String path, char letter) {
        int start = 0;
        while (start < path.length()) {
            if (Character.toLowerCase(path.charAt(start)) == letter) return true;
            int next = path.indexOf('_', start);
            if (next < 0) break;
            start = next + 1;
        }
        return false;
    }

    public int commandStart(ServerCommandSource src, String requested) {
        if (phase != Phase.IDLE) {
            src.sendError(Text.literal("A cycle is already running (/lettervanish stop to stop it)."));
            return 0;
        }
        Character forced = null;
        if (requested != null) {
            char c = Character.toLowerCase(requested.charAt(0));
            if (requested.length() != 1 || !availableLetters().contains(c)) {
                src.sendError(Text.literal("Invalid letter (no block has a word starting with that letter)."));
                return 0;
            }
            forced = c;
        }
        enabled = true;
        startCountdown(src.getServer(), forced);
        return 1;
    }

    public int commandConfig(ServerCommandSource src, int seconds) {
        cycleTicks = seconds * 20;
        src.sendFeedback(() -> Text.literal("Letter draw interval set to " + seconds + "s."), true);
        return 1;
    }

    public int commandStop(ServerCommandSource src) {
        if (!enabled) {
            src.sendError(Text.literal("Letter Vanish is already disabled."));
            return 0;
        }
        forceStop(src.getServer());
        src.sendFeedback(() -> Text.literal("Letter Vanish disabled, blocks restored."), true);
        return 1;
    }

    public void forceStop(MinecraftServer server) {
        enabled = false;
        if (phase == Phase.VANISHED) {
            sweeper.beginRestore();
            sweeper.processAll(server, true, this::keep);
        } else if (phase == Phase.RESTORING) {
            sweeper.processAll(server, true, this::keep);
        }
        reset();
        if (bossBar != null) {
            bossBar.setVisible(false);
            bossBar.clearPlayers();
        }
    }

    private char upper() {
        return Character.toUpperCase(letter);
    }

    private void updateBossBar(MinecraftServer server) {
        if (!enabled) {
            if (bossBar != null && bossBar.isVisible()) {
                bossBar.setVisible(false);
                bossBar.clearPlayers();
            }
            return;
        }
        List<ServerPlayerEntity> online = server.getPlayerManager().getPlayerList();
        if (bossBar == null) {
            if (online.isEmpty()) return;
            bossBar = new ServerBossBar(Text.literal("Letter Vanishing"), BossBar.Color.BLUE, BossBar.Style.PROGRESS);
        }
        if (online.isEmpty()) {
            if (bossBar.isVisible()) {
                bossBar.setVisible(false);
                bossBar.clearPlayers();
            }
            return;
        }
        if (!bossBar.isVisible()) bossBar.setVisible(true);
        for (ServerPlayerEntity p : new ArrayList<>(bossBar.getPlayers())) {
            if (!online.contains(p)) bossBar.removePlayer(p);
        }
        for (ServerPlayerEntity p : online) {
            if (!bossBar.getPlayers().contains(p)) bossBar.addPlayer(p);
        }

        Text name;
        float percent;
        BossBar.Color color;
        switch (phase) {
            case IDLE -> {
                int remaining = Math.max(0, cycleTicks - timer);
                name = Text.literal("Next letter in " + clock(remaining)).formatted(Formatting.AQUA);
                percent = (float) remaining / cycleTicks;
                color = BossBar.Color.BLUE;
            }
            case COUNTDOWN -> {
                int remaining = Math.max(0, COUNTDOWN_TICKS - timer);
                if (timer < SPIN_TICKS) {
                    name = Text.literal("Drawing a letter...").formatted(Formatting.YELLOW, Formatting.BOLD);
                } else {
                    name = Text.literal("Letter " + upper() + " — only " + upper() + " blocks stay ("
                            + seconds(remaining) + "s)").formatted(Formatting.YELLOW, Formatting.BOLD);
                }
                percent = (float) remaining / COUNTDOWN_TICKS;
                color = BossBar.Color.YELLOW;
            }
            case VANISHED -> {
                int remaining = Math.max(0, VANISH_TICKS - timer);
                name = Text.literal("Only " + upper() + " blocks are safe — blocks return in "
                        + seconds(remaining) + "s").formatted(Formatting.RED);
                percent = (float) remaining / VANISH_TICKS;
                color = BossBar.Color.RED;
            }
            case RESTORING -> {
                name = Text.literal("Restoring blocks...").formatted(Formatting.GREEN);
                percent = sweeper.restoreTotal() <= 0 ? 1f
                        : 1f - (float) sweeper.remainingLayers() / sweeper.restoreTotal();
                color = BossBar.Color.GREEN;
            }
            default -> {
                name = Text.literal("");
                percent = 0f;
                color = BossBar.Color.WHITE;
            }
        }
        bossBar.setColor(color);
        bossBar.setName(name);
        bossBar.setPercent(percent);
    }

    private static int seconds(int ticks) {
        return (Math.max(0, ticks) + 19) / 20;
    }

    private static String clock(int ticks) {
        int totalSeconds = Math.max(0, ticks) / 20;
        return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }

    private static List<Character> availableLetters() {
        ensureLetters();
        return letters;
    }

    private char pickWeightedLetter() {
        ensureLetters();
        if (weightedLetters.isEmpty()) return 'a';
        int roll = random.nextInt(totalWeight);
        for (LetterEntry entry : weightedLetters) {
            roll -= entry.weight();
            if (roll < 0) return entry.letter();
        }
        return weightedLetters.get(weightedLetters.size() - 1).letter();
    }

    private static Difficulty difficultyFor(char letter) {
        ensureLetters();
        int count = 0;
        for (LetterEntry entry : weightedLetters) {
            if (entry.letter() == letter) {
                count = entry.blockCount();
                break;
            }
        }
        if (count <= 2) return DIFFICULTY_HARD;
        if (count <= RARE_MAX_BLOCKS) return DIFFICULTY_RARE;
        if (count <= 30) return DIFFICULTY_MEDIUM;
        return DIFFICULTY_EASY;
    }

    private static void ensureLetters() {
        if (weightedLetters != null) return;
        TreeMap<Character, Integer> counts = new TreeMap<>();
        for (Block b : Registries.BLOCK) {
            if (b.getDefaultState().isAir()) continue;
            String path = Registries.BLOCK.getId(b).getPath();
            if (path.isEmpty()) continue;
            for (char c = 'a'; c <= 'z'; c++) {
                if (matchesLetter(path, c)) counts.merge(c, 1, Integer::sum);
            }
        }
        List<LetterEntry> entries = new ArrayList<>(counts.size());
        List<Character> chars = new ArrayList<>(counts.size());
        int total = 0;
        for (Map.Entry<Character, Integer> e : counts.entrySet()) {
            int weight = e.getValue() <= RARE_MAX_BLOCKS ? WEIGHT_RARE : WEIGHT_COMMON;
            entries.add(new LetterEntry(e.getKey(), weight, e.getValue()));
            chars.add(e.getKey());
            total += weight;
        }
        weightedLetters = entries;
        letters = chars;
        totalWeight = total;
    }

    private static void actionBar(MinecraftServer server, Text text) {
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            p.sendMessage(text, true);
        }
    }

    private static void chat(MinecraftServer server, Text text) {
        server.getPlayerManager().broadcast(text, false);
    }
}
