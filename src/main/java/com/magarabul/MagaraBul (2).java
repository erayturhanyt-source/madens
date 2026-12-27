package com.magarabul;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Options;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.level.Level;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.Block;

public class MagaraBul implements ClientModInitializer {
    private static final int STEP = 2;          // her 2 blokta bir örnek
    private static final int MIN_BLOKS = 4000;  // "büyük mağara" sınırı

    private static final class Cave {
        final int size;
        final BlockPos pos;
        int diamonds;
        BlockPos diamondPos;
        Cave(int size, BlockPos pos) { this.size = size; this.pos = pos; }
    }

    private static final List<BlockPos> lastTargets = new ArrayList<>(); // son listedeki yerler

    private Runnable fpsRestore = null; // null ise FPS modu kapalı

    private int fpsTicks = 0;
    private int maxRender = 8;

    private boolean autoMine = false;

    private record Ore(BlockPos pos, int color) {}

    private boolean showOres = false;
    private int ticks = 0;
    private List<Ore> ores = new ArrayList<>();

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (showOres && ticks++ % 40 == 0) findOres(mc); // 2 saniyede bir tara
        });
        // FPS modu açıkken 10 saniyede bir görüş mesafesini FPS'e göre ayarla
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (fpsRestore == null || mc.level == null) { fpsTicks = 0; return; }
            if (++fpsTicks < 200) return;
            fpsTicks = 0;
            if (!mc.isWindowActive()) return;

            int fps = mc.getFps();
            int now = mc.options.renderDistance().get();
            if (fps < 60 && now > 5) mc.options.renderDistance().set(now - 1);
            else if (fps > 120 && now < maxRender) mc.options.renderDistance().set(now + 1);
        });

        // K tuşu: otomatik kazma aç/kapat
        KeyMapping mineKey = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("Otomatik kazma", InputConstants.KEY_K, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (mineKey.consumeClick()) {
                autoMine = !autoMine;
                if (!autoMine) mc.options.keyAttack.setDown(false);
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal(autoMine ? "§aOtomatik kazma açık" : "§cOtomatik kazma kapalı"));
                }
            }
            if (mc.level == null) autoMine = false; // dünyadan çıkınca kapansın
            if (autoMine) mc.options.keyAttack.setDown(true);
        });

        LevelRenderEvents.BEFORE_GIZMOS.register(context -> {
            if (!showOres) return;
            for (Ore ore : ores) {
                Gizmos.cuboid(new AABB(ore.pos()), GizmoStyle.stroke(ore.color())).setAlwaysOnTop();
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> {
            dispatcher.register(ClientCommands.literal("git")
                // /git 1 -> son listedeki 1. yer
                .then(ClientCommands.argument("x", IntegerArgumentType.integer())
                    .executes(c -> {
                        int n = IntegerArgumentType.getInteger(c, "x");
                        if (n < 1 || n > lastTargets.size()) {
                            c.getSource().sendFeedback(Component.literal("Önce /magara veya /elmas yaz, sonra listedeki numarayı kullan."));
                            return 0;
                        }
                        return teleport(c.getSource(), lastTargets.get(n - 1));
                    })
                    // /git x y z -> koordinata
                    .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                        .then(ClientCommands.argument("z", IntegerArgumentType.integer())
                            .executes(c -> teleport(c.getSource(), new BlockPos(
                                IntegerArgumentType.getInteger(c, "x"),
                                IntegerArgumentType.getInteger(c, "y"),
                                IntegerArgumentType.getInteger(c, "z"))))))));
            dispatcher.register(ClientCommands.literal("fps").executes(c -> {
                toggleFps(c.getSource());
                return 1;
            }));
            dispatcher.register(ClientCommands.literal("maden").executes(c -> {
                showOres = !showOres;
                ticks = 0;
                ores = new ArrayList<>();
                c.getSource().sendFeedback(Component.literal(showOres ? "§aMadenler gösteriliyor" : "§cMadenler gizlendi"));
                return 1;
            }));
            for (String name : new String[] {"magara", "elmas"}) {
                boolean diamond = name.equals("elmas");
                dispatcher.register(ClientCommands.literal(name)
                    .executes(c -> scan(c.getSource(), 6, diamond))
                    .then(ClientCommands.argument("chunk", IntegerArgumentType.integer(1, 10))
                        .executes(c -> scan(c.getSource(), IntegerArgumentType.getInteger(c, "chunk"), diamond))));
            }
        });
    }

    private static int scan(FabricClientCommandSource source, int radius, boolean diamond) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return 0;

        BlockPos me = mc.player.blockPosition();
        int x0 = ((me.getX() >> 4) - radius) << 4;
        int z0 = ((me.getZ() >> 4) - radius) << 4;
        int y0 = level.getMinY();
        int w = (radius * 2 + 1) * 16 / STEP;
        int h = (200 - y0) / STEP;

        BitSet air = new BitSet(w * w * h);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();

        for (int i = 0; i < w; i++) {
            for (int k = 0; k < w; k++) {
                int x = x0 + i * STEP, z = z0 + k * STEP;
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) continue;
                // yüzeyin 10 blok altına kadar bak, gökyüzü mağara sayılmasın
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 10;
                for (int j = 0; j < h && y0 + j * STEP < top; j++) {
                    if (level.getBlockState(p.set(x, y0 + j * STEP, z)).isAir()) {
                        air.set((j * w + k) * w + i);
                    }
                }
            }
        }

        List<Cave> caves = new ArrayList<>();
        HashMap<Integer, Cave> cells = new HashMap<>(); // hava noktası -> mağara
        int[] queue = new int[1024];
        for (int start = air.nextSetBit(0); start >= 0; start = air.nextSetBit(start + 1)) {
            int head = 0, tail = 0;
            queue[tail++] = start;
            air.clear(start);
            long sx = 0, sy = 0, sz = 0;

            while (head < tail) {
                int n = queue[head++];
                int i = n % w, k = (n / w) % w, j = n / (w * w);
                sx += i; sy += j; sz += k;
                int[] next = {
                    i > 0 ? n - 1 : -1, i < w - 1 ? n + 1 : -1,
                    k > 0 ? n - w : -1, k < w - 1 ? n + w : -1,
                    j > 0 ? n - w * w : -1, j < h - 1 ? n + w * w : -1
                };
                for (int m : next) {
                    if (m >= 0 && air.get(m)) {
                        air.clear(m);
                        if (tail == queue.length) queue = Arrays.copyOf(queue, tail * 2);
                        queue[tail++] = m;
                    }
                }
            }

            int size = tail * STEP * STEP * STEP;
            if (size < MIN_BLOKS) continue;

            // merkeze en yakın gerçek hava noktasını seç
            double cx = (double) sx / tail, cy = (double) sy / tail, cz = (double) sz / tail;
            double best = Double.MAX_VALUE;
            BlockPos point = me;
            for (int q = 0; q < tail; q++) {
                int n = queue[q];
                int i = n % w, k = (n / w) % w, j = n / (w * w);
                double d = (i - cx) * (i - cx) + (j - cy) * (j - cy) + (k - cz) * (k - cz);
                if (d < best) {
                    best = d;
                    point = new BlockPos(x0 + i * STEP, y0 + j * STEP, z0 + k * STEP);
                }
            }
            Cave cave = new Cave(size, point);
            caves.add(cave);
            if (diamond) {
                for (int q = 0; q < tail; q++) cells.put(queue[q], cave);
            }
        }

        if (diamond) {
            findDiamonds(level, cells, x0, y0, z0, w, h);
            caves.removeIf(c -> c.diamonds == 0);
        }

        if (caves.isEmpty()) {
            source.sendFeedback(Component.literal(diamond ? "Yakında elmaslı büyük mağara yok. Biraz ilerleyip tekrar dene."
                        : "Yakında büyük mağara yok. Biraz ilerleyip tekrar dene."));
            return 0;
        }

        caves.sort(Comparator.<Cave>comparingInt(c -> diamond ? c.diamonds : c.size).reversed());
        lastTargets.clear();
        source.sendFeedback(Component.literal(diamond ? "§bElmaslı mağaralar (koordinat elmasın yeri):" : "§aBulunan büyük mağaralar:"));
        for (int n = 0; n < Math.min(5, caves.size()); n++) {
            Cave c = caves.get(n);
            BlockPos t = diamond ? c.diamondPos : c.pos;
            lastTargets.add(t);
            int dx = t.getX() - me.getX();
            int dz = t.getZ() - me.getZ();
            String dir = (dz < 0 ? "kuzey " : "güney ") + Math.abs(dz) + ", "
                       + (dx > 0 ? "doğu " : "batı ") + Math.abs(dx);
            source.sendFeedback(Component.literal(
                (n + 1) + ") §eX " + t.getX() + " Y " + t.getY() + " Z " + t.getZ()
                + "§r  ~" + c.size + " blok" + (diamond ? ", §b" + c.diamonds + " elmas§r" : "") + "  (" + dir + ")"));
        }
        return 1;
    }

    // mağara duvarında açıkta duran elmasları say (elmas sadece Y 16 altında çıkar)
    private static void findDiamonds(ClientLevel level, HashMap<Integer, Cave> cells,
                                     int x0, int y0, int z0, int w, int h) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + w * STEP; x++) {
            for (int z = z0; z < z0 + w * STEP; z++) {
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) continue;
                for (int y = y0; y <= 16; y++) {
                    BlockState state = level.getBlockState(p.set(x, y, z));
                    if (!state.is(Blocks.DIAMOND_ORE) && !state.is(Blocks.DEEPSLATE_DIAMOND_ORE)) continue;

                    BlockPos ore = p.immutable();
                    for (Direction d : Direction.values()) {
                        BlockPos side = ore.relative(d);
                        if (!level.getBlockState(side).isAir()) continue;
                        Cave cave = nearCave(cells, side, x0, y0, z0, w, h);
                        if (cave != null) {
                            cave.diamonds++;
                            cave.diamondPos = ore;
                            break;
                        }
                    }
                }
            }
        }
    }

    private static Cave nearCave(HashMap<Integer, Cave> cells, BlockPos pos,
                                 int x0, int y0, int z0, int w, int h) {
        int i = (pos.getX() - x0) / STEP, j = (pos.getY() - y0) / STEP, k = (pos.getZ() - z0) / STEP;
        for (int a = i - 1; a <= i + 1; a++)
            for (int b = j - 1; b <= j + 1; b++)
                for (int c = k - 1; c <= k + 1; c++) {
                    if (a < 0 || b < 0 || c < 0 || a >= w || b >= h || c >= w) continue;
                    Cave cave = cells.get((b * w + c) * w + a);
                    if (cave != null) return cave;
                }
        return null;
    }

    private void findOres(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return;

        BlockPos me = mc.player.blockPosition();
        List<Ore> found = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(me.offset(-32, -32, -32), me.offset(32, 32, 32))) {
            int color = oreColor(level.getBlockState(p).getBlock());
            if (color != 0) found.add(new Ore(p.immutable(), color));
        }
        // kasmasın diye en yakın 500 tanesi
        found.sort(Comparator.comparingDouble((Ore o) -> o.pos().distSqr(me)));
        ores = found.size() > 500 ? new ArrayList<>(found.subList(0, 500)) : found;
    }

    private static int oreColor(Block b) {
        if (b == Blocks.DIAMOND_ORE || b == Blocks.DEEPSLATE_DIAMOND_ORE) return 0xFF33FFFF;
        if (b == Blocks.IRON_ORE || b == Blocks.DEEPSLATE_IRON_ORE) return 0xFFFFB38A;
        if (b == Blocks.GOLD_ORE || b == Blocks.DEEPSLATE_GOLD_ORE) return 0xFFFFD700;
        if (b == Blocks.COAL_ORE || b == Blocks.DEEPSLATE_COAL_ORE) return 0xFF777777;
        if (b == Blocks.COPPER_ORE || b == Blocks.DEEPSLATE_COPPER_ORE) return 0xFFFF7F27;
        if (b == Blocks.REDSTONE_ORE || b == Blocks.DEEPSLATE_REDSTONE_ORE) return 0xFFFF2222;
        if (b == Blocks.LAPIS_ORE || b == Blocks.DEEPSLATE_LAPIS_ORE) return 0xFF3355FF;
        if (b == Blocks.EMERALD_ORE || b == Blocks.DEEPSLATE_EMERALD_ORE) return 0xFF22FF55;
        if (b == Blocks.ANCIENT_DEBRIS) return 0xFFAA55FF;
        return 0;
    }

    // tek oyunculuda direkt, sunucuda /tp komutuyla (yetki gerekir)
    private static int teleport(FabricClientCommandSource source, BlockPos target) {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (mc.player == null || mc.level == null) return 0;
        if (server == null) {
            BlockPos safe = safeSpot(mc.level, target);
            if (safe == null) {
                source.sendFeedback(Component.literal("§cGüvenli yer bulamadım ya da orası çok uzak (yüklenmemiş)."));
                return 0;
            }
            mc.player.connection.sendCommand("tp @s " + (safe.getX() + 0.5) + " " + safe.getY() + " " + (safe.getZ() + 0.5));
            return 1;
        }
        var id = mc.player.getUUID();
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) return;
            BlockPos safe = safeSpot(player.level(), target);
            if (safe != null) {
                player.teleportTo(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5);
                player.resetFallDistance();
            }
            String msg = safe != null ? "§aIşınlandın!" : "§cOrada güvenli bir yer bulamadım.";
            mc.execute(() -> source.sendFeedback(Component.literal(msg)));
        });
        return 1;
    }

    // hedefe en yakın, altı sağlam ve iki blok boşluğu olan yer (lav ve suya atmaz)
    private static BlockPos safeSpot(Level level, BlockPos target) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(target.offset(-4, -60, -4), target.offset(4, 5, 4))) {
            double dist = p.distSqr(target);
            if (dist >= bestDist) continue;
            BlockState floor = level.getBlockState(p.below());
            if (floor.isAir() || !floor.getFluidState().isEmpty() || floor.is(Blocks.MAGMA_BLOCK)) continue;
            if (!level.getBlockState(p).isAir() || !level.getBlockState(p.above()).isAir()) continue;
            best = p.immutable();
            bestDist = dist;
        }
        return best;
    }

    private void toggleFps(FabricClientCommandSource source) {
        Options o = Minecraft.getInstance().options;
        if (fpsRestore != null) {
            fpsRestore.run();
            fpsRestore = null;
            o.save();
            source.sendFeedback(Component.literal("§cFPS modu kapandı, eski ayarların geri geldi."));
            return;
        }

        // önce eski ayarları sakla
        var render = o.renderDistance().get();
        var sim = o.simulationDistance().get();
        var entity = o.entityDistanceScaling().get();
        var shadows = o.entityShadows().get();
        var particles = o.particles().get();
        var clouds = o.cloudStatus().get();
        var blend = o.biomeBlendRadius().get();
        var vsync = o.enableVsync().get();
        var limit = o.framerateLimit().get();
        fpsRestore = () -> {
            o.renderDistance().set(render);
            o.simulationDistance().set(sim);
            o.entityDistanceScaling().set(entity);
            o.entityShadows().set(shadows);
            o.particles().set(particles);
            o.cloudStatus().set(clouds);
            o.biomeBlendRadius().set(blend);
            o.enableVsync().set(vsync);
            o.framerateLimit().set(limit);
        };

        maxRender = Math.min(render, 12);
        o.renderDistance().set(Math.min(render, 8));
        o.simulationDistance().set(Math.min(sim, 5));
        o.entityDistanceScaling().set(0.75);
        o.entityShadows().set(false);
        o.particles().set(ParticleStatus.MINIMAL);
        o.cloudStatus().set(CloudStatus.OFF);
        o.biomeBlendRadius().set(0);
        o.enableVsync().set(false);
        o.framerateLimit().set(260); // 260 = sınırsız
        o.save();
        source.sendFeedback(Component.literal("§aFPS modu açık! Kapatmak için tekrar /fps"));
    }
}
