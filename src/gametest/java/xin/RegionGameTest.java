package xin;

import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

public final class RegionGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().adjustSettings(settings -> settings.setAllowCommands(false)).create()) {
            world.getConnection().waitForChunksRender();
            BlockPos center = context.computeOnClient(client -> client.player.blockPosition());
            BlockPos wheat = center.offset(1, 1, 0);
            BlockPos leaves = center.offset(-1, 1, 0);
            BlockPos stairs = center.offset(0, 1, 1);
            BlockPos chest = center.offset(1, 1, -1);
            BlockPos hidden = center.offset(-1, 1, -1);
            world.getServer().runOnServer(server -> {
                var playerList = server.getPlayerList();
                require(!playerList.isOp(new NameAndId(playerList.getPlayers().getFirst().getGameProfile())),
                        "The test player must have no OP permissions");
                ServerLevel level = server.overworld();
                level.setBlock(wheat.below(), Blocks.FARMLAND.defaultBlockState(), Block.UPDATE_CLIENTS);
                level.setBlock(wheat, Blocks.WHEAT.defaultBlockState().setValue(BlockStateProperties.AGE_7, 7), Block.UPDATE_CLIENTS);
                level.setBlock(leaves, Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true)
                        .setValue(BlockStateProperties.WATERLOGGED, true), Block.UPDATE_CLIENTS);
                level.setBlock(stairs, Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST),
                        Block.UPDATE_CLIENTS);
                level.setBlock(chest, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH),
                        Block.UPDATE_CLIENTS);
                level.setBlock(hidden, Blocks.DIAMOND_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
                level.setBlock(center.offset(2, 2, 2), Blocks.GOLD_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
            });
            context.waitFor(client -> client.level.getBlockState(wheat).is(Blocks.WHEAT)
                    && client.level.getBlockState(leaves).is(Blocks.OAK_LEAVES)
                    && client.level.getBlockState(stairs).is(Blocks.OAK_STAIRS)
                    && client.level.getBlockEntity(chest) != null
                    && client.level.getBlockState(hidden).is(Blocks.DIAMOND_BLOCK));

            Path root = context.computeOnClient(client -> client.gameDirectory.toPath().resolve("region-exports"));
            Set<Path> prior = directories(root);
            context.runOnClient(client -> {
                client.level.getChunkSource().drop(new ChunkPos(hidden.getX() >> 4, hidden.getZ() >> 4));
                client.player.connection.sendCommand("getregion r -1");
                client.player.connection.sendCommand("getregion r 0.17");
            });
            context.waitFor(client -> directories(root).stream().filter(path -> !prior.contains(path))
                    .anyMatch(path -> Files.exists(path.resolve("blocks.jsonl.gz"))), 1200);
            context.waitTicks(2);
            Set<Path> current = directories(root);
            current.removeAll(prior);
            require(current.size() == 1, "Negative radius must not start an export");
            Path result = current.iterator().next();
            String states = readStates(result.resolve("blocks.jsonl.gz"));
            require(states.contains("minecraft:air"), "Unknown positions must default to air");
            require(states.contains("minecraft:wheat[age=7]"), "Mature wheat state is missing");
            require(states.contains("waterlogged=true"), "Waterlogged leaves state is missing");
            require(states.contains("minecraft:oak_stairs[facing=east"), "Stair facing is missing");
            require(!states.contains("minecraft:gold_block"), "The corner outside the sphere was collected");
            require(!states.contains("minecraft:diamond_block"), "The dropped chunk must be exported as air");
            require(states.contains("minecraft:chest[facing=south"), "Chest facing is missing");
            checkGeometry(result.resolve("region.glb"));
            System.out.println("REGION_TEST_OUTPUT=" + result.toAbsolutePath());

            Set<Path> beforeDefault = directories(root);
            context.runOnClient(client -> client.player.connection.sendCommand("getregion"));
            context.waitFor(client -> directories(root).stream().filter(path -> !beforeDefault.contains(path))
                    .anyMatch(path -> Files.exists(path.resolve("blocks.jsonl.gz"))), 1800);
            Set<Path> afterDefault = directories(root);
            afterDefault.removeAll(beforeDefault);
            String defaultStates = readStates(afterDefault.iterator().next().resolve("blocks.jsonl.gz"));
            require(defaultStates.contains("\"radiusChunks\":\"8\""), "Default sphere radius must be 8 chunks");
        }
    }

    private static Set<Path> directories(Path root) {
        Set<Path> result = new TreeSet<>();
        if (Files.isDirectory(root)) {
            try (var children = Files.list(root)) {
                children.filter(Files::isDirectory).forEach(result::add);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        return result;
    }

    private static String readStates(Path file) {
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            return String.join("\n", reader.lines().toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void checkGeometry(Path file) {
        try {
            ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
            require(data.getInt() == 0x46546C67 && data.getInt() == 2, "Invalid GLB header");
            require(data.getInt() == data.capacity(), "Invalid GLB size");
            byte[] bytes = new byte[data.getInt()];
            require(data.getInt() == 0x4E4F534A, "Missing JSON chunk");
            data.get(bytes);
            var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String materials = json.getAsJsonArray("materials").toString();
            require(materials.contains("wheat_stage7"), "Mature wheat texture is missing");
            require(materials.contains("oak_leaves"), "Leaf model is missing");
            require(materials.contains("water_still") || materials.contains("water_flow"), "Waterlogged fluid mesh is missing");
            require(materials.contains("oak_planks"), "Stair model is missing");
            require(materials.contains("entity/chest/"), "Chest block-entity mesh is missing");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) {
            throw new AssertionError(failure);
        }
    }
}
