package com.magarabul;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public class Isinlan implements ModInitializer {
    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
            dispatcher.register(Commands.literal("isinlan")
                .then(Commands.argument("x", IntegerArgumentType.integer(-29999900, 29999900))
                    .then(Commands.argument("y", IntegerArgumentType.integer(-64, 320))
                        .then(Commands.argument("z", IntegerArgumentType.integer(-29999900, 29999900))
                            .executes(c -> {
                                ServerPlayer player = c.getSource().getPlayerOrException();
                                BlockPos target = new BlockPos(
                                    IntegerArgumentType.getInteger(c, "x"),
                                    IntegerArgumentType.getInteger(c, "y"),
                                    IntegerArgumentType.getInteger(c, "z"));
                                BlockPos safe = safeSpot(player.level(), target);
                                if (safe == null) {
                                    player.sendSystemMessage(Component.literal("§cOrada güvenli bir yer yok."));
                                    return 0;
                                }
                                player.teleportTo(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5);
                                player.resetFallDistance();
                                player.sendSystemMessage(Component.literal("§aIşınlandın!"));
                                return 1;
                            }))))));
    }

    // altı sağlam, iki blok boşluk olan en yakın yer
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
}
