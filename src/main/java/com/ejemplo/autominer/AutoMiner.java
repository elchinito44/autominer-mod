package com.ejemplo.autominer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

public class AutoMiner implements ModInitializer {
    // Ajustes
    private static final int BLOQUES_POR_TICK = 4;       // 20 ticks = 1 segundo
    private static final int REVISADOS_POR_TICK = 500;
    private static final int CAPAS_SI_ES_PLANO = 5;      // si ambas esquinas tienen la misma altura
    private static final long VOLUMEN_MAXIMO = 100_000;

    private record Esquina(ServerLevel level, BlockPos pos) {}

    private static class Trabajo {
        ServerLevel level;
        int minX, minY, minZ, maxX, maxZ;
        int x, y, z;
    }

    private final Map<UUID, Esquina> esquinas = new HashMap<>();
    private final Map<UUID, Trabajo> trabajos = new HashMap<>();

    @Override
    public void onInitialize() {
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (hand != InteractionHand.MAIN_HAND || player.isSpectator()
                    || !player.getItemInHand(hand).is(Items.GOLDEN_HOE)) {
                return InteractionResult.PASS;
            }
            if (world instanceof ServerLevel level && player instanceof ServerPlayer sp) {
                marcar(sp, level, hit.getBlockPos().immutable());
            }
            return InteractionResult.SUCCESS;
        });

        ServerTickEvents.END_SERVER_TICK.register(this::tick);

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            esquinas.clear();
            trabajos.clear();
        });
    }

    private void marcar(ServerPlayer player, ServerLevel level, BlockPos pos) {
        UUID id = player.getUUID();

        if (player.isShiftKeyDown()) {
            esquinas.remove(id);
            trabajos.remove(id);
            decir(player, "Minado detenido y selección borrada.");
            return;
        }

        Esquina primera = esquinas.get(id);
        if (primera == null || primera.level() != level) {
            esquinas.put(id, new Esquina(level, pos));
            decir(player, "Esquina 1: " + pos.toShortString());
            return;
        }
        esquinas.remove(id);

        BlockPos a = primera.pos();
        Trabajo t = new Trabajo();
        t.level = level;
        t.minX = Math.min(a.getX(), pos.getX());
        t.maxX = Math.max(a.getX(), pos.getX());
        t.minZ = Math.min(a.getZ(), pos.getZ());
        t.maxZ = Math.max(a.getZ(), pos.getZ());
        int maxY = Math.max(a.getY(), pos.getY());
        t.minY = a.getY() == pos.getY() ? maxY - CAPAS_SI_ES_PLANO + 1 : Math.min(a.getY(), pos.getY());

        long volumen = (long) (t.maxX - t.minX + 1) * (maxY - t.minY + 1) * (t.maxZ - t.minZ + 1);
        if (volumen > VOLUMEN_MAXIMO) {
            decir(player, "Área demasiado grande: " + volumen + " bloques.");
            return;
        }

        t.x = t.minX;
        t.y = maxY;   // se mina de arriba hacia abajo
        t.z = t.minZ;
        trabajos.put(id, t);
        decir(player, "Esquina 2: " + pos.toShortString() + ". Minando " + volumen + " bloques.");
    }

    private void tick(MinecraftServer server) {
        var iterador = trabajos.entrySet().iterator();
        while (iterador.hasNext()) {
            var entrada = iterador.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entrada.getKey());
            Trabajo t = entrada.getValue();
            // En pausa si el jugador no está, murió o cambió de dimensión
            if (player == null || !player.isAlive() || player.level() != t.level) {
                continue;
            }

            int minados = 0;
            for (int i = 0; i < REVISADOS_POR_TICK && minados < BLOQUES_POR_TICK; i++) {
                if (t.y < t.minY) {
                    decir(player, "¡Minado terminado!");
                    iterador.remove();
                    break;
                }
                BlockPos pos = new BlockPos(t.x, t.y, t.z);
                // Si el chunk no está cargado, espera
                if (!t.level.isLoaded(pos)) {
                    break;
                }
                if (minar(player, t.level, pos)) {
                    minados++;
                }
                avanzar(t);
            }
        }
    }

    private boolean minar(ServerPlayer player, ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        // Salta aire, líquidos, bloques irrompibles y cofres/hornos/etc.
        if (state.isAir() || state.getBlock() instanceof LiquidBlock || state.hasBlockEntity()
                || state.getDestroySpeed(level, pos) < 0 || !level.mayInteract(player, pos)) {
            return false;
        }
        ItemStack pico = new ItemStack(Items.NETHERITE_PICKAXE);
        var drops = Block.getDrops(state, level, pos, null, player, pico);
        if (!level.destroyBlock(pos, false, player)) {
            return false;
        }
        for (ItemStack drop : drops) {
            player.getInventory().add(drop);
            if (!drop.isEmpty()) {
                                Block.popResource(level, player.blockPosition(), drop);   // inventario lleno
            }
        }
        return true;
    }

    private void avanzar(Trabajo t) {
        if (++t.x > t.maxX) {
            t.x = t.minX;
            if (++t.z > t.maxZ) {
                t.z = t.minZ;
                t.y--;
            }
        }
    }

    private void decir(ServerPlayer player, String mensaje) {
        player.sendSystemMessage(Component.literal("[AutoMiner] " + mensaje));
    }
}
