package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side fake non-tile functional block patterns.
 *
 * This service does NOT search the world for real rails/redstone. It generates
 * realistic-looking fake rail/redstone/piston/light/button/bookshelf layouts
 * around the player so ESP users see many base-like non-tile targets. Pattern
 * math is produced off the main thread; the main thread only validates a small
 * number of candidates and sends block changes.
 */
public final class NonTileDecoyService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final BlockEntityMaskService blockEntityMaskService;
    private final DecoyBlockService decoyBlockService;

    private final Map<UUID, Map<BlockKey, Material>> decoysByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Queue<PlannedBlock>> pendingPlansByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicBoolean> planningByPlayer = new ConcurrentHashMap<>();

    public NonTileDecoyService(
            Plugin plugin,
            AntiPieConfig config,
            BlockEntityMaskService blockEntityMaskService,
            DecoyBlockService decoyBlockService
    ) {
        this.plugin = plugin;
        this.config = config;
        this.blockEntityMaskService = blockEntityMaskService;
        this.decoyBlockService = decoyBlockService;
    }

    public boolean shouldAffect(Player player) {
        return player != null
                && player.isOnline()
                && config.enabled()
                && config.nonTileDecoyEnabled()
                && config.worldAllowed(player.getWorld())
                && !player.hasPermission(config.bypassPermission())
                && !config.nonTileDecoyFakeMaterials().isEmpty()
                && config.nonTileDecoyMaxBlocksPerPlayer() > 0;
    }

    public void scan(Player player) {
        if (!shouldAffect(player)) {
            revealAllFor(player);
            return;
        }

        Map<BlockKey, Material> decoys = decoysByPlayer.computeIfAbsent(
                player.getUniqueId(), ignored -> new ConcurrentHashMap<>()
        );

        pruneInvalidDecoys(player, decoys);
        trimToMax(player, decoys);
        applyPendingPlans(player, decoys);

        if (decoys.size() < config.nonTileDecoyTargetBlocksPerPlayer()) {
            requestAsyncPlan(player);
        }
    }

    private void pruneInvalidDecoys(Player player, Map<BlockKey, Material> decoys) {
        if (decoys.isEmpty()) return;

        World world = player.getWorld();
        UUID worldId = world.getUID();
        Iterator<BlockKey> iterator = decoys.keySet().iterator();
        while (iterator.hasNext()) {
            BlockKey key = iterator.next();
            if (!worldId.equals(key.worldId())) {
                iterator.remove();
                continue;
            }

            Block block = key.toLocation(world).getBlock();
            if (!isValidExistingDecoy(player, block)) {
                safeReveal(player, block);
                iterator.remove();
            }
        }
    }

    private void trimToMax(Player player, Map<BlockKey, Material> decoys) {
        int max = config.nonTileDecoyMaxBlocksPerPlayer();
        if (decoys.size() <= max) return;

        World world = player.getWorld();
        Iterator<BlockKey> iterator = decoys.keySet().iterator();
        while (decoys.size() > max && iterator.hasNext()) {
            BlockKey key = iterator.next();
            if (world.getUID().equals(key.worldId())) {
                safeReveal(player, key.toLocation(world).getBlock());
            }
            iterator.remove();
        }
    }

    private void applyPendingPlans(Player player, Map<BlockKey, Material> decoys) {
        Queue<PlannedBlock> queue = pendingPlansByPlayer.get(player.getUniqueId());
        if (queue == null || queue.isEmpty()) return;

        World world = player.getWorld();
        UUID worldId = world.getUID();
        int applied = 0;
        int attempts = 0;
        int maxApply = config.nonTileDecoyMaxBlocksAppliedPerScan();
        int maxAttempts = Math.max(maxApply * 4, maxApply);

        while (applied < maxApply
                && attempts < maxAttempts
                && decoys.size() < config.nonTileDecoyTargetBlocksPerPlayer()) {
            PlannedBlock planned = queue.poll();
            if (planned == null) break;
            attempts++;

            if (!worldId.equals(planned.worldId())) continue;
            if (planned.y() < world.getMinHeight() || planned.y() >= world.getMaxHeight()) continue;
            if (!world.isChunkLoaded(planned.x() >> 4, planned.z() >> 4)) continue;

            Block block = world.getBlockAt(planned.x(), planned.y(), planned.z());
            BlockKey key = BlockKey.of(block);
            if (decoys.containsKey(key)) continue;
            if (!isValidNewDecoy(player, block)) continue;

            player.sendBlockChange(block.getLocation(), planned.material().createBlockData());
            decoys.put(key, planned.material());
            applied++;
        }

        if (queue.isEmpty()) {
            pendingPlansByPlayer.remove(player.getUniqueId(), queue);
        }
    }

    private void requestAsyncPlan(Player player) {
        UUID playerId = player.getUniqueId();
        AtomicBoolean planning = planningByPlayer.computeIfAbsent(playerId, ignored -> new AtomicBoolean(false));
        if (!planning.compareAndSet(false, true)) return;

        Location loc = player.getLocation();
        UUID worldId = player.getWorld().getUID();
        PlanRequest request = new PlanRequest(
                playerId,
                worldId,
                loc.getBlockX(),
                loc.getBlockY(),
                loc.getBlockZ(),
                config.nonTileDecoyNewGroupsPerScan(),
                config.nonTileDecoyGroupMinBlocks(),
                config.nonTileDecoyGroupMaxBlocks(),
                config.nonTileDecoyMinDistance(),
                config.nonTileDecoyMaxDistance(),
                config.nonTileDecoyMinYOffset(),
                config.nonTileDecoyMaxYOffset(),
                List.copyOf(config.nonTileDecoyFakeMaterials())
        );

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                List<PlannedBlock> plan = generatePlan(request);
                if (!plan.isEmpty()) {
                    pendingPlansByPlayer.computeIfAbsent(playerId, ignored -> new ConcurrentLinkedQueue<>()).addAll(plan);
                }
            } finally {
                planning.set(false);
            }
        });
    }

    private List<PlannedBlock> generatePlan(PlanRequest request) {
        List<PlannedBlock> result = new ArrayList<>();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int groups = Math.max(0, request.groups());

        for (int group = 0; group < groups; group++) {
            PatternType pattern = PatternType.random(random, request.materials());
            int length = random.nextInt(request.minBlocks(), request.maxBlocks() + 1);
            Anchor anchor = randomAnchor(request, random);
            Direction direction = Direction.randomHorizontal(random);

            switch (pattern) {
                case LINE -> addLine(result, request, anchor, direction, length, random);
                case PARALLEL_LINES -> addParallelLines(result, request, anchor, direction, length, random);
                case L_SHAPE -> addLShape(result, request, anchor, direction, length, random);
                case GRID -> addGrid(result, request, anchor, direction, length, random);
                case WALL_FACE -> addWallFace(result, request, anchor, direction, length, random);
                case RAIL_STATION -> addRailStation(result, request, anchor, direction, length, random);
                case RAIL_JUNCTION -> addRailJunction(result, request, anchor, direction, length, random);
                case REDSTONE_BUS -> addRedstoneBus(result, request, anchor, direction, length, random);
                case REDSTONE_CONTROL_PANEL -> addRedstoneControlPanel(result, request, anchor, direction, length, random);
                case PISTON_DOOR -> addPistonDoor(result, request, anchor, direction, length, random);
                case OBSERVER_CLOCK -> addObserverClock(result, request, anchor, direction, length, random);
                case SCULK_SENSOR_ARRAY -> addSculkSensorArray(result, request, anchor, direction, length, random);
                case LIGHTING_CLUSTER -> addLightingCluster(result, request, anchor, direction, length, random);
                case BUTTON_PANEL -> addButtonPanel(result, request, anchor, direction, length, random);
                case LIBRARY_WALL -> addLibraryWall(result, request, anchor, direction, length, random);
                case SOUL_MAGMA_PAD -> addSoulMagmaPad(result, request, anchor, direction, length, random);
                case MIXED_BASE_ROOM -> addMixedBaseRoom(result, request, anchor, direction, length, random);
            }
        }
        return result;
    }

    private Anchor randomAnchor(PlanRequest request, ThreadLocalRandom random) {
        double min = request.minDistance();
        double max = Math.max(min + 1.0D, request.maxDistance());
        double radiusSquared = min * min + random.nextDouble() * (max * max - min * min);
        double radius = Math.sqrt(radiusSquared);
        double angle = random.nextDouble(Math.PI * 2.0D);

        int x = (int) Math.floor(request.playerX() + Math.cos(angle) * radius);
        int z = (int) Math.floor(request.playerZ() + Math.sin(angle) * radius);
        int y = request.playerY() + random.nextInt(request.minYOffset(), request.maxYOffset() + 1);
        return new Anchor(x, y, z);
    }

    private void addLine(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                         int length, ThreadLocalRandom random) {
        MaterialTheme theme = MaterialTheme.randomBasic(random, request.materials());
        for (int i = 0; i < length; i++) {
            add(out, request, anchor.x() + dir.dx() * i, anchor.y(), anchor.z() + dir.dz() * i,
                    theme.pick(i, random, request.materials()));
        }
    }

    private void addParallelLines(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                  int length, ThreadLocalRandom random) {
        MaterialTheme theme = MaterialTheme.randomBasic(random, request.materials());
        Direction side = dir.left();
        int lines = 2 + random.nextInt(2);
        for (int l = 0; l < lines; l++) {
            int sx = side.dx() * l * 2;
            int sz = side.dz() * l * 2;
            for (int i = 0; i < length; i++) {
                add(out, request, anchor.x() + sx + dir.dx() * i, anchor.y(), anchor.z() + sz + dir.dz() * i,
                        theme.pick(i + l, random, request.materials()));
            }
        }
    }

    private void addLShape(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                           int length, ThreadLocalRandom random) {
        MaterialTheme theme = MaterialTheme.randomBasic(random, request.materials());
        int first = Math.max(3, length / 2);
        Direction turn = random.nextBoolean() ? dir.left() : dir.right();
        for (int i = 0; i < first; i++) {
            add(out, request, anchor.x() + dir.dx() * i, anchor.y(), anchor.z() + dir.dz() * i,
                    theme.pick(i, random, request.materials()));
        }
        int cornerX = anchor.x() + dir.dx() * (first - 1);
        int cornerZ = anchor.z() + dir.dz() * (first - 1);
        for (int i = 1; i < length - first + 1; i++) {
            add(out, request, cornerX + turn.dx() * i, anchor.y(), cornerZ + turn.dz() * i,
                    theme.pick(i, random, request.materials()));
        }
    }

    private void addGrid(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                         int length, ThreadLocalRandom random) {
        MaterialTheme theme = random.nextBoolean() ? MaterialTheme.REDSTONE : MaterialTheme.LIGHTING;
        Direction side = dir.left();
        int width = Math.max(3, Math.min(7, length / 3));
        int depth = Math.max(3, Math.min(8, length / Math.max(1, width)));
        for (int w = 0; w < width; w++) {
            for (int d = 0; d < depth; d++) {
                if (w % 2 == 0 || d % 2 == 0 || random.nextInt(5) == 0) {
                    int x = anchor.x() + side.dx() * w + dir.dx() * d;
                    int z = anchor.z() + side.dz() * w + dir.dz() * d;
                    add(out, request, x, anchor.y(), z, theme.pick(w + d, random, request.materials()));
                }
            }
        }
    }

    private void addWallFace(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                             int length, ThreadLocalRandom random) {
        MaterialTheme theme = random.nextBoolean() ? MaterialTheme.PISTON : MaterialTheme.BUTTONS;
        Direction side = dir.left();
        int width = Math.max(3, Math.min(8, length / 2));
        int height = Math.max(2, Math.min(5, length / Math.max(1, width)));
        for (int w = 0; w < width; w++) {
            for (int h = 0; h < height; h++) {
                int x = anchor.x() + side.dx() * w;
                int y = anchor.y() + h;
                int z = anchor.z() + side.dz() * w;
                add(out, request, x, y, z, theme.pick(w + h, random, request.materials()));
            }
        }
    }

    private void addRailStation(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int trackLength = Math.max(8, length);
        int tracks = 2 + random.nextInt(2);

        for (int t = 0; t < tracks; t++) {
            int sx = side.dx() * t * 2;
            int sz = side.dz() * t * 2;
            for (int i = 0; i < trackLength; i++) {
                Material rail = pickRailMaterial(i, random, request.materials());
                add(out, request, anchor.x() + sx + dir.dx() * i, anchor.y(), anchor.z() + sz + dir.dz() * i, rail);

                // Occasional control/lighting blocks along the side make the pattern
                // look more like a player rail station than random rails.
                if (i % 5 == 0) {
                    add(out, request,
                            anchor.x() + sx + dir.dx() * i + side.dx(), anchor.y(), anchor.z() + sz + dir.dz() * i + side.dz(),
                            pickAllowed(request.materials(), random, Material.STONE_BUTTON, Material.OAK_BUTTON, Material.REDSTONE_TORCH, Material.GLOWSTONE, Material.SEA_LANTERN));
                }
            }
        }
    }

    private void addRailJunction(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                 int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int arm = Math.max(4, Math.min(10, length / 2));
        for (int i = -arm; i <= arm; i++) {
            add(out, request, anchor.x() + dir.dx() * i, anchor.y(), anchor.z() + dir.dz() * i,
                    pickRailMaterial(i + arm, random, request.materials()));
            add(out, request, anchor.x() + side.dx() * i, anchor.y(), anchor.z() + side.dz() * i,
                    pickRailMaterial(i + arm + 1, random, request.materials()));
        }
        add(out, request, anchor.x() + side.dx(), anchor.y(), anchor.z() + side.dz(),
                pickAllowed(request.materials(), random, Material.DETECTOR_RAIL, Material.POWERED_RAIL));
        add(out, request, anchor.x() - side.dx(), anchor.y(), anchor.z() - side.dz(),
                pickAllowed(request.materials(), random, Material.REDSTONE_TORCH, Material.STONE_BUTTON, Material.TARGET));
    }

    private void addRedstoneBus(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int lines = 2 + random.nextInt(3);
        for (int l = 0; l < lines; l++) {
            int sx = side.dx() * l * 2;
            int sz = side.dz() * l * 2;
            for (int i = 0; i < length; i++) {
                Material material = switch (i % 9) {
                    case 0 -> pickAllowed(request.materials(), random, Material.REPEATER, Material.COMPARATOR);
                    case 4 -> pickAllowed(request.materials(), random, Material.TARGET, Material.CALIBRATED_SCULK_SENSOR, Material.SCULK_SENSOR);
                    default -> pickAllowed(request.materials(), random, Material.REDSTONE_WIRE);
                };
                add(out, request, anchor.x() + sx + dir.dx() * i, anchor.y(), anchor.z() + sz + dir.dz() * i, material);
            }
        }
    }

    private void addRedstoneControlPanel(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                         int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int width = Math.max(4, Math.min(8, length / 2));
        int depth = 3 + random.nextInt(3);
        for (int w = 0; w < width; w++) {
            for (int d = 0; d < depth; d++) {
                Material material;
                if (d == 0) material = pickButtonMaterial(random, request.materials());
                else if (d == 1) material = pickAllowed(request.materials(), random, Material.REDSTONE_WIRE, Material.REPEATER, Material.COMPARATOR);
                else material = pickAllowed(request.materials(), random, Material.GLOWSTONE, Material.SEA_LANTERN, Material.JACK_O_LANTERN, Material.TARGET);
                add(out, request, anchor.x() + side.dx() * w + dir.dx() * d, anchor.y(), anchor.z() + side.dz() * w + dir.dz() * d, material);
            }
        }
    }

    private void addPistonDoor(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                               int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int height = 3 + random.nextInt(2);
        int width = 2 + random.nextInt(3);
        for (int w = 0; w < width; w++) {
            for (int h = 0; h < height; h++) {
                add(out, request, anchor.x() + side.dx() * w, anchor.y() + h, anchor.z() + side.dz() * w,
                        pickAllowed(request.materials(), random, Material.STICKY_PISTON, Material.PISTON));
                add(out, request, anchor.x() + side.dx() * w + dir.dx(), anchor.y() + h, anchor.z() + side.dz() * w + dir.dz(),
                        pickAllowed(request.materials(), random, Material.OBSERVER, Material.REDSTONE_WIRE, Material.REDSTONE_TORCH));
            }
        }
    }

    private void addObserverClock(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                  int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int modules = Math.max(2, Math.min(6, length / 4));
        for (int m = 0; m < modules; m++) {
            int bx = anchor.x() + dir.dx() * m * 3;
            int bz = anchor.z() + dir.dz() * m * 3;
            add(out, request, bx, anchor.y(), bz, pickAllowed(request.materials(), random, Material.OBSERVER));
            add(out, request, bx + side.dx(), anchor.y(), bz + side.dz(), pickAllowed(request.materials(), random, Material.PISTON, Material.STICKY_PISTON));
            add(out, request, bx + dir.dx(), anchor.y(), bz + dir.dz(), pickAllowed(request.materials(), random, Material.REDSTONE_WIRE, Material.REPEATER));
            add(out, request, bx + dir.dx() + side.dx(), anchor.y(), bz + dir.dz() + side.dz(), pickAllowed(request.materials(), random, Material.COMPARATOR, Material.REDSTONE_WIRE));
        }
    }

    private void addSculkSensorArray(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                     int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int sensors = Math.max(3, Math.min(8, length / 2));
        for (int i = 0; i < sensors; i++) {
            int x = anchor.x() + side.dx() * i * 2;
            int z = anchor.z() + side.dz() * i * 2;
            add(out, request, x, anchor.y(), z, pickAllowed(request.materials(), random, Material.SCULK_SENSOR, Material.CALIBRATED_SCULK_SENSOR));
            add(out, request, x + dir.dx(), anchor.y(), z + dir.dz(), pickAllowed(request.materials(), random, Material.COMPARATOR, Material.REPEATER));
            add(out, request, x + dir.dx() * 2, anchor.y(), z + dir.dz() * 2, pickAllowed(request.materials(), random, Material.REDSTONE_WIRE));
        }
    }

    private void addLightingCluster(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                    int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int width = Math.max(3, Math.min(7, length / 3));
        int depth = Math.max(3, Math.min(7, length / Math.max(1, width)));
        for (int w = 0; w < width; w++) {
            for (int d = 0; d < depth; d++) {
                if ((w + d) % 2 == 0 || random.nextInt(4) == 0) {
                    Material material = pickLightMaterial(random, request.materials());
                    add(out, request, anchor.x() + side.dx() * w + dir.dx() * d, anchor.y(), anchor.z() + side.dz() * w + dir.dz() * d, material);
                }
            }
        }
    }

    private void addButtonPanel(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int width = Math.max(4, Math.min(9, length / 2));
        int height = Math.max(2, Math.min(5, length / Math.max(1, width)));
        for (int w = 0; w < width; w++) {
            for (int h = 0; h < height; h++) {
                Material material = ((w + h) % 3 == 0)
                        ? pickLightMaterial(random, request.materials())
                        : pickButtonMaterial(random, request.materials());
                add(out, request, anchor.x() + side.dx() * w, anchor.y() + h, anchor.z() + side.dz() * w, material);
            }
        }
    }

    private void addLibraryWall(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int width = Math.max(4, Math.min(10, length / 2));
        int height = 2 + random.nextInt(3);
        for (int w = 0; w < width; w++) {
            for (int h = 0; h < height; h++) {
                Material material;
                if (h == 0 && w % 4 == 0) material = pickButtonMaterial(random, request.materials());
                else if ((w + h) % 5 == 0) material = pickLightMaterial(random, request.materials());
                else material = pickAllowed(request.materials(), random, Material.BOOKSHELF);
                add(out, request, anchor.x() + side.dx() * w, anchor.y() + h, anchor.z() + side.dz() * w, material);
            }
        }
    }

    private void addSoulMagmaPad(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                 int length, ThreadLocalRandom random) {
        Direction side = dir.left();
        int radius = Math.max(2, Math.min(4, length / 6));
        for (int xOff = -radius; xOff <= radius; xOff++) {
            for (int zOff = -radius; zOff <= radius; zOff++) {
                if (Math.abs(xOff) + Math.abs(zOff) > radius + 1) continue;
                Material material;
                if ((xOff + zOff) % 3 == 0) material = pickAllowed(request.materials(), random, Material.SOUL_SAND, Material.MAGMA_BLOCK);
                else if ((xOff + zOff) % 3 == 1) material = pickLightMaterial(random, request.materials());
                else material = pickAllowed(request.materials(), random, Material.REDSTONE_WIRE, Material.TARGET, Material.STONE_BUTTON);
                add(out, request, anchor.x() + side.dx() * xOff + dir.dx() * zOff, anchor.y(), anchor.z() + side.dz() * xOff + dir.dz() * zOff, material);
            }
        }
    }

    private void addMixedBaseRoom(List<PlannedBlock> out, PlanRequest request, Anchor anchor, Direction dir,
                                  int length, ThreadLocalRandom random) {
        // A compact mixed module: lights on corners, redstone spine, buttons/control
        // points, and a few piston/observer/sensor nodes. This uses nearly every
        // category from the user's expanded fake-material list.
        Direction side = dir.left();
        int width = Math.max(4, Math.min(8, length / 3));
        int depth = Math.max(4, Math.min(8, length / Math.max(1, width / 2)));
        for (int w = 0; w < width; w++) {
            for (int d = 0; d < depth; d++) {
                if (w != 0 && d != 0 && w != width - 1 && d != depth - 1 && random.nextInt(4) != 0) continue;

                Material material;
                if ((w == 0 || w == width - 1) && (d == 0 || d == depth - 1)) {
                    material = pickLightMaterial(random, request.materials());
                } else if (d == depth / 2) {
                    material = pickAllowed(request.materials(), random, Material.REDSTONE_WIRE, Material.REPEATER, Material.COMPARATOR);
                } else if (w == width / 2) {
                    material = pickAllowed(request.materials(), random, Material.OBSERVER, Material.PISTON, Material.STICKY_PISTON, Material.SCULK_SENSOR);
                } else if (random.nextBoolean()) {
                    material = pickButtonMaterial(random, request.materials());
                } else {
                    material = pickAllowed(request.materials(), random, Material.BOOKSHELF, Material.TARGET, Material.MAGMA_BLOCK, Material.SOUL_SAND);
                }
                add(out, request, anchor.x() + side.dx() * w + dir.dx() * d, anchor.y(), anchor.z() + side.dz() * w + dir.dz() * d, material);
            }
        }
    }

    private void add(List<PlannedBlock> out, PlanRequest request, int x, int y, int z, Material material) {
        out.add(new PlannedBlock(request.worldId(), x, y, z, material));
    }

    private Material pickRailMaterial(int index, ThreadLocalRandom random, List<Material> allowed) {
        if (index % 11 == 0) return pickAllowed(allowed, random, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL);
        if (index % 4 == 0) return pickAllowed(allowed, random, Material.POWERED_RAIL);
        return pickAllowed(allowed, random, Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL);
    }

    private Material pickLightMaterial(ThreadLocalRandom random, List<Material> allowed) {
        return pickAllowed(allowed, random,
                Material.GLOWSTONE,
                Material.SEA_LANTERN,
                Material.SHROOMLIGHT,
                Material.OCHRE_FROGLIGHT,
                Material.VERDANT_FROGLIGHT,
                Material.PEARLESCENT_FROGLIGHT,
                Material.JACK_O_LANTERN,
                Material.MAGMA_BLOCK);
    }

    private Material pickButtonMaterial(ThreadLocalRandom random, List<Material> allowed) {
        return pickAllowed(allowed, random,
                Material.STONE_BUTTON,
                Material.OAK_BUTTON,
                Material.SPRUCE_BUTTON,
                Material.BIRCH_BUTTON,
                Material.JUNGLE_BUTTON,
                Material.ACACIA_BUTTON,
                Material.DARK_OAK_BUTTON,
                Material.MANGROVE_BUTTON,
                Material.CHERRY_BUTTON,
                Material.BAMBOO_BUTTON,
                Material.CRIMSON_BUTTON,
                Material.WARPED_BUTTON,
                Material.LEVER,
                Material.REDSTONE_TORCH);
    }

    private Material pickAllowed(List<Material> allowed, ThreadLocalRandom random, Material... preferred) {
        if (allowed == null || allowed.isEmpty()) return preferred.length == 0 ? Material.REDSTONE_WIRE : preferred[0];

        List<Material> availablePreferred = new ArrayList<>();
        for (Material material : preferred) {
            if (allowed.contains(material)) availablePreferred.add(material);
        }
        if (!availablePreferred.isEmpty()) {
            return availablePreferred.get(random.nextInt(availablePreferred.size()));
        }
        return allowed.get(random.nextInt(allowed.size()));
    }

    private static boolean hasAny(List<Material> allowed, Material... materials) {
        if (allowed == null || allowed.isEmpty()) return false;
        for (Material material : materials) {
            if (allowed.contains(material)) return true;
        }
        return false;
    }

    private boolean isValidNewDecoy(Player player, Block block) {
        if (!isBasicValidTarget(player, block)) return false;
        if (config.nonTileDecoyRequireNotVisible() && VisibilityUtil.visibleToBlock(player, block, config)) return false;
        return true;
    }

    private boolean isValidExistingDecoy(Player player, Block block) {
        if (!isBasicValidTarget(player, block)) return false;
        return !config.nonTileDecoyRemoveWhenVisible() || !VisibilityUtil.visibleToBlock(player, block, config);
    }

    private boolean isBasicValidTarget(Player player, Block block) {
        if (block == null || !player.getWorld().equals(block.getWorld())) return false;

        Location playerLoc = player.getLocation();
        Location blockLoc = block.getLocation().toCenterLocation();
        double dx = blockLoc.getX() - playerLoc.getX();
        double dz = blockLoc.getZ() - playerLoc.getZ();
        double horizontalSq = dx * dx + dz * dz;
        double min = config.nonTileDecoyMinDistance();
        double max = config.nonTileDecoyMaxDistance();
        if (horizontalSq < min * min || horizontalSq > max * max) return false;
        if (Math.abs(blockLoc.getY() - playerLoc.getY()) > Math.max(Math.abs(config.nonTileDecoyMinYOffset()), Math.abs(config.nonTileDecoyMaxYOffset())) + 8) {
            return false;
        }

        Material real = block.getType();
        if (real.isAir()) return false;
        if (config.nonTileDecoyAvoidRealMaskMaterials() && config.isMaskTarget(real)) return false;
        if (config.nonTileDecoyAvoidExistingMaskedOrDecoy()) {
            if (blockEntityMaskService.isMaskedFor(player, block.getLocation())) return false;
            if (decoyBlockService.isDecoyFor(player, block)) return false;
        }
        if (config.nonTileDecoyRequireSolidRealBlock() && !isSolidCoverBlock(block)) return false;
        return true;
    }

    private boolean isSolidCoverBlock(Block block) {
        Material type = block.getType();
        if (type.isAir()) return false;
        if (!type.isOccluding()) return false;
        return !block.isPassable();
    }

    private void safeReveal(Player player, Block block) {
        if (player == null || block == null || !player.isOnline()) return;
        if (!player.getWorld().equals(block.getWorld())) return;
        if (blockEntityMaskService.isMaskedFor(player, block.getLocation())) return;
        if (decoyBlockService.isDecoyFor(player, block)) return;
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    public void revealAllFor(Player player) {
        if (player == null) return;
        pendingPlansByPlayer.remove(player.getUniqueId());
        planningByPlayer.remove(player.getUniqueId());

        Map<BlockKey, Material> decoys = decoysByPlayer.remove(player.getUniqueId());
        if (decoys == null || decoys.isEmpty()) return;
        if (!player.isOnline()) return;

        World world = player.getWorld();
        UUID worldId = world.getUID();
        for (BlockKey key : new ArrayList<>(decoys.keySet())) {
            if (!worldId.equals(key.worldId())) continue;
            safeReveal(player, key.toLocation(world).getBlock());
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        decoysByPlayer.clear();
        pendingPlansByPlayer.clear();
        planningByPlayer.clear();
    }

    public boolean isDecoyFor(Player player, Block block) {
        if (player == null || block == null) return false;
        Map<BlockKey, Material> decoys = decoysByPlayer.get(player.getUniqueId());
        return decoys != null && decoys.containsKey(BlockKey.of(block));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> scan(event.getPlayer()), 60L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        decoysByPlayer.remove(event.getPlayer().getUniqueId());
        pendingPlansByPlayer.remove(event.getPlayer().getUniqueId());
        planningByPlayer.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
    }

    private record PlanRequest(UUID playerId, UUID worldId, int playerX, int playerY, int playerZ,
                               int groups, int minBlocks, int maxBlocks, double minDistance, double maxDistance,
                               int minYOffset, int maxYOffset, List<Material> materials) {}
    private record PlannedBlock(UUID worldId, int x, int y, int z, Material material) {}
    private record Anchor(int x, int y, int z) {}

    private enum PatternType {
        LINE,
        PARALLEL_LINES,
        L_SHAPE,
        GRID,
        WALL_FACE,
        RAIL_STATION,
        RAIL_JUNCTION,
        REDSTONE_BUS,
        REDSTONE_CONTROL_PANEL,
        PISTON_DOOR,
        OBSERVER_CLOCK,
        SCULK_SENSOR_ARRAY,
        LIGHTING_CLUSTER,
        BUTTON_PANEL,
        LIBRARY_WALL,
        SOUL_MAGMA_PAD,
        MIXED_BASE_ROOM;

        static PatternType random(ThreadLocalRandom random, List<Material> allowed) {
            List<PatternType> options = new ArrayList<>();

            // Always keep basic shapes as fallbacks.
            options.add(LINE);
            options.add(PARALLEL_LINES);
            options.add(L_SHAPE);
            options.add(GRID);
            options.add(WALL_FACE);
            options.add(MIXED_BASE_ROOM);

            if (hasAny(allowed, Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL)) {
                options.add(RAIL_STATION);
                options.add(RAIL_JUNCTION);
            }
            if (hasAny(allowed, Material.REDSTONE_WIRE, Material.REPEATER, Material.COMPARATOR, Material.TARGET)) {
                options.add(REDSTONE_BUS);
                options.add(REDSTONE_CONTROL_PANEL);
            }
            if (hasAny(allowed, Material.PISTON, Material.STICKY_PISTON, Material.OBSERVER)) {
                options.add(PISTON_DOOR);
                options.add(OBSERVER_CLOCK);
            }
            if (hasAny(allowed, Material.SCULK_SENSOR, Material.CALIBRATED_SCULK_SENSOR)) {
                options.add(SCULK_SENSOR_ARRAY);
            }
            if (hasAny(allowed, Material.GLOWSTONE, Material.SEA_LANTERN, Material.SHROOMLIGHT, Material.OCHRE_FROGLIGHT,
                    Material.VERDANT_FROGLIGHT, Material.PEARLESCENT_FROGLIGHT, Material.JACK_O_LANTERN, Material.MAGMA_BLOCK)) {
                options.add(LIGHTING_CLUSTER);
            }
            if (hasAny(allowed, Material.STONE_BUTTON, Material.OAK_BUTTON, Material.SPRUCE_BUTTON, Material.BIRCH_BUTTON,
                    Material.JUNGLE_BUTTON, Material.ACACIA_BUTTON, Material.DARK_OAK_BUTTON, Material.MANGROVE_BUTTON,
                    Material.CHERRY_BUTTON, Material.BAMBOO_BUTTON, Material.CRIMSON_BUTTON, Material.WARPED_BUTTON)) {
                options.add(BUTTON_PANEL);
            }
            if (hasAny(allowed, Material.BOOKSHELF)) {
                options.add(LIBRARY_WALL);
            }
            if (hasAny(allowed, Material.SOUL_SAND, Material.MAGMA_BLOCK)) {
                options.add(SOUL_MAGMA_PAD);
            }

            return options.get(random.nextInt(options.size()));
        }
    }

    private enum Direction {
        NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

        private final int dx;
        private final int dz;

        Direction(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        int dx() { return dx; }
        int dz() { return dz; }

        Direction left() {
            return switch (this) {
                case NORTH -> WEST;
                case WEST -> SOUTH;
                case SOUTH -> EAST;
                case EAST -> NORTH;
            };
        }

        Direction right() {
            return switch (this) {
                case NORTH -> EAST;
                case EAST -> SOUTH;
                case SOUTH -> WEST;
                case WEST -> NORTH;
            };
        }

        static Direction randomHorizontal(ThreadLocalRandom random) {
            Direction[] values = values();
            return values[random.nextInt(values.length)];
        }
    }

    private enum MaterialTheme {
        RAIL,
        REDSTONE,
        PISTON,
        LIGHTING,
        BUTTONS,
        LIBRARY,
        SOUL_MAGMA,
        SCULK,
        MIXED;

        static MaterialTheme randomBasic(ThreadLocalRandom random, List<Material> allowed) {
            List<MaterialTheme> options = new ArrayList<>();
            options.add(MIXED);
            if (hasAny(allowed, Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL)) options.add(RAIL);
            if (hasAny(allowed, Material.REDSTONE_WIRE, Material.REPEATER, Material.COMPARATOR, Material.TARGET)) options.add(REDSTONE);
            if (hasAny(allowed, Material.PISTON, Material.STICKY_PISTON, Material.OBSERVER)) options.add(PISTON);
            if (hasAny(allowed, Material.GLOWSTONE, Material.SEA_LANTERN, Material.SHROOMLIGHT, Material.OCHRE_FROGLIGHT,
                    Material.VERDANT_FROGLIGHT, Material.PEARLESCENT_FROGLIGHT, Material.JACK_O_LANTERN, Material.MAGMA_BLOCK)) options.add(LIGHTING);
            if (hasAny(allowed, Material.STONE_BUTTON, Material.OAK_BUTTON, Material.SPRUCE_BUTTON, Material.BIRCH_BUTTON,
                    Material.JUNGLE_BUTTON, Material.ACACIA_BUTTON, Material.DARK_OAK_BUTTON, Material.MANGROVE_BUTTON,
                    Material.CHERRY_BUTTON, Material.BAMBOO_BUTTON, Material.CRIMSON_BUTTON, Material.WARPED_BUTTON)) options.add(BUTTONS);
            if (hasAny(allowed, Material.BOOKSHELF)) options.add(LIBRARY);
            if (hasAny(allowed, Material.SOUL_SAND, Material.MAGMA_BLOCK)) options.add(SOUL_MAGMA);
            if (hasAny(allowed, Material.SCULK_SENSOR, Material.CALIBRATED_SCULK_SENSOR)) options.add(SCULK);
            return options.get(random.nextInt(options.size()));
        }

        Material pick(int index, ThreadLocalRandom random, List<Material> allowed) {
            Material preferred = switch (this) {
                case RAIL -> {
                    if (index % 9 == 0) yield Material.POWERED_RAIL;
                    if (index % 17 == 0) yield Material.DETECTOR_RAIL;
                    if (index % 13 == 0) yield Material.ACTIVATOR_RAIL;
                    yield Material.RAIL;
                }
                case REDSTONE -> {
                    if (index % 8 == 0) yield Material.REPEATER;
                    if (index % 13 == 0) yield Material.COMPARATOR;
                    if (index % 11 == 0) yield Material.TARGET;
                    yield Material.REDSTONE_WIRE;
                }
                case PISTON -> {
                    if (index % 4 == 0) yield Material.OBSERVER;
                    if (index % 3 == 0) yield Material.STICKY_PISTON;
                    yield Material.PISTON;
                }
                case LIGHTING -> {
                    Material[] options = {
                            Material.GLOWSTONE, Material.SEA_LANTERN, Material.SHROOMLIGHT,
                            Material.OCHRE_FROGLIGHT, Material.VERDANT_FROGLIGHT,
                            Material.PEARLESCENT_FROGLIGHT, Material.JACK_O_LANTERN, Material.MAGMA_BLOCK
                    };
                    yield options[random.nextInt(options.length)];
                }
                case BUTTONS -> {
                    Material[] options = {
                            Material.STONE_BUTTON, Material.OAK_BUTTON, Material.SPRUCE_BUTTON,
                            Material.BIRCH_BUTTON, Material.JUNGLE_BUTTON, Material.ACACIA_BUTTON,
                            Material.DARK_OAK_BUTTON, Material.MANGROVE_BUTTON, Material.CHERRY_BUTTON,
                            Material.BAMBOO_BUTTON, Material.CRIMSON_BUTTON, Material.WARPED_BUTTON
                    };
                    yield options[random.nextInt(options.length)];
                }
                case LIBRARY -> Material.BOOKSHELF;
                case SOUL_MAGMA -> index % 2 == 0 ? Material.SOUL_SAND : Material.MAGMA_BLOCK;
                case SCULK -> {
                    if (index % 3 == 0) yield Material.CALIBRATED_SCULK_SENSOR;
                    if (index % 3 == 1) yield Material.COMPARATOR;
                    yield Material.SCULK_SENSOR;
                }
                case MIXED -> {
                    Material[] options = {
                            Material.RAIL, Material.POWERED_RAIL, Material.REDSTONE_WIRE,
                            Material.REPEATER, Material.COMPARATOR, Material.OBSERVER,
                            Material.PISTON, Material.STICKY_PISTON, Material.TARGET,
                            Material.GLOWSTONE, Material.SEA_LANTERN, Material.MAGMA_BLOCK,
                            Material.STONE_BUTTON, Material.BOOKSHELF, Material.SCULK_SENSOR
                    };
                    yield options[random.nextInt(options.length)];
                }
            };

            if (allowed == null || allowed.isEmpty()) return preferred;
            if (allowed.contains(preferred)) return preferred;
            return allowed.get(random.nextInt(allowed.size()));
        }
    }
}
