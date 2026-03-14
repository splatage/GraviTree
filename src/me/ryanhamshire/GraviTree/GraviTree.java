package me.ryanhamshire.GraviTree;

import org.bstats.bukkit.Metrics;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class GraviTree extends JavaPlugin implements Listener
{
    private static final BlockFace[] CARDINAL_FACES = new BlockFace[]
    {
        BlockFace.NORTH,
        BlockFace.SOUTH,
        BlockFace.EAST,
        BlockFace.WEST
    };

    private static final BlockFace[] SAME_LEVEL_FACES = new BlockFace[]
    {
        BlockFace.NORTH,
        BlockFace.SOUTH,
        BlockFace.EAST,
        BlockFace.WEST,
        BlockFace.NORTH_EAST,
        BlockFace.NORTH_WEST,
        BlockFace.SOUTH_EAST,
        BlockFace.SOUTH_WEST
    };

    private boolean configEnableOverworldTrees;
    private boolean configEnableNetherTrees;
    private boolean configLogsDamagePlayers;
    private boolean configAllowBlocksDropping;
    private boolean configDebugLogging;
    private int configMaxHorizontalRange;
    private int configMaxVerticalRange;
    private int configMaxLogsPerTree;
    private int configMaxScanBlocks;
    private int configCollapseBlocksPerTick;

    @Override
    public void onEnable()
    {
        loadConfigValues();
        getServer().getPluginManager().registerEvents(this, this);

        try
        {
            new Metrics(this, 3371);
        }
        catch (Throwable ignored)
        {
        }

        info("Enabled.");
    }

    @Override
    public void onDisable()
    {
        info("Disabled.");
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    void onBlockBreak(BlockBreakEvent event)
    {
        final Block brokenBlock = event.getBlock();
        final TreeProfile profile = TreeProfile.forBlock(brokenBlock.getType());
        if (profile == null)
        {
            return;
        }

        if (!isEnvironmentEnabled(profile, brokenBlock.getWorld()))
        {
            return;
        }

        final TreePlan treePlan = analyzeTree(brokenBlock, profile);
        if (treePlan == null)
        {
            return;
        }

        debug(
            "Accepted %s tree at %s with %d falling log(s).",
            profile.name(),
            formatBlock(brokenBlock),
            treePlan.fallingBlocks().size()
        );

        new CollapseTask(treePlan).runTaskTimer(this, 1L, 1L);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.NORMAL)
    void onEntityDamage(EntityDamageEvent event)
    {
        if (this.configLogsDamagePlayers || event.getEntityType() != EntityType.PLAYER)
        {
            return;
        }

        final DamageCause cause = event.getCause();
        if (cause != DamageCause.FALLING_BLOCK && cause != DamageCause.SUFFOCATION)
        {
            return;
        }

        final Block faceBlock = ((Player) event.getEntity()).getEyeLocation().getBlock();
        final Material type = faceBlock.getType();
        if (!isSupportedTrunk(type) && type != Material.AIR)
        {
            return;
        }

        final WorldBorder border = faceBlock.getWorld().getWorldBorder();
        if (border != null && !outsideWorldBorder(
            faceBlock.getX(),
            faceBlock.getY(),
            faceBlock.getZ(),
            border.getCenter().getBlockX(),
            border.getCenter().getBlockY(),
            border.getCenter().getBlockZ(),
            border.getSize(),
            border.getDamageBuffer()
        ))
        {
            event.setCancelled(true);
        }
    }

    private void loadConfigValues()
    {
        getDataFolder().mkdirs();

        final File configFile = new File(getDataFolder(), "config.yml");
        final FileConfiguration input = YamlConfiguration.loadConfiguration(configFile);
        final FileConfiguration output = new YamlConfiguration();

        this.configEnableOverworldTrees = input.getBoolean("EnableOverworldTrees", true);
        output.set("EnableOverworldTrees", this.configEnableOverworldTrees);

        this.configEnableNetherTrees = input.getBoolean("EnableNetherTrees", true);
        output.set("EnableNetherTrees", this.configEnableNetherTrees);

        this.configLogsDamagePlayers = input.getBoolean("FallingLogsDamagePlayers", false);
        output.set("FallingLogsDamagePlayers", this.configLogsDamagePlayers);

        this.configAllowBlocksDropping = input.getBoolean("AllowBlocksDropping", false);
        output.set("AllowBlocksDropping", this.configAllowBlocksDropping);

        this.configDebugLogging = input.getBoolean("DebugLogging", false);
        output.set("DebugLogging", this.configDebugLogging);

        this.configMaxHorizontalRange = clamp(input.getInt("MaxHorizontalRange", 10), 2, 32);
        output.set("MaxHorizontalRange", this.configMaxHorizontalRange);

        this.configMaxVerticalRange = clamp(input.getInt("MaxVerticalRange", 40), 4, 96);
        output.set("MaxVerticalRange", this.configMaxVerticalRange);

        this.configMaxLogsPerTree = clamp(input.getInt("MaxLogsPerTree", 192), 8, 512);
        output.set("MaxLogsPerTree", this.configMaxLogsPerTree);

        this.configMaxScanBlocks = clamp(input.getInt("MaxScanBlocks", 2048), this.configMaxLogsPerTree, 8192);
        output.set("MaxScanBlocks", this.configMaxScanBlocks);

        this.configCollapseBlocksPerTick = clamp(input.getInt("CollapseBlocksPerTick", 8), 1, 64);
        output.set("CollapseBlocksPerTick", this.configCollapseBlocksPerTick);

        try
        {
            output.save(configFile);
        }
        catch (IOException e)
        {
            getLogger().warning("Unable to save config.yml");
            e.printStackTrace();
        }
    }

    private boolean isEnvironmentEnabled(TreeProfile profile, World world)
    {
        return switch (profile)
        {
            case OVERWORLD -> this.configEnableOverworldTrees && world.getEnvironment() == Environment.NORMAL;
            case CRIMSON, WARPED -> this.configEnableNetherTrees && world.getEnvironment() == Environment.NETHER;
        };
    }

    private TreePlan analyzeTree(Block brokenBlock, TreeProfile profile)
    {
        final Material trunkType = brokenBlock.getType();
        if (!passesCutSiteHeuristic(brokenBlock, trunkType))
        {
            debug("Rejected %s: cut-site heuristic failed.", formatBlock(brokenBlock));
            return null;
        }

        final Block trunkBase = findTrunkBase(brokenBlock, trunkType);
        if (!hasNaturalSupport(trunkBase, profile))
        {
            debug("Rejected %s: natural support not found.", formatBlock(brokenBlock));
            return null;
        }

        final Block trunkTop = findTrunkTop(brokenBlock, trunkType);
        final int trunkHeight = trunkTop.getY() - trunkBase.getY() + 1;
        if (trunkHeight < 2)
        {
            debug("Rejected %s: trunk height %d is too small.", formatBlock(brokenBlock), trunkHeight);
            return null;
        }

        if (!hasCanopyEvidence(trunkTop, profile))
        {
            debug("Rejected %s: canopy evidence missing.", formatBlock(brokenBlock));
            return null;
        }

        final List<BlockKey> fallingBlocks = collectFallingBlocks(brokenBlock, trunkBase, trunkType);
        if (fallingBlocks == null || fallingBlocks.isEmpty())
        {
            debug("Rejected %s: no falling blocks gathered.", formatBlock(brokenBlock));
            return null;
        }

        return new TreePlan(
            brokenBlock.getWorld().getUID(),
            trunkType,
            new BlockKey(brokenBlock.getX(), brokenBlock.getY(), brokenBlock.getZ()),
            fallingBlocks
        );
    }

    private boolean passesCutSiteHeuristic(Block brokenBlock, Material trunkType)
    {
        int cardinalMatches = 0;
        boolean north = false;
        boolean south = false;
        boolean east = false;
        boolean west = false;

        for (BlockFace face : CARDINAL_FACES)
        {
            if (brokenBlock.getRelative(face).getType() == trunkType)
            {
                cardinalMatches++;
                switch (face)
                {
                    case NORTH -> north = true;
                    case SOUTH -> south = true;
                    case EAST -> east = true;
                    case WEST -> west = true;
                    default ->
                    {
                    }
                }
            }
        }

        if (cardinalMatches > 2)
        {
            return false;
        }

        return cardinalMatches != 2 || !((north && south) || (east && west));
    }

    private Block findTrunkBase(Block start, Material trunkType)
    {
        Block current = start;
        while (current.getRelative(BlockFace.DOWN).getType() == trunkType)
        {
            current = current.getRelative(BlockFace.DOWN);
        }
        return current;
    }

    private Block findTrunkTop(Block start, Material trunkType)
    {
        Block current = start;
        while (current.getRelative(BlockFace.UP).getType() == trunkType)
        {
            current = current.getRelative(BlockFace.UP);
        }
        return current;
    }

    private boolean hasNaturalSupport(Block trunkBase, TreeProfile profile)
    {
        final int y = trunkBase.getY() - 1;
        for (int x = trunkBase.getX() - 1; x <= trunkBase.getX() + 1; x++)
        {
            for (int z = trunkBase.getZ() - 1; z <= trunkBase.getZ() + 1; z++)
            {
                final Material material = trunkBase.getWorld().getBlockAt(x, y, z).getType();
                if (profile.isNaturalSupport(material))
                {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean hasCanopyEvidence(Block trunkTop, TreeProfile profile)
    {
        final World world = trunkTop.getWorld();
        for (int y = trunkTop.getY() - 1; y <= trunkTop.getY() + 2; y++)
        {
            for (int x = trunkTop.getX() - 2; x <= trunkTop.getX() + 2; x++)
            {
                for (int z = trunkTop.getZ() - 2; z <= trunkTop.getZ() + 2; z++)
                {
                    final Material material = world.getBlockAt(x, y, z).getType();
                    if (profile.isCanopy(material))
                    {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private List<BlockKey> collectFallingBlocks(Block brokenBlock, Block trunkBase, Material trunkType)
    {
        final ArrayDeque<Block> queue = new ArrayDeque<>();
        final Set<BlockKey> queued = new HashSet<>();
        final Set<BlockKey> falling = new HashSet<>();

        enqueueSeed(queue, queued, brokenBlock.getRelative(BlockFace.UP), trunkType, brokenBlock.getY());
        for (BlockFace face : SAME_LEVEL_FACES)
        {
            enqueueSeed(queue, queued, brokenBlock.getRelative(face), trunkType, brokenBlock.getY());
            enqueueSeed(queue, queued, brokenBlock.getRelative(BlockFace.UP).getRelative(face), trunkType, brokenBlock.getY());
        }

        int scanned = 0;
        while (!queue.isEmpty())
        {
            final Block current = queue.removeFirst();
            scanned++;
            if (scanned > this.configMaxScanBlocks)
            {
                debug("Aborted %s: scan limit exceeded (%d).", formatBlock(brokenBlock), this.configMaxScanBlocks);
                return null;
            }

            if (!isWithinBounds(current, brokenBlock, trunkBase))
            {
                continue;
            }

            final BlockKey currentKey = BlockKey.from(current);
            if (!falling.add(currentKey))
            {
                continue;
            }

            if (falling.size() > this.configMaxLogsPerTree)
            {
                debug("Aborted %s: log cap exceeded (%d).", formatBlock(brokenBlock), this.configMaxLogsPerTree);
                return null;
            }

            for (int dx = -1; dx <= 1; dx++)
            {
                for (int dy = -1; dy <= 1; dy++)
                {
                    for (int dz = -1; dz <= 1; dz++)
                    {
                        if (dx == 0 && dy == 0 && dz == 0)
                        {
                            continue;
                        }

                        final Block adjacent = current.getWorld().getBlockAt(current.getX() + dx, current.getY() + dy, current.getZ() + dz);
                        if (adjacent.getType() != trunkType || adjacent.getY() < brokenBlock.getY())
                        {
                            continue;
                        }

                        final BlockKey adjacentKey = BlockKey.from(adjacent);
                        if (queued.add(adjacentKey))
                        {
                            queue.addLast(adjacent);
                        }
                    }
                }
            }
        }

        final List<BlockKey> ordered = new ArrayList<>(falling);
        ordered.sort(
            Comparator
                .comparingInt(BlockKey::y)
                .thenComparingInt(key -> distanceSquared(key, brokenBlock))
        );
        return ordered;
    }

    private void enqueueSeed(ArrayDeque<Block> queue, Set<BlockKey> queued, Block block, Material trunkType, int minimumY)
    {
        if (block.getType() != trunkType || block.getY() < minimumY)
        {
            return;
        }

        final BlockKey key = BlockKey.from(block);
        if (queued.add(key))
        {
            queue.addLast(block);
        }
    }

    private boolean isWithinBounds(Block block, Block brokenBlock, Block trunkBase)
    {
        return Math.abs(block.getX() - trunkBase.getX()) <= this.configMaxHorizontalRange
            && Math.abs(block.getZ() - trunkBase.getZ()) <= this.configMaxHorizontalRange
            && block.getY() >= brokenBlock.getY()
            && block.getY() <= trunkBase.getY() + this.configMaxVerticalRange;
    }

    private static int distanceSquared(BlockKey key, Block block)
    {
        final int dx = key.x() - block.getX();
        final int dy = key.y() - block.getY();
        final int dz = key.z() - block.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean isSupportedTrunk(Material material)
    {
        return TreeProfile.forBlock(material) != null;
    }

    private static boolean isBreakableBelow(Block block)
    {
        if (block.getY() < block.getWorld().getMinHeight())
        {
            return false;
        }

        final Material type = block.getType();
        return Tag.LEAVES.isTagged(type)
            || type == Material.AIR
            || type == Material.VINE
            || type == Material.CAVE_VINES
            || type == Material.CAVE_VINES_PLANT
            || type == Material.COCOA
            || type == Material.TORCH
            || type == Material.SNOW
            || type == Material.WEEPING_VINES
            || type == Material.WEEPING_VINES_PLANT
            || type == Material.TWISTING_VINES
            || type == Material.TWISTING_VINES_PLANT
            || type == Material.NETHER_WART_BLOCK
            || type == Material.WARPED_WART_BLOCK
            || type == Material.SHROOMLIGHT;
    }

    static boolean outsideWorldBorder(int x, int y, int z, int borderCenterX, int borderCenterY, int borderCenterZ, double borderSize, double borderDamageBuffer)
    {
        final int damageDistance = (int) (borderSize / 2 + borderDamageBuffer);

        final int maxx = borderCenterX + damageDistance;
        if (x > maxx)
        {
            return true;
        }
        final int minx = borderCenterX - damageDistance;
        if (x < minx)
        {
            return true;
        }

        final int maxz = borderCenterZ + damageDistance;
        if (z > maxz)
        {
            return true;
        }
        final int minz = borderCenterZ - damageDistance;
        return z < minz;
    }

    private void debug(String message, Object... args)
    {
        if (this.configDebugLogging)
        {
            getLogger().info("[debug] " + String.format(message, args));
        }
    }

    private void info(String message)
    {
        getLogger().info(message);
    }

    private static int clamp(int value, int min, int max)
    {
        return Math.max(min, Math.min(max, value));
    }

    private static String formatBlock(Block block)
    {
        return block.getWorld().getName() + " @ " + block.getX() + "," + block.getY() + "," + block.getZ();
    }

    private record TreePlan(UUID worldId, Material trunkType, BlockKey brokenBlock, List<BlockKey> fallingBlocks)
    {
    }

    private record BlockKey(int x, int y, int z)
    {
        static BlockKey from(Block block)
        {
            return new BlockKey(block.getX(), block.getY(), block.getZ());
        }
    }

    private enum TreeProfile
    {
        OVERWORLD,
        CRIMSON,
        WARPED;

        static TreeProfile forBlock(Material material)
        {
            if (material == Material.CRIMSON_STEM)
            {
                return CRIMSON;
            }
            if (material == Material.WARPED_STEM)
            {
                return WARPED;
            }
            if (Tag.LOGS.isTagged(material))
            {
                return OVERWORLD;
            }
            return null;
        }

        boolean isNaturalSupport(Material material)
        {
            return switch (this)
            {
                case OVERWORLD -> material == Material.DIRT
                    || material == Material.GRASS_BLOCK
                    || material == Material.PODZOL
                    || material == Material.ROOTED_DIRT
                    || material == Material.COARSE_DIRT
                    || material == Material.MYCELIUM
                    || material == Material.MOSS_BLOCK
                    || material == Material.MUD
                    || material == Material.MANGROVE_ROOTS
                    || material == Material.MUDDY_MANGROVE_ROOTS
                    || material == Material.SAND
                    || material == Material.RED_SAND
                    || material == Material.PALE_MOSS_BLOCK;
                case CRIMSON -> material == Material.CRIMSON_NYLIUM || material == Material.NETHERRACK;
                case WARPED -> material == Material.WARPED_NYLIUM || material == Material.NETHERRACK;
            };
        }

        boolean isCanopy(Material material)
        {
            return switch (this)
            {
                case OVERWORLD -> Tag.LEAVES.isTagged(material);
                case CRIMSON -> material == Material.NETHER_WART_BLOCK || material == Material.SHROOMLIGHT;
                case WARPED -> material == Material.WARPED_WART_BLOCK || material == Material.SHROOMLIGHT;
            };
        }
    }

    private final class CollapseTask extends BukkitRunnable
    {
        private final TreePlan treePlan;
        private int nextIndex = 0;

        private CollapseTask(TreePlan treePlan)
        {
            this.treePlan = treePlan;
        }

        @Override
        public void run()
        {
            final World world = Bukkit.getWorld(this.treePlan.worldId());
            if (world == null)
            {
                cancel();
                return;
            }

            int processedThisTick = 0;
            while (this.nextIndex < this.treePlan.fallingBlocks().size() && processedThisTick < configCollapseBlocksPerTick)
            {
                final BlockKey nextKey = this.treePlan.fallingBlocks().get(this.nextIndex++);
                final Block block = world.getBlockAt(nextKey.x(), nextKey.y(), nextKey.z());
                if (block.getType() == this.treePlan.trunkType())
                {
                    collapseBlock(block);
                }
                processedThisTick++;
            }

            if (this.nextIndex >= this.treePlan.fallingBlocks().size())
            {
                cancel();
            }
        }

        private void collapseBlock(Block block)
        {
            Block underBlock = block.getRelative(BlockFace.DOWN);
            while (isBreakableBelow(underBlock))
            {
                underBlock.breakNaturally();
                underBlock = underBlock.getRelative(BlockFace.DOWN);
            }

            final FallingBlock fallingBlock = block.getWorld().spawnFallingBlock(block.getLocation().add(0.5D, 0.0D, 0.5D), block.getBlockData());
            fallingBlock.setDropItem(configAllowBlocksDropping);
            block.setType(Material.AIR);
        }
    }
}
