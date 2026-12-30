package xin;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

public final class RegionClient implements ClientModInitializer {
    static final Logger LOGGER = LogUtils.getLogger();
    private static final BigDecimal DEFAULT_RADIUS = BigDecimal.valueOf(8);
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "MC Region Export");
        thread.setDaemon(true);
        return thread;
    });

    private final Set<ChunkPos> loaded = new HashSet<>();
    private ClientLevel trackedLevel;
    private RegionCapture capture;
    private CompletableFuture<RegionOutput> opening;
    private CompletableFuture<Void> writing;
    private RegionOutput output;
    private Path destination;
    private boolean finishing;
    private long nextProgress;

    @Override
    public void onInitializeClient() {
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            track(level);
            loaded.add(chunk.getPos());
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            if (level == trackedLevel) {
                loaded.remove(chunk.getPos());
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
                ClientCommands.literal("getregion")
                        .executes(command -> start(command.getSource(), DEFAULT_RADIUS))
                        .then(ClientCommands.literal("r").then(ClientCommands.argument("radius", StringArgumentType.word())
                                .executes(command -> radius(command.getSource(), StringArgumentType.getString(command, "radius")))))));
    }

    private int radius(FabricClientCommandSource source, String raw) {
        BigDecimal radius;
        try {
            radius = new BigDecimal(raw);
        } catch (NumberFormatException invalid) {
            source.sendFeedback(message("请输入非负数字作为区块半径。"));
            return 0;
        }
        if (radius.signum() < 0) {
            source.sendFeedback(message("半径不能为负数。"));
            return 0;
        }
        return start(source, radius);
    }

    private int start(FabricClientCommandSource source, BigDecimal radius) {
        if (capture != null) {
            source.sendFeedback(message("已有导出正在进行。"));
            return 0;
        }
        Minecraft client = source.getClient();
        ClientLevel level = source.getLevel();
        track(level);
        Vec3 center = source.getPosition();
        RegionBounds bounds = new RegionBounds(center.x(), center.y(), center.z(), radius);
        List<ChunkPos> candidates = new ArrayList<>();
        for (ChunkPos chunk : loaded) {
            int minX = chunk.x() * 16;
            int minZ = chunk.z() * 16;
            if (bounds.intersects(minX, level.getMinY(), minZ, minX + 15, level.getMaxY(), minZ + 15)) {
                candidates.add(chunk);
            }
        }
        candidates.sort(Comparator.comparingInt(ChunkPos::x).thenComparingInt(ChunkPos::z));
        Path path = client.gameDirectory.toPath().resolve("region-exports").resolve(UUID.randomUUID().toString());
        String dimension = level.dimension().identifier().toString();
        try {
            capture = new RegionCapture(client, level, bounds, candidates);
        } catch (RuntimeException failure) {
            LOGGER.error("Could not initialize region capture", failure);
            source.sendFeedback(message("无法启动导出。详情见 Minecraft 日志。"));
            return 0;
        }
        destination = path;
        nextProgress = System.nanoTime() + 500_000_000L;
        opening = CompletableFuture.supplyAsync(() -> {
            try {
                return new RegionOutput(path, dimension, bounds);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, WRITER);
        source.sendFeedback(message("开始导出，半径 " + radius + " 区块，可扫描 " + candidates.size() + " 个区块。未加载区域按空气处理。"));
        return 1;
    }

    private void track(ClientLevel level) {
        if (trackedLevel != level) {
            loaded.clear();
            trackedLevel = level;
        }
    }

    private void tick(Minecraft client) {
        track(client.level);
        if (capture == null) {
            return;
        }
        try {
            if (output == null) {
                if (!opening.isDone()) {
                    return;
                }
                output = opening.join();
            }
            if (writing != null && writing.isDone()) {
                writing.join();
                writing = null;
                if (finishing) {
                    client.gui.chatListener().handleSystemMessage(
                            message("导出完成，已保存 " + capture.blocks + " 个方块" + warning() + "。")
                                    .append(Component.literal("[打开导出文件夹]")
                                            .withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE)
                                            .withStyle(style -> style.withClickEvent(new ClickEvent.OpenFile(destination.toAbsolutePath().toFile())))),
                            false);
                    reset();
                    return;
                }
            }
            if (client.level != capture.level && !finishing) {
                capture.skipRemaining();
            }
            if (writing == null) {
                RegionCapture.Section section = capture.step(System.nanoTime() + 6_000_000L);
                if (section != null) {
                    RegionOutput writer = output;
                    writing = CompletableFuture.runAsync(() -> writeSection(writer, section), WRITER);
                } else if (capture.done()) {
                    finishing = true;
                    post(client, "区块扫描完成，正在封装 Blender 文件。");
                    RegionOutput writer = output;
                    writing = CompletableFuture.runAsync(() -> finish(writer), WRITER);
                }
            }
            if (!finishing && System.nanoTime() >= nextProgress) {
                nextProgress = System.nanoTime() + 750_000_000L;
                post(client, "扫描区块 " + capture.scanned() + "/" + capture.total()
                        + "，已采集 " + capture.blocks + " 个方块" + warning() + "。");
            }
        } catch (CompletionException failure) {
            LOGGER.error("Region export failed", failure.getCause());
            post(client, "写入导出文件失败。详情见 Minecraft 日志。");
            if (output != null) {
                RegionOutput writer = output;
                WRITER.execute(() -> {
                    try {
                        writer.close();
                    } catch (IOException cleanup) {
                        LOGGER.warn("Could not clean temporary export files", cleanup);
                    }
                });
            }
            reset();
        }
    }

    private String warning() {
        return capture.skipped == 0 && capture.renderErrors == 0 && capture.unsupportedModels == 0 ? ""
                : "，按空气跳过 " + capture.skipped + " 个区块或区段，" + capture.renderErrors + " 个渲染异常，" + capture.unsupportedModels + " 个方块实体的渲染内容未完整导出";
    }

    private void reset() {
        capture = null;
        opening = null;
        writing = null;
        output = null;
        finishing = false;
    }

    private static void writeSection(RegionOutput writer, RegionCapture.Section section) {
        try {
            writer.section(section.x, section.y, section.z, section.palette, section.blocks, section.mesh);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void finish(RegionOutput writer) {
        try (writer) {
            writer.finish();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void post(Minecraft client, String text) {
        client.gui.chatListener().handleSystemMessage(message(text), false);
    }

    private static net.minecraft.network.chat.MutableComponent message(String text) {
        return Component.literal("[GetRegion] ").withStyle(ChatFormatting.DARK_AQUA)
                .append(Component.literal(text).withStyle(ChatFormatting.AQUA));
    }
}
