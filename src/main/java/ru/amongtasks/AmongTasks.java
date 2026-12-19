package ru.amongtasks;

import fr.xephi.authme.api.v3.AuthMeApi;
import fr.xephi.authme.events.LoginEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.entity.Item;
import org.bukkit.entity.Projectile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** A self-contained, server-only social deduction game for an existing world. */
public final class AmongTasks extends JavaPlugin implements Listener {
    private enum Phase { IDLE, COUNTDOWN, PLAYING, GATHER, VOTING }

    private static final String PREFIX = ChatColor.DARK_RED + "[AmongTasks] " + ChatColor.RESET;
    private final Map<UUID, Participant> players = new LinkedHashMap<>();
    private final Map<UUID, UUID> bodies = new HashMap<>();
    private final Set<UUID> reportedBodies = new HashSet<>();
    private final Map<UUID, UUID> votes = new HashMap<>();
    private final List<TaskPoint> taskPoints = new ArrayList<>();
    private final Map<UUID, Map<TaskPoint, UUID>> taskMarkers = new HashMap<>();
    private final Map<UUID, UUID> sabotageMarkers = new HashMap<>();
    private final Map<UUID, BossBar> taskBars = new HashMap<>();
    private final Map<UUID, Location> taskPos1 = new HashMap<>();
    private final Map<UUID, Location> taskPos2 = new HashMap<>();
    private final Map<TaskPoint, Set<Location>> taskTargets = new HashMap<>();
    private final Map<Location,BlockData> openedCoal = new HashMap<>();
    private final Map<TaskPoint, Location> taskBarrels = new HashMap<>();
    private final Map<TaskPoint, Map<Location,BlockData>> circuits = new HashMap<>();
    private final Map<UUID, PotionEffect> priorBlindness = new HashMap<>();
    private final Map<UUID, PotionEffect> priorSlowness = new HashMap<>();
    private final Map<Location, BlockData> temporarilyChanged = new HashMap<>();
    private final List<Location> towerPlaced = new ArrayList<>();
    private final List<Location> pendingTowerCleanup = new ArrayList<>();
    private File recoveryFile;
    private YamlConfiguration recovery;
    private NamespacedKey controlKey;
    private NamespacedKey taskCoalKey;
    private BossBar sabotageBar;
    private Phase phase = Phase.IDLE;
    private int secondsLeft;
    private long firstKillAt;
    private long lastMeetingAt;
    private long lastSabotageAt;
    private String gameWorld;
    private boolean sabotageActive;
    private int sabotageDigs;
    private final Set<Location> repairPlates = new HashSet<>(), repairLamps = new HashSet<>();
    private long plateSince;
    private Location sabotageGoal(Player player) {
        Set<Location> goals = sabotageDigs >= sabotageTarget() ? repairPlates : repairLamps;
        Location here = player.getLocation();
        return goals.stream().filter(l -> l.getWorld().equals(here.getWorld()))
            .min(java.util.Comparator.comparingDouble(here::distanceSquared)).orElseGet(this::sabotageCenter);
    }
    private int plateHoldSeconds;
    private int towerBuilt;
    private boolean towerAnimating;
    private UUID towerDisplay;
    private int eliminations;
    private int roleSeconds;
    private long round;
    private boolean practice;
    private boolean rotating;
    private final Set<UUID> waiting = new java.util.LinkedHashSet<>();
    private final Set<UUID> arrows = new HashSet<>();

    private final Set<UUID> bodyParts = new HashSet<>();
    private final Set<UUID> previews = new HashSet<>();
    private NamespacedKey stoneKey;

    private enum TaskAction { BREAK, PLACE, INTERACT, ANY, MINE, WIRES, RANGE, FISH, LAB }

    private static final class TaskZone {
        final String world;
        final int x1, y1, z1, x2, y2, z2;
        TaskZone(String world, int x1, int y1, int z1, int x2, int y2, int z2) {
            this.world = world; this.x1 = x1; this.y1 = y1; this.z1 = z1;
            this.x2 = x2; this.y2 = y2; this.z2 = z2;
        }
        boolean contains(Location location) {
            return location.getWorld().getName().equals(world)
                && location.getBlockX() >= Math.min(x1, x2) && location.getBlockX() <= Math.max(x1, x2)
                && location.getBlockY() >= Math.min(y1, y2) - 1 && location.getBlockY() <= Math.max(y1, y2) + 3
                && location.getBlockZ() >= Math.min(z1, z2) && location.getBlockZ() <= Math.max(z1, z2);
        }
        long volume() {
            return (long) (Math.abs(x1 - x2) + 1) * (Math.abs(y1 - y2) + 5)
                * (Math.abs(z1 - z2) + 1);
        }
        Location center() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, (x1 + x2) / 2.0 + .5,
                (y1 + y2) / 2.0 + 1.15, (z1 + z2) / 2.0 + .5);
        }
        Map<String, Object> asConfig() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("x1", x1); result.put("y1", y1); result.put("z1", z1);
            result.put("x2", x2); result.put("y2", y2); result.put("z2", z2);
            return result;
        }
    }

    private static final class TaskPoint {
        final String name;
        final String world;
        final int x, y, z, radius;
        final TaskAction action;
        final Material material;
        final TaskZone zone;
        final CrystalLab lab;
        TaskPoint(String name, String world, int x, int y, int z, TaskAction action, Material material, int radius) {
            this(name, world, x, y, z, action, material, radius, null);
        }
        TaskPoint(String name, String world, int x, int y, int z, TaskAction action,
                  Material material, int radius, TaskZone zone) {
            this.name = name; this.world = world; this.x = x; this.y = y; this.z = z;
            this.action = action; this.material = material; this.zone = zone;
            this.radius = radius;
            this.lab = action == TaskAction.LAB ? new CrystalLab(x,y,z) : null;
        }
        boolean matches(Block block) {
            return block != null && block.getWorld().getName().equals(world)
                && block.getX() == x && block.getY() == y && block.getZ() == z;
        }
        Location center() {
            
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x + .5, y + 1.15, z + .5);
        }
        Map<String, Object> asConfig() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("name", name);
            result.put("world", world);
            result.put("x", x);
            result.put("y", y);
            result.put("z", z);
            result.put("action", action.name());
            if (material != null) result.put("material", material.name());
            result.put("radius", radius);
            if (zone != null) result.put("zone", zone.asConfig());
            return result;
        }
    }

    private static final class KillerMenuHolder implements InventoryHolder {
        private Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class TaskBarrelHolder implements InventoryHolder {
        final TaskPoint task;
        final UUID playerId;
        Inventory inventory;
        TaskBarrelHolder(TaskPoint task, UUID playerId) { this.task = task; this.playerId = playerId; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class Participant {
        final UUID id;
        final boolean killer;
        final ItemStack[] inventory, armor;
        final ItemStack offhand;
        final GameMode oldMode;
        final double health;
        final int food, level;
        final float saturation, exp;
        final List<PotionEffect> effects;
        final List<TaskPoint> tasks = new ArrayList<>();
        final Map<TaskPoint,Integer> timesAssigned = new HashMap<>();
        final Set<TaskPoint> finished = new HashSet<>();
        final Map<TaskPoint, Long> nextTaskAt = new HashMap<>();
        final Map<TaskPoint, Set<Location>> mined = new HashMap<>();
        final Map<TaskPoint, Integer> deposited = new HashMap<>();
        final Map<TaskPoint, Set<Location>> hitTargets = new HashMap<>();
        final Map<TaskPoint, Integer> codCaught = new HashMap<>();
        final Map<TaskPoint, Set<Location>> placedWires = new HashMap<>();
        final Map<TaskPoint, CrystalLab.Run> labs = new HashMap<>();
        Location digging;
        int completedTasks;
        boolean alive = true;
        long nextKillAt;
        Participant(Player p, boolean killer) {
            this.id = p.getUniqueId(); this.killer = killer;
            PlayerInventory inv = p.getInventory();
            this.inventory = inv.getStorageContents().clone();
            this.armor = inv.getArmorContents().clone();
            this.offhand = inv.getItemInOffHand().clone();
            this.oldMode = p.getGameMode(); this.health = p.getHealth();
            this.food = p.getFoodLevel(); this.saturation = p.getSaturation();
            this.level = p.getLevel(); this.exp = p.getExp();
            this.effects = new ArrayList<>(p.getActivePotionEffects());
        }
        void restore(Player p) {
            p.setGameMode(oldMode);
            p.getInventory().setStorageContents(inventory);
            p.getInventory().setArmorContents(armor);
            p.getInventory().setItemInOffHand(offhand);
            p.setHealth(Math.min(health, p.getMaxHealth()));
            p.setFoodLevel(food); p.setSaturation(saturation);
            p.setLevel(level); p.setExp(exp);
            for (PotionEffect effect : p.getActivePotionEffects()) p.removePotionEffect(effect.getType());
            for (PotionEffect effect : effects) p.addPotionEffect(effect);
            p.updateInventory();
        }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        stoneKey = new NamespacedKey(this, "tower_stone");
        controlKey = new NamespacedKey(this, "killer_control");
        taskCoalKey = new NamespacedKey(this, "task_coal");
        recoveryFile = new File(getDataFolder(), "recovery.yml");
        recovery = YamlConfiguration.loadConfiguration(recoveryFile);
        recoverCoal();
        if (Bukkit.getPluginManager().isPluginEnabled("AuthMe"))
            Bukkit.getPluginManager().registerEvents(new AuthEvents(), this);
        loadTasks();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, this::markers, 10L, 10L);
        getLogger().info("AmongTasks enabled: server-only roles, tasks, bodies and meetings.");
    }

    @Override public void onDisable() { finish(null); cleanupPendingTower(); removeDisplays(previews); }

    private int setting(String key, int fallback, int min, int max) {
        return Math.max(min, Math.min(max, getConfig().getInt("game." + key, fallback)));
    }

    private void loadTasks() {
        taskPoints.clear();
        for (Object entry : getConfig().getList("tasks", List.of())) {
            try {
                if (entry instanceof Map<?, ?> map) {
                    String name = String.valueOf(map.get("name"));
                    String world = String.valueOf(map.get("world"));
                    if (name.isBlank() || world.isBlank() || name.equals("null") || world.equals("null"))
                        throw new IllegalArgumentException("missing name or world");
                    if (name.trim().equalsIgnoreCase("саботаж") || name.trim().equalsIgnoreCase("sabotage")) continue;
                    TaskAction action = TaskAction.valueOf(String.valueOf(
                        map.containsKey("action") ? map.get("action") : "BREAK").toUpperCase());
                    Material material = map.containsKey("material")
                        ? Material.matchMaterial(String.valueOf(map.get("material")))
                        : action == TaskAction.PLACE ? Material.STONE : null;
                    if (map.containsKey("material") && (material == null || !material.isBlock()))
                        throw new IllegalArgumentException("unknown block material");
                    int radius = map.containsKey("radius") ? coordinate(map.get("radius")) : 3;
                    if (radius < 1 || radius > 32) throw new IllegalArgumentException("radius must be 1..32");
                    TaskZone zone = null;
                    if (map.get("zone") instanceof Map<?, ?> corners) {
                        zone = new TaskZone(world, coordinate(corners.get("x1")), coordinate(corners.get("y1")),
                            coordinate(corners.get("z1")), coordinate(corners.get("x2")),
                            coordinate(corners.get("y2")), coordinate(corners.get("z2")));
                        if (zone.volume() > 100000) throw new IllegalArgumentException("task zone too large");
                    }
                    if ((action == TaskAction.ANY || action == TaskAction.MINE || action == TaskAction.WIRES
                        || action == TaskAction.RANGE || action == TaskAction.FISH || action == TaskAction.LAB) && zone == null)
                        throw new IllegalArgumentException("zone task needs corners");
                    int x = map.containsKey("x") ? coordinate(map.get("x")) : zone == null ? 0 : (zone.x1 + zone.x2) / 2;
                    int y = map.containsKey("y") ? coordinate(map.get("y")) : zone == null ? 0 : (zone.y1 + zone.y2) / 2;
                    int z = map.containsKey("z") ? coordinate(map.get("z")) : zone == null ? 0 : (zone.z1 + zone.z2) / 2;
                    TaskPoint task = new TaskPoint(name, world, x, y, z, action, material, radius, zone);
                    if (task.lab != null) {
                        World w = Bukkit.getWorld(world);
                        if (w == null || y <= w.getMinHeight() || y + 6 >= w.getMaxHeight()
                            || !zone.contains(new Location(w,x-6,y,z-4))
                            || !zone.contains(new Location(w,x+8,y,z+4)))
                            throw new IllegalArgumentException("Invalid lab world or bounds");
                        int placed = task.lab.functional(w) ? 0 : task.lab.furnish(w);
                        if (placed < 0 || !task.lab.functional(w))
                            throw new IllegalArgumentException("Lab skipped: room changed or space occupied");
                        getLogger().info("Crystal lab at " + x + " " + y + " " + z + " ready. Placed " + placed + " blocks.");
                    }
                    taskPoints.add(task);
                } else if (entry instanceof String line) {
                    // Convert the previous compact format when an admin next edits tasks in-game.
                    String[] part = line.split("\\|", 5);
                    if (part.length != 5) throw new IllegalArgumentException("invalid legacy task");
                    taskPoints.add(new TaskPoint(part[0], part[1], Integer.parseInt(part[2]),
                        Integer.parseInt(part[3]), Integer.parseInt(part[4]), TaskAction.INTERACT, null, 3));
                } else throw new IllegalArgumentException("expected a coordinate entry");
            } catch (IllegalArgumentException ex) { getLogger().warning("Invalid task " + entry + ": " + ex.getMessage()); }
        }
    }

    private int coordinate(Object value) {
        if (value instanceof Number number) return number.intValue();
        return Integer.parseInt(String.valueOf(value));
    }

    private Set<Location> blocksOf(TaskZone zone, Material... materials) {
        Set<Material> wanted = Set.of(materials);
        Set<Location> found = new HashSet<>();
        World world = Bukkit.getWorld(zone.world);
        if (world == null) return found;
        for (int x = Math.min(zone.x1, zone.x2); x <= Math.max(zone.x1, zone.x2); x++)
            for (int y = Math.min(zone.y1, zone.y2) - 1; y <= Math.max(zone.y1, zone.y2) + 3; y++)
                for (int z = Math.min(zone.z1, zone.z2); z <= Math.max(zone.z1, zone.z2); z++) {
                    Block block = world.getBlockAt(x, y, z);
                    if (wanted.contains(block.getType())) found.add(block.getLocation());
                }
        return found;
    }

    private boolean ready(CommandSender sender) {
        restoreUnusedCoal();
        if (!openedCoal.isEmpty()) {
            sender.sendMessage(PREFIX + "Освободи место в шахте для восстановления угля.");
            return false;
        }
        taskTargets.clear(); taskBarrels.clear(); circuits.clear();
        String world = getConfig().getString("house.world", "");
        String buttonWorld = getConfig().getString("meeting-button.world", "");
        if (world.isBlank() || Bukkit.getWorld(world) == null) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Укажи углы главного дома: /as pos1 и /as pos2.");
            return false;
        }
        if (!world.equals(buttonWorld)) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Укажи каменную кнопку в этом мире: /as button.");
            return false;
        }
        Block button = Bukkit.getWorld(world).getBlockAt(getConfig().getInt("meeting-button.x"),
            getConfig().getInt("meeting-button.y"), getConfig().getInt("meeting-button.z"));
        if (button.getType() != Material.STONE_BUTTON || !inHouse(button.getLocation())) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Кнопка должна быть каменной и находиться внутри главного дома.");
            return false;
        }
        if (taskPoints.stream().noneMatch(t -> t.world.equals(world))) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Добавь хотя бы одно задание: /as task add <название>.");
            return false;
        }
        for (TaskPoint task : taskPoints) {
            if (!task.world.equals(world)) continue;
            if (task.zone != null) {
                if (task.zone.volume() > 100000) {
                    sender.sendMessage(PREFIX + ChatColor.RED + "Проверь границы задания «" + task.name + "».");
                    return false;
                }
                if (task.lab != null && !task.lab.functional(Bukkit.getWorld(world))) {
                    sender.sendMessage(PREFIX + "Проверь пульт и колонны лаборатории, затем выполни /as reload.");
                    return false;
                }
                if (task.action == TaskAction.MINE) {
                    Set<Location> ores = blocksOf(task.zone, Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE, Material.COAL_BLOCK);
                    Set<Location> barrels = blocksOf(task.zone, Material.BARREL);
                    if (ores.isEmpty() || barrels.size() != 1) {
                        sender.sendMessage(PREFIX + ChatColor.RED + "В зоне «" + task.name
                            + "» нужны угольные блоки и ровно одна бочка."); return false;
                    }
                    taskTargets.put(task, ores);
                    taskBarrels.put(task, barrels.iterator().next());
                } else if (task.action == TaskAction.WIRES) {
                    Set<Location> lamps = blocksOf(task.zone, Material.REDSTONE_LAMP);
                    if (lamps.size() < 2) { sender.sendMessage(PREFIX + ChatColor.RED
                        + "В зоне «" + task.name + "» нужно хотя бы две редстоуновые лампы."); return false; }
                    taskTargets.put(task, lamps);
                    Map<Location, BlockData> baseline = new HashMap<>();
                    for (Location point : blocksOf(task.zone, Material.REDSTONE_LAMP, Material.REDSTONE_WIRE,
                            Material.REPEATER, Material.COMPARATOR))
                        baseline.put(point, point.getBlock().getBlockData().clone());
                    circuits.put(task, baseline);
                } else if (task.action == TaskAction.RANGE) {
                    Set<Location> targets = blocksOf(task.zone, Material.TARGET);
                    if (targets.isEmpty()) { sender.sendMessage(PREFIX + ChatColor.RED
                        + "В зоне «" + task.name + "» нужна хотя бы одна мишень."); return false; }
                    taskTargets.put(task, targets);
                } else if (task.action == TaskAction.FISH
                    && blocksOf(task.zone, Material.WATER).isEmpty()) {
                    sender.sendMessage(PREFIX + ChatColor.RED + "В зоне «" + task.name + "» нужна вода."); return false;
                }
                continue;
            }
            Block target = Bukkit.getWorld(world).getBlockAt(task.x, task.y, task.z);
            if (task.action == TaskAction.PLACE && !target.getType().isAir()) {
                sender.sendMessage(PREFIX + ChatColor.RED + "Для задания «" + task.name + "» место установки должно быть пустым.");
                return false;
            }
            if (task.action != TaskAction.PLACE && target.getType().isAir()) {
                sender.sendMessage(PREFIX + ChatColor.RED + "Для задания «" + task.name + "» нужен существующий блок.");
                return false;
            }
            if (task.action == TaskAction.BREAK && task.material != null && target.getType() != task.material) {
                sender.sendMessage(PREFIX + ChatColor.RED + "Блок задания «" + task.name + "» должен быть " + task.material + ".");
                return false;
            }
        }
        if (!world.equals(getConfig().getString("tower.world", ""))) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Укажи основание башни: /as tower.");
            return false;
        }
        Block base = towerBase();
        if (base == null || !base.getType().isSolid()) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Под башней должен быть твёрдый блок основания.");
            return false;
        }
        int height = towerHeight();
        for (int i = 0; i < height; i++) {
            if (!base.getRelative(0, i + 1, 0).getType().isAir()) {
                sender.sendMessage(PREFIX + ChatColor.RED + "Над основанием башни нужно " + height + " свободных блоков.");
                return false;
            }
        }
        if (!world.equals(getConfig().getString("sabotage.zone.world", ""))) {
            sender.sendMessage(PREFIX + ChatColor.RED + "Укажи зону саботажа: /as sabotage pos1 и pos2.");
            return false;
        }
        if (!sabotageZoneReady(sender)) return false;
        return true;
    }

    private int towerHeight() { return Math.max(1, Math.min(128, getConfig().getInt("tower.height", 18))); }

    private Block towerBase() {
        World w = Bukkit.getWorld(getConfig().getString("tower.world", ""));
        return w == null ? null : w.getBlockAt(getConfig().getInt("tower.x"),
            getConfig().getInt("tower.y") - 1, getConfig().getInt("tower.z"));
    }

    private boolean inSabotageZone(Location l) {
        if (!l.getWorld().getName().equals(getConfig().getString("sabotage.zone.world", ""))) return false;
        int x1 = getConfig().getInt("sabotage.zone.x1"), x2 = getConfig().getInt("sabotage.zone.x2");
        int y1 = getConfig().getInt("sabotage.zone.y1"), y2 = getConfig().getInt("sabotage.zone.y2");
        int z1 = getConfig().getInt("sabotage.zone.z1"), z2 = getConfig().getInt("sabotage.zone.z2");
        return l.getBlockX() >= Math.min(x1, x2) && l.getBlockX() <= Math.max(x1, x2)
            && l.getBlockY() >= Math.min(y1, y2) - 1 && l.getBlockY() <= Math.max(y1, y2) + 3
            && l.getBlockZ() >= Math.min(z1, z2) && l.getBlockZ() <= Math.max(z1, z2);
    }

    private boolean woodenPlate(Material material) {
        String name = material.name();
        return name.endsWith("_PRESSURE_PLATE") && !name.equals("STONE_PRESSURE_PLATE")
            && !name.equals("POLISHED_BLACKSTONE_PRESSURE_PLATE")
            && !name.equals("LIGHT_WEIGHTED_PRESSURE_PLATE")
            && !name.equals("HEAVY_WEIGHTED_PRESSURE_PLATE");
    }

    private boolean sabotageZoneReady(CommandSender sender) {
        World world = Bukkit.getWorld(getConfig().getString("sabotage.zone.world", ""));
        if (world == null) return false;
        int x1 = getConfig().getInt("sabotage.zone.x1"), x2 = getConfig().getInt("sabotage.zone.x2");
        int rawY1 = getConfig().getInt("sabotage.zone.y1"), rawY2 = getConfig().getInt("sabotage.zone.y2");
        int y1 = Math.min(rawY1, rawY2) - 1, y2 = Math.max(rawY1, rawY2) + 3;
        int z1 = getConfig().getInt("sabotage.zone.z1"), z2 = getConfig().getInt("sabotage.zone.z2");
        long volume = (long) (Math.abs(x1 - x2) + 1) * (Math.abs(y1 - y2) + 1) * (Math.abs(z1 - z2) + 1);
        if (volume > 100000) { sender.sendMessage(PREFIX + ChatColor.RED + "Зона саботажа слишком велика."); return false; }
        repairPlates.clear(); repairLamps.clear();
        int lamps = 0, plates = 0;
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    Material type = world.getBlockAt(x, y, z).getType();
                    if (type == Material.REDSTONE_LAMP) { lamps++; repairLamps.add(new Location(world,x,y,z)); }
                    if (woodenPlate(type)) { plates++; repairPlates.add(new Location(world,x,y,z)); }
                }
        if (lamps < 1 || plates < 2) {
            sender.sendMessage(PREFIX + ChatColor.RED + "В зоне саботажа нужны хотя бы одна редстоуновая лампа и две деревянные плиты.");
            return false;
        }
        return true;
    }

    private boolean inHouse(Location l) {
        if (!l.getWorld().getName().equals(getConfig().getString("house.world", ""))) return false;
        int x1 = getConfig().getInt("house.x1"), x2 = getConfig().getInt("house.x2");
        int y1 = getConfig().getInt("house.y1"), y2 = getConfig().getInt("house.y2");
        int z1 = getConfig().getInt("house.z1"), z2 = getConfig().getInt("house.z2");
        return l.getBlockX() >= Math.min(x1, x2) && l.getBlockX() <= Math.max(x1, x2)
            && l.getBlockY() >= Math.min(y1, y2) - 2 && l.getBlockY() <= Math.max(y1, y2) + 4
            && l.getBlockZ() >= Math.min(z1, z2) && l.getBlockZ() <= Math.max(z1, z2);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase()) {
            case "startas" -> { start(sender, false, false); return true; }
            case "asvote" -> { vote(sender, args); return true; }
            case "astasks" -> { showTasks(sender); return true; }
            case "as" -> {
                if (practice && sender instanceof Player p && players.containsKey(p.getUniqueId())
                    && args.length == 1 && args[0].equalsIgnoreCase("sabotage")) { startSabotage(p); return true; }
                configure(sender, args); return true; }
            default -> { return false; }
        }
    }

    private void start(CommandSender sender, boolean training, boolean all) {
        if (!sender.hasPermission("amongtasks.admin")) { sender.sendMessage(PREFIX + "Нет прав."); return; }
        if (phase != Phase.IDLE) { sender.sendMessage(PREFIX + "Раунд уже идёт."); return; }
        cleanupPendingTower();
        if (!ready(sender)) return;
        round++;
        gameWorld = getConfig().getString("house.world");
        List<Player> online = Bukkit.getOnlinePlayers().stream()
            .filter(p -> (!training || p.equals(sender)) && p.getWorld().getName().equals(gameWorld) && p.getGameMode() != GameMode.SPECTATOR
                && authenticated(p))
            .collect(Collectors.toCollection(ArrayList::new));
        if (online.isEmpty()) { sender.sendMessage(PREFIX + "В мире игры нет доступных участников. Проверь мир и режим игры."); return; }
        for (Player p : online) {
            if (recovery.getConfigurationSection("players." + p.getUniqueId()) != null) {
                recover(p);
                if (recovery.getConfigurationSection("players." + p.getUniqueId()) != null) {
                    sender.sendMessage(PREFIX + ChatColor.RED + "Сначала восстанови инвентарь " + p.getName() + ".");
                    return;
                }
            }
        }
        Collections.shuffle(online);
        // Decide once at round start. Disconnects must never turn a match into practice.
        practice = training || online.size() == 1;
        int killers = practice ? 0 : online.size() > 7 ? 2 : 1;
        for (int i = 0; i < online.size(); i++) {
            Player p = online.get(i);
            p.closeInventory();
            Participant data = new Participant(p, i < killers);
            players.put(data.id, data);
        }
        startAssignments(all);
        if (!saveSnapshots()) {
            for (UUID id : players.keySet()) recovery.set("players." + id, null);
            waiting.clear(); rotating = false; players.clear();
            sender.sendMessage(PREFIX + ChatColor.RED + "Не удалось сохранить инвентари. Раунд не запущен.");
            return;
        }
        phase = Phase.COUNTDOWN;
        try {
            prepareRound(online, sender, killers);
        } catch (RuntimeException error) {
            getLogger().log(java.util.logging.Level.SEVERE, "Round initialization failed", error);
            finish("§cНе удалось запустить раунд. Вещи возвращены.");
        }
    }

    // The order of the queue is independent of roles. A player rejoins at
    // the tail after completion, while each task has at most one active owner.
    private void startAssignments(boolean all) {
        rotating = !all;
        waiting.clear();
        List<UUID> ids = new ArrayList<>(players.keySet());
        Collections.shuffle(ids);
        if (all) {
            for (Participant data : players.values()) for (TaskPoint task : taskPoints)
                if (task.world.equals(gameWorld)) data.tasks.add(task);
        } else {
            waiting.addAll(ids);
            fillVacancies();
        }
    }

    private List<Participant> fillVacancies() {
        List<Participant> assigned = new ArrayList<>();
        if (!rotating || waiting.isEmpty() || sabotageActive) return assigned;
        Set<TaskPoint> busy = new HashSet<>();
        for (Participant other : players.values()) if (other.alive) {
            busy.addAll(other.tasks);
            busy.addAll(other.placedWires.keySet());
            // Wait until the previous owner has stepped out of the work area.
            for (TaskPoint t : other.finished) if (!other.nextTaskAt.containsKey(t)) busy.add(t);
        }
        List<TaskPoint> free = new ArrayList<>();
        for (TaskPoint t : taskPoints) if (t.world.equals(gameWorld) && !busy.contains(t)) free.add(t);
        Collections.shuffle(free);
        for (var it = waiting.iterator(); it.hasNext();) {
            Participant data = players.get(it.next());
            if (data == null || !data.alive || !data.tasks.isEmpty()) { it.remove(); continue; }
            TaskPoint next = free.stream().filter(t -> !data.finished.contains(t))
                .min(java.util.Comparator.comparingInt(t -> data.timesAssigned.getOrDefault(t,0))).orElse(null);
            if (next == null) continue;
            free.remove(next);
            data.tasks.add(next);
            data.timesAssigned.merge(next,1,Integer::sum);
            assigned.add(data);
            it.remove();
        }
        return assigned;
    }

    private void issueNextTasks() {
        for (Participant data : fillVacancies()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p == null) continue;
            TaskPoint task = data.tasks.getFirst();
            supplyTasks(p,data);
            createMarker(p,task);
            p.sendMessage(PREFIX + "§bНовое задание");
            describeTask(p,task);
        }
    }

    private String waitingText(Participant data) {
        if (!rotating) return "§eЗадания обновятся после выхода из зоны";
        for (TaskPoint t : data.finished)
            if (!data.nextTaskAt.containsKey(t)) return "§eВыйди из зоны завершённого задания";
        return "§eЖди свободное задание • место в очереди " + (new ArrayList<>(waiting).indexOf(data.id)+1);
    }

    private void releaseTask(Participant data, TaskPoint task) {
        if (!rotating) return;
        data.tasks.remove(task);
        Map<TaskPoint,UUID> markers = taskMarkers.get(data.id);
        UUID id = markers == null ? null : markers.remove(task);
        Entity marker = id == null ? null : Bukkit.getEntity(id);
        if (marker != null) marker.remove();
        waiting.add(data.id);
    }

    private void prepareRound(List<Player> online, CommandSender sender, int killers) {
        for (Player p : online) {
            Participant data = players.get(p.getUniqueId());
            p.getInventory().clear();
            for (PotionEffect effect : p.getActivePotionEffects()) p.removePotionEffect(effect.getType());
            p.setGameMode(GameMode.SURVIVAL);
            p.setHealth(p.getMaxHealth()); p.setFoodLevel(20);
            if (data.killer || practice) {
                p.getInventory().setItem(0, killerSword());
                p.getInventory().setItem(1, killerControl());
            }
            ItemStack pick = new ItemStack(Material.DIAMOND_PICKAXE);
            ItemMeta pickMeta = pick.getItemMeta();
            pickMeta.setUnbreakable(true);
            pickMeta.setDisplayName("§bКирка для заданий");
            pick.setItemMeta(pickMeta);
            p.getInventory().addItem(pick);
            supplyTasks(p,data);
            p.sendMessage(PREFIX + (practice ? "§bТРЕНИРОВКА §f• За задание получишь 2 камня для башни."
                : data.killer ? ChatColor.RED + "Ты ПРЕДАТЕЛЬ. Союзник скрыт даже от тебя."
                : ChatColor.GREEN + "Ты МИРНЫЙ. Выполняй задания и найди предателя."));
            p.sendMessage(PREFIX + ChatColor.AQUA + "Твои задания (подсветка видна только тебе):");
            if (data.tasks.isEmpty()) p.sendMessage(PREFIX + waitingText(data));
            for (TaskPoint task : data.tasks) describeTask(p,task);
            p.sendTitle(practice ? "§bТРЕНИРОВКА" : data.killer ? ChatColor.RED + "ПРЕДАТЕЛЬ" : ChatColor.GREEN + "МИРНЫЙ",
                practice ? "§fЗадания • Башня • Саботаж" : data.killer ? ChatColor.GRAY + "Меч откроется после отсчёта и задержки"
                    : ChatColor.GRAY + "Твои задания: /astasks", 10, 50, 10);
        }
        sabotageActive = false; sabotageDigs = 0; plateHoldSeconds = 0;
        towerBuilt = 0; towerAnimating = false; towerDisplay = null; eliminations = 0;
        lastSabotageAt = 0;
        createTaskMarkers();
        roleSeconds = setting("role-seconds", 3, 1, 10);
        secondsLeft = setting("countdown-seconds", 3, 1, 30);
        firstKillAt = 0;
        lastMeetingAt = 0;
        if (practice) {
            online.getFirst().sendMessage(PREFIX + "§aТренировка • ПКМ пультом или /as sabotage для проверки ремонта • /as stop для выхода");
            if (!(sender instanceof Player) || !online.getFirst().equals(sender))
                sender.sendMessage(PREFIX + "Запущена тренировка для " + online.getFirst().getName());
            return;
        }
        sender.sendMessage(PREFIX + "Раунд запущен: " + online.size() + " игроков, " + killers + " предатель(я). Телепортации нет.");
    }

    private void supplyTasks(Player p, Participant data) {
        Map<Material, Integer> placeItems = new HashMap<>();
        for (TaskPoint task : data.tasks) if (task.action == TaskAction.PLACE)
            placeItems.merge(task.material, 1, Integer::sum);
        if (data.tasks.stream().anyMatch(t -> t.action == TaskAction.ANY))
            placeItems.merge(Material.STONE, 16, Integer::sum);
        for (Map.Entry<Material, Integer> item : placeItems.entrySet())
            refill(p,item.getKey(),item.getValue());
        if (data.tasks.stream().anyMatch(t -> t.action == TaskAction.WIRES))
            refill(p,Material.REDSTONE,64);
        if (data.tasks.stream().anyMatch(t -> t.action == TaskAction.RANGE)) {
            ItemStack bow = new ItemStack(Material.BOW);
            ItemMeta bowMeta = bow.getItemMeta(); bowMeta.setUnbreakable(true); bow.setItemMeta(bowMeta);
            if (!p.getInventory().contains(Material.BOW)) p.getInventory().addItem(bow);
            refill(p,Material.ARROW,64);
        }
        if (data.tasks.stream().anyMatch(t -> t.action == TaskAction.FISH)) {
            ItemStack rod = new ItemStack(Material.FISHING_ROD);
            ItemMeta rodMeta = rod.getItemMeta(); rodMeta.setUnbreakable(true); rod.setItemMeta(rodMeta);
            if (!p.getInventory().contains(Material.FISHING_ROD)) p.getInventory().addItem(rod);
        }
    }

    private void describeTask(Player p, TaskPoint task) {
        p.sendMessage(ChatColor.YELLOW + " • " + task.name + ChatColor.GRAY
                + " — " + (task.action == TaskAction.BREAK ? "вскопай блок" : task.action == TaskAction.PLACE
                    ? "поставь " + task.material : task.action == TaskAction.ANY
                    ? "копай, строй или возьми предмет из сундука" : task.action == TaskAction.MINE
                    ? "добудь уголь киркой и сложи его в бочку" : task.action == TaskAction.WIRES
                    ? "соедини все лампы редстоуном" : task.action == TaskAction.RANGE
                    ? "попади во все мишени" : task.action == TaskAction.FISH
                    ? "вылови 5 трески" : task.action == TaskAction.LAB
                    ? "нажми ПКМ по пульту в центре, включи четыре колонны и вернись к пульту" : "нажми ПКМ")
                + " на " + task.x + " " + task.y + " " + task.z);
    }

    private boolean saveSnapshots() {
        // A crash between a world save and the end of a round must not erase the mine.
        List<Map<String,Object>> coal = new ArrayList<>();
        for (var entry : taskTargets.entrySet()) if (entry.getKey().action == TaskAction.MINE) {
            for (Location point : entry.getValue()) coal.add(Map.of("world",point.getWorld().getName(),
                "x",point.getBlockX(),"y",point.getBlockY(),"z",point.getBlockZ(),"type",point.getBlock().getType().name()));
        }
        recovery.set("mine-blocks",coal);
        for (Participant data : players.values()) {
            String path = "players." + data.id + ".";
            recovery.set(path + "inventory", Arrays.asList(data.inventory));
            recovery.set(path + "armor", Arrays.asList(data.armor));
            recovery.set(path + "offhand", data.offhand);
            recovery.set(path + "gamemode", data.oldMode.name());
            recovery.set(path + "health", data.health);
            recovery.set(path + "food", data.food);
            recovery.set(path + "saturation", data.saturation);
            recovery.set(path + "level", data.level);
            recovery.set(path + "exp", data.exp);
            recovery.set(path + "effects", data.effects);
        }
        return persistRecovery();
    }

    private boolean persistRecovery() {
        try {
            var temp = getDataFolder().toPath().resolve("recovery.tmp");
            recovery.save(temp.toFile());
            try {
                java.nio.file.Files.move(temp, recoveryFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                java.nio.file.Files.move(temp, recoveryFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        }
        catch (IOException e) { getLogger().severe("Cannot save inventory recovery: " + e.getMessage()); return false; }
    }

    private void clearSnapshot(UUID id) {
        recovery.set("players." + id, null);
        persistRecovery();
    }

    private void recover(Player p) {
        if (players.containsKey(p.getUniqueId())) return;
        String path = "players." + p.getUniqueId();
        ConfigurationSection section = recovery.getConfigurationSection(path);
        if (section == null) return;
        try {
            p.setGameMode(GameMode.valueOf(section.getString("gamemode", "SURVIVAL")));
            List<?> stored = section.getList("inventory", List.of());
            List<?> armor = section.getList("armor", List.of());
            p.getInventory().setStorageContents(stored.toArray(new ItemStack[0]));
            p.getInventory().setArmorContents(armor.toArray(new ItemStack[0]));
            ItemStack offhand = section.getItemStack("offhand");
            p.getInventory().setItemInOffHand(offhand == null ? new ItemStack(Material.AIR) : offhand);
            p.setHealth(Math.min(section.getDouble("health", p.getMaxHealth()), p.getMaxHealth()));
            p.setFoodLevel(section.getInt("food", 20));
            p.setSaturation((float) section.getDouble("saturation", 5));
            p.setLevel(section.getInt("level", 0));
            p.setExp((float) section.getDouble("exp", 0));
            for (PotionEffect effect : p.getActivePotionEffects()) p.removePotionEffect(effect.getType());
            for (Object effect : section.getList("effects", List.of()))
                if (effect instanceof PotionEffect potion) p.addPotionEffect(potion);
            p.updateInventory();
            p.sendMessage(PREFIX + ChatColor.GREEN + "Вещи восстановлены после прерванного раунда.");
            clearSnapshot(p.getUniqueId());
        } catch (RuntimeException e) {
            getLogger().severe("Cannot restore " + p.getName() + " from recovery.yml: " + e.getMessage());
            p.sendMessage(PREFIX + ChatColor.RED + "Не удалось восстановить инвентарь автоматически. Сообщи администратору.");
        }
    }

    private ItemStack killerSword() {
        ItemStack sword = new ItemStack(Material.IRON_SWORD);
        ItemMeta meta = sword.getItemMeta();
        meta.setDisplayName(ChatColor.RED + "Клинок предателя");
        meta.setLore(List.of(ChatColor.GRAY + "Убивает с одного удара после задержки.",
            ChatColor.DARK_GRAY + "AmongTasks"));
        meta.setUnbreakable(true);
        sword.setItemMeta(meta);
        return sword;
    }

    private boolean isKillerSword(ItemStack item) {
        return item != null && item.getType() == Material.IRON_SWORD && item.hasItemMeta()
            && (ChatColor.RED + "Клинок предателя").equals(item.getItemMeta().getDisplayName());
    }

    private ItemStack killerControl() {
        ItemStack item = new ItemStack(Material.NETHERITE_BLOCK);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.DARK_RED + "Пульт предателя" + ChatColor.GRAY + " • ПКМ");
        meta.setLore(List.of(ChatColor.GRAY + "Открывает саботаж и статус игры."));
        meta.getPersistentDataContainer().set(controlKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isKillerControl(ItemStack item) {
        return item != null && item.getType() == Material.NETHERITE_BLOCK && item.hasItemMeta()
            && item.getItemMeta().getPersistentDataContainer().has(controlKey, PersistentDataType.BYTE);
    }

    private void tick() {
        if (!openedCoal.isEmpty()) {
            restoreUnusedCoal();
            if (phase == Phase.IDLE && openedCoal.isEmpty()) {
                recovery.set("mine-blocks",null);
                persistRecovery();
            }
        }
        if (phase == Phase.IDLE) return;
        refreshTaskCooldowns();
        updateSabotage();
        updateWireTasks();
        if (phase == Phase.PLAYING) issueNextTasks();
        if (phase == Phase.COUNTDOWN) {
            if (roleSeconds > 0 && --roleSeconds > 0) return;
            if (secondsLeft > 0) {
                titleAll(ChatColor.YELLOW + String.valueOf(secondsLeft--), ChatColor.GRAY + "Приготовьтесь", 0, 20, 0);
                soundAll(Sound.BLOCK_NOTE_BLOCK_PLING);
                return;
            }
            phase = Phase.PLAYING;
            long now = System.currentTimeMillis();
            firstKillAt = now + setting("first-kill-cooldown-seconds", 60, 0, 3600) * 1000L;
            for (Participant p : players.values()) p.nextKillAt = firstKillAt;
            titleAll(ChatColor.GREEN + "СТАРТ", ChatColor.GRAY + "Игра началась!", 0, 35, 10);
            soundAll(Sound.ENTITY_PLAYER_LEVELUP);
            if (eliminations > 0) checkWin();
        } else if (phase == Phase.GATHER || phase == Phase.VOTING) {
            Location button = new Location(Bukkit.getWorld(gameWorld), getConfig().getInt("meeting-button.x") + .5,
                getConfig().getInt("meeting-button.y"), getConfig().getInt("meeting-button.z") + .5);
            for (Participant data : players.values()) {
                Player p = Bukkit.getPlayer(data.id);
                if (p == null || !data.alive) continue;
                String hint = !inHouse(p.getLocation()) ? "§c" + directionArrow(p, button) + " В главный дом"
                    : phase == Phase.GATHER ? "§aТы в доме • Ждём остальных"
                    : votes.containsKey(data.id) ? "§aГолос принят" : "§eВыбери игрока в чате или /asvote skip";
                p.sendActionBar(LegacyComponentSerializer.legacySection().deserialize(hint + " §7• §f" + secondsLeft + " с"));
            }
            if (--secondsLeft <= 0) {
                if (phase == Phase.GATHER) {
                    phase = Phase.VOTING;
                    secondsLeft = setting("voting-seconds", 35, 5, 300);
                    broadcast(ChatColor.GOLD + "Голосование началось. В доме: /asvote <ник|skip>. Время: " + secondsLeft + " с.");
                    for (Participant d : players.values()) {
                        Player voter = Bukkit.getPlayer(d.id);
                        if (voter != null && d.alive) ballot(voter);
                    }
                    soundAll(Sound.BLOCK_BELL_USE);
                } else resolveVote();
            }
        }
    }

    private void markers() {
        if (phase != Phase.PLAYING) return;
        for (Participant data : players.values()) {
            if (!data.alive) continue;
            Player p = Bukkit.getPlayer(data.id);
            if (p == null) continue;
            BossBar bar = taskBars.get(data.id);
            if (sabotageActive && !data.killer) {
                String objective = sabotageDigs < sabotageTarget()
                    ? "САБОТАЖ: лампы " + sabotageDigs + "/" + sabotageTarget()
                    : practice ? "Встань на деревянную плиту" : "Два мирных на разных плитах";
                Location center = sabotageGoal(p);
                String arrow = center == null ? "" : directionArrow(p, center) + " ";
                if (bar != null && center != null) {
                    bar.setVisible(!inSabotageZone(p.getLocation()));
                    bar.setTitle("§cСаботаж  §f" + center.getBlockX() + " " + center.getBlockY() + " " + center.getBlockZ());
                    bar.setProgress(Math.min(1, (double)sabotageDigs / sabotageTarget()));
                }
                p.sendActionBar(LegacyComponentSerializer.legacySection().deserialize("§c" + arrow + objective));
                continue;
            }
            if (bar != null && !bar.isVisible()) bar.setVisible(true);
            TaskPoint nearest = null;
            double distance = Double.MAX_VALUE;
            for (TaskPoint task : data.tasks) {
                if (data.finished.contains(task)) continue;
                Location point = task.center();
                if (point == null || !p.getWorld().equals(point.getWorld())) continue;
                double d = p.getLocation().distanceSquared(point);
                if (d < distance) { distance = d; nearest = task; }
            }
            Location goalPoint = nearest == null ? null : objective(p, data, nearest);
            if (goalPoint != null) distance = p.getLocation().distanceSquared(goalPoint);
            String next = nearest == null ? waitingText(data)
                : "§b" + directionArrow(p, goalPoint) + " §f" + nearest.name
                    + " §7• §f" + Math.round(Math.sqrt(distance)) + " блоков"
                    + (progressText(data, nearest).isEmpty() ? "" : " §7• §e" + progressText(data, nearest));
            if (bar != null) {
                bar.setTitle(nearest == null ? waitingText(data)
                    : ChatColor.AQUA + nearest.name + ChatColor.WHITE + " • "
                        + (progressText(data, nearest).isEmpty() ? nearest.x + " " + nearest.y + " " + nearest.z
                            : progressText(data, nearest)));
                bar.setProgress(nearest == null ? 0 : taskProgress(data, nearest, distance));
            }
            if (!data.killer && isStone(p.getInventory().getItemInMainHand())) {
                Block base = towerBase();
                if (base != null && base.getWorld().equals(p.getWorld())) {
                    Location goal = base.getLocation().add(.5,1,.5);
                    next = "§b" + directionArrow(p,goal) + " Башня §f" + towerBuilt + "/" + towerHeight()
                        + " §7• §f" + Math.round(p.getLocation().distance(goal)) + " м §7• ПКМ по основанию";
                    if (bar != null) {
                        bar.setTitle("§bБашня §f" + base.getX() + " " + base.getY() + " " + base.getZ());
                        bar.setProgress((double)towerBuilt/towerHeight());
                    }
                }
            }
            if (data.killer) {
                long wait = Math.max(0, data.nextKillAt - System.currentTimeMillis());
                next = (wait > 0 ? "§cМеч: " + ((wait + 999) / 1000) + " с" : "§aМеч готов")
                    + " §7• " + next;
            }
            p.sendActionBar(LegacyComponentSerializer.legacySection().deserialize(next));
        }
    }

    private Location objective(Player p, Participant data, TaskPoint task) {
        Location here = p.getLocation();
        Location goal = task.center();
        Set<Location> done = switch (task.action) {
            case MINE -> data.mined.getOrDefault(task, Set.of());
            case RANGE -> data.hitTargets.getOrDefault(task, Set.of());
            default -> null;
        };
        if (task.lab != null) {
            CrystalLab.Run run = data.labs.get(task);
            goal = task.lab.target(p.getWorld(), run == null ? CrystalLab.Node.DESK : run.next());
        } else if (done == null) return goal;
        else if (task.action == TaskAction.MINE && done.size() == targetCount(task)) {
            goal = taskBarrels.get(task).clone().add(.5,.5,.5);
        } else if (inTaskZone(here,task)) {
            Location next = taskTargets.getOrDefault(task,Set.of()).stream()
                .filter(location -> !done.contains(location) && !temporarilyChanged.containsKey(location))
                .min(java.util.Comparator.comparingDouble(here::distanceSquared)).orElse(null);
            if (next != null) goal = next.clone().add(.5,.5,.5);
        }
        UUID id = taskMarkers.getOrDefault(data.id, Map.of()).get(task);
        Entity marker = id == null ? null : Bukkit.getEntity(id);
        if (marker != null && !marker.getLocation().equals(goal)) marker.teleport(goal);
        return goal;
    }

    private double taskProgress(Participant data, TaskPoint task, double distance) {
        int count = Math.max(1, targetCount(task));
        double value = switch (task.action) {
            case MINE -> (data.mined.getOrDefault(task,Set.of()).size() + data.deposited.getOrDefault(task,0)) / (2.0 * count);
            case RANGE -> data.hitTargets.getOrDefault(task,Set.of()).size() / (double)count;
            case LAB -> data.labs.containsKey(task) ? (1 + data.labs.get(task).step) / 6.0 : 0;
            case FISH -> data.codCaught.getOrDefault(task,0) / 5.0;
            case WIRES -> litLamps(task) / (double)count;
            default -> 1 - Math.sqrt(distance) / 100;
        };
        return Math.clamp(value,0,1);
    }

    private String directionArrow(Player p, Location target) {
        if (target == null || !p.getWorld().equals(target.getWorld())) return "?";
        double dx = target.getX() - p.getLocation().getX();
        double dz = target.getZ() - p.getLocation().getZ();
        if (dx * dx + dz * dz < 4) return "◎";
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double diff = Math.IEEEremainder(targetYaw - p.getLocation().getYaw(), 360);
        if (diff > -22.5 && diff <= 22.5) return "↑";
        if (diff > 22.5 && diff <= 67.5) return "↗";
        if (diff > 67.5 && diff <= 112.5) return "→";
        if (diff > 112.5 && diff <= 157.5) return "↘";
        if (diff <= -157.5 || diff > 157.5) return "↓";
        if (diff <= -112.5) return "↙";
        if (diff <= -67.5) return "←";
        return "↖";
    }

    private boolean inTaskZone(Location location, TaskPoint task) {
        if (task.zone != null) return task.zone.contains(location);
        if (!location.getWorld().getName().equals(task.world)) return false;
        double dx = location.getX() - (task.x + .5), dz = location.getZ() - (task.z + .5);
        return dx * dx + dz * dz <= task.radius * task.radius
            && Math.abs(location.getY() - task.y) <= task.radius + 2;
    }

    private TaskPoint assignedZone(Participant data, Location action, Location player) {
        for (TaskPoint task : data.tasks)
            if (task.action == TaskAction.ANY && task.zone != null
                && task.zone.contains(action) && task.zone.contains(player)) return task;
        return null;
    }

    private void beginReset(Participant data, TaskPoint task, long now) {
        data.nextTaskAt.putIfAbsent(task, now + setting("task-reset-after-exit-seconds", 25, 1, 600) * 1000L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTaskExit(PlayerMoveEvent event) {
        if (!event.hasChangedBlock()) return;
        Participant data = players.get(event.getPlayer().getUniqueId());
        if (data == null || !data.alive) return;
        for (TaskPoint task : data.finished) {
            if (task.zone != null && inTaskZone(event.getFrom(), task) && !inTaskZone(event.getTo(), task))
                beginReset(data, task, System.currentTimeMillis());
        }
    }

    private void refreshTaskCooldowns() {
        long now = System.currentTimeMillis();
        for (Participant data : players.values()) {
            if (!data.alive) continue;
            Player p = Bukkit.getPlayer(data.id);
            if (p == null) continue;
            refreshPlayerTasks(p, data, now);
        }
    }

    private void refreshPlayerTasks(Player p, Participant data, long now) {
        for (TaskPoint task : new ArrayList<>(data.finished)) {
            if (!inTaskZone(p.getLocation(), task)) beginReset(data, task, now);
            if (now >= data.nextTaskAt.getOrDefault(task, Long.MAX_VALUE)) {
                if (!rotating && task.action == TaskAction.PLACE && !p.getInventory().contains(task.material)
                    && p.getInventory().firstEmpty() < 0) continue;
                if (task.action == TaskAction.MINE && data.mined.getOrDefault(task,Set.of()).stream()
                    .anyMatch(l -> l.getWorld() == p.getWorld() && p.getBoundingBox() != null
                        && org.bukkit.util.BoundingBox.of(l.getBlock()).overlaps(p.getBoundingBox()))) continue;
                data.finished.remove(task);
                data.nextTaskAt.remove(task);
                if (task.action == TaskAction.MINE) {
                    restoreMine(p, data, task);
                    removeTaskCoal(p, task);
                }
                data.hitTargets.remove(task); data.codCaught.remove(task); data.labs.remove(task);
                restoreTaskWires(data, task);
                if (rotating) continue;
                if (task.action == TaskAction.WIRES) refill(p, Material.REDSTONE, 64);
                if (task.action == TaskAction.ANY) refill(p, Material.STONE, 16);
                if (task.action == TaskAction.RANGE && !p.getInventory().contains(Material.ARROW))
                    p.getInventory().addItem(new ItemStack(Material.ARROW, 64));
                if (task.action == TaskAction.PLACE && !p.getInventory().contains(task.material))
                    p.getInventory().addItem(new ItemStack(task.material, 1));
                if (!sabotageActive || data.killer) showTaskMarker(data.id, task, true);
                p.sendMessage(PREFIX + ChatColor.AQUA + "Задание снова доступно: " + task.name);
            }
        }
    }

    private void refill(Player p, Material material, int total) {
        int missing = total;
        for (ItemStack item : p.getInventory().getStorageContents())
            if (item != null && item.getType() == material) missing -= item.getAmount();
        if (missing > 0) p.getInventory().addItem(new ItemStack(material, missing));
    }

    private int targetCount(TaskPoint task) { return taskTargets.getOrDefault(task, Set.of()).size(); }

    private int litLamps(TaskPoint task) {
        int lit = 0;
        for (Location location : taskTargets.getOrDefault(task, Set.of()))
            if (location.getBlock().getBlockData() instanceof org.bukkit.block.data.Lightable light && light.isLit()) lit++;
        return lit;
    }

    private String progressText(Participant data, TaskPoint task) {
        return switch (task.action) {
            case MINE -> data.mined.getOrDefault(task, Set.of()).size() == targetCount(task)
                ? "ПКМ по бочке • нажми на уголь" : "уголь " + data.mined.getOrDefault(task, Set.of()).size() + "/" + targetCount(task)
                + ", в бочке " + data.deposited.getOrDefault(task, 0) + "/" + targetCount(task);
            case WIRES -> "лампы " + litLamps(task) + "/" + targetCount(task);
            case RANGE -> "мишени " + data.hitTargets.getOrDefault(task, Set.of()).size() + "/" + targetCount(task);
            case LAB -> data.labs.containsKey(task) ? data.labs.get(task).hint() : "ПКМ по пульту в центре";
            case FISH -> "треска " + data.codCaught.getOrDefault(task, 0) + "/5";
            default -> "";
        };
    }

    private void updateWireTasks() {
        if (phase != Phase.PLAYING) return;
        for (Participant data : players.values()) {
            if (!data.alive) continue;
            Player p = Bukkit.getPlayer(data.id);
            if (p == null) continue;
            for (TaskPoint task : List.copyOf(data.tasks)) {
                if (task.action != TaskAction.WIRES || data.finished.contains(task) || (sabotageActive && !data.killer)
                    || data.placedWires.getOrDefault(task, Set.of()).isEmpty()
                    || !inTaskZone(p.getLocation(), task) || targetCount(task) == 0
                    || litLamps(task) != targetCount(task)) continue;
                if (completeTask(p, data, task)) Bukkit.getScheduler().runTaskLater(this,
                    () -> { if (players.get(data.id) == data && data.finished.contains(task)) restoreTaskWires(data, task); }, 40L);
            }
        }
    }

    private void restoreTaskWires(Participant data, TaskPoint task) {
        for (Location location : data.placedWires.getOrDefault(task, Set.of())) {
            BlockData original = temporarilyChanged.remove(location);
            if (original != null) location.getBlock().setBlockData(original, true);
        }
        data.placedWires.remove(task);
        resetCircuitIfIdle(task);
    }

    private void resetCircuitIfIdle(TaskPoint task) {
        if (players.values().stream().anyMatch(other -> !other.placedWires.getOrDefault(task,Set.of()).isEmpty())) return;
        for (var entry : circuits.getOrDefault(task, Map.of()).entrySet()) {
            Block block = entry.getKey().getBlock();
            BlockData initial = entry.getValue();
            if (block.getType() == initial.getMaterial() && !block.getBlockData().equals(initial))
                block.setBlockData(initial, false);
        }
    }

    private String taskCoalToken(TaskPoint task) {
        return task.world + ":" + task.x + ":" + task.y + ":" + task.z + ":" + task.name;
    }

    private boolean isTaskCoal(ItemStack item, TaskPoint task) {
        return item != null && item.getType() == Material.COAL && item.hasItemMeta()
            && taskCoalToken(task).equals(item.getItemMeta().getPersistentDataContainer()
                .get(taskCoalKey, PersistentDataType.STRING));
    }

    private void removeTaskCoal(Player p, TaskPoint task) {
        PlayerInventory inventory = p.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++)
            if (isTaskCoal(inventory.getItem(slot), task)) inventory.setItem(slot, null);
    }

    // The shared world must be passable wherever anyone has dug. Only intact
    // coal is overlaid on other clients, never a solid block behind fake air.
    private void sendMineView(Player p, java.util.Collection<Location> locations) {
        Participant viewer = players.get(p.getUniqueId());
        Map<Location,BlockData> blocks = new HashMap<>();
        for (Location point : locations) {
            if (point.getWorld() != p.getWorld()
                || !p.getWorld().isChunkLoaded(point.getBlockX() >> 4, point.getBlockZ() >> 4)) continue;
            BlockData original = openedCoal.get(point);
            boolean dug = viewer != null && viewer.mined.values().stream().anyMatch(set -> set.contains(point));
            blocks.put(point, original != null && !dug ? original : point.getBlock().getBlockData());
        }
        if (!blocks.isEmpty()) p.sendMultiBlockChange(blocks);
    }

    private boolean occupied(Location point) {
        var box = org.bukkit.util.BoundingBox.of(point.getBlock());
        for (Player p : point.getWorld().getPlayers())
            if (p.getGameMode() != GameMode.SPECTATOR && box.overlaps(p.getBoundingBox())) return true;
        return false;
    }

    private void restoreUnusedCoal() {
        if (openedCoal.isEmpty()) return;
        Set<Location> stillMined = new HashSet<>();
        for (Participant participant : players.values())
            for (Set<Location> blocks : participant.mined.values()) stillMined.addAll(blocks);
        openedCoal.entrySet().removeIf(entry -> {
            Location point = entry.getKey();
            if (stillMined.contains(point) || occupied(point)) return false;
            Block b = point.getBlock();
            if (b.isEmpty()) b.setBlockData(entry.getValue(),false);
            return true;
        });
    }

    private void restoreMine(Player p, Participant data, TaskPoint task) {
        data.digging = null;
        Set<Location> mined = data.mined.remove(task);
        data.deposited.remove(task);
        if (mined == null) return;
        restoreUnusedCoal();
        sendMineView(p,mined);
    }

    private void restoreMines(Player p, Participant data) {
        for (TaskPoint task : new ArrayList<>(data.mined.keySet())) restoreMine(p, data, task);
    }

    private void syncCoalSoon(Player p) {
        long epoch = round;
        Bukkit.getScheduler().runTask(this, () -> {
            if (epoch == round && p.isOnline() && !openedCoal.isEmpty())
                sendMineView(p,openedCoal.keySet());
        });
    }

    @EventHandler public void onMineChunk(io.papermc.paper.event.packet.PlayerChunkLoadEvent event) {
        if (openedCoal.isEmpty()) return;
        int cx = event.getChunk().getX(), cz = event.getChunk().getZ();
        if (openedCoal.keySet().stream().anyMatch(l -> l.getWorld() == event.getWorld()
            && (l.getBlockX() >> 4) == cx && (l.getBlockZ() >> 4) == cz)) syncCoalSoon(event.getPlayer());
    }

    // Paper receives the normal left-click even when the real block has already
    // been mined by a different participant. Vanilla won't emit BlockBreak for
    // air, so follow the pickaxe stroke and cancel it on release or target change.
    private void beginCoalDig(Player p, Participant data, Block b) {
        data.digging = null;
        if (b == null || phase != Phase.PLAYING || (sabotageActive && !data.killer)) return;
        Location point = b.getLocation();
        for (TaskPoint task : data.tasks) {
            if (task.action != TaskAction.MINE || !taskTargets.getOrDefault(task,Set.of()).contains(point)
                || data.finished.contains(task) || data.mined.getOrDefault(task,Set.of()).contains(point)
                || !inTaskZone(p.getLocation(),task)) continue;
            if (p.getInventory().getItemInMainHand().getType() != Material.DIAMOND_PICKAXE) {
                if (openedCoal.containsKey(point)) syncCoalSoon(p);
                return;
            }
            data.digging = point;
            Material ore = openedCoal.containsKey(point) ? openedCoal.get(point).getMaterial() : b.getType();
            int ticks = (int)Math.ceil(ore.getHardness() * 30 / 8.0);
            Bukkit.getScheduler().runTaskLater(this, () -> finishCoalDig(p,data,task,point), Math.max(1,ticks));
            return;
        }
    }

    @EventHandler public void abortCoalDig(org.bukkit.event.block.BlockDamageAbortEvent event) {
        Participant data = players.get(event.getPlayer().getUniqueId());
        if (data != null && event.getBlock().getLocation().equals(data.digging)) data.digging = null;
    }

    private void finishCoalDig(Player p, Participant data, TaskPoint task, Location point) {
        // Identity, not coordinate equality: a second swing can target the same block.
        if (data.digging != point || players.get(data.id) != data) return;
        data.digging = null;
        if (!openedCoal.containsKey(point) || !p.isOnline()) return;
        if (phase == Phase.PLAYING && data.alive && !data.finished.contains(task)
            && (!sabotageActive || data.killer) && inTaskZone(p.getLocation(),task)
            && p.getInventory().getItemInMainHand().getType() == Material.DIAMOND_PICKAXE
            && point.clone().add(.5,.5,.5).distanceSquared(p.getEyeLocation()) <= 30)
            collectCoal(p,data,task,point);
        syncCoalSoon(p);
    }

    private void recoverCoal() {
        for (Map<?,?> row : recovery.getMapList("mine-blocks")) {
            World world = Bukkit.getWorld(String.valueOf(row.get("world")));
            Material type = Material.matchMaterial(String.valueOf(row.get("type")));
            if (world == null || (type != Material.COAL_BLOCK && type != Material.COAL_ORE
                && type != Material.DEEPSLATE_COAL_ORE)) continue;
            if (row.get("x") instanceof Number x && row.get("y") instanceof Number y && row.get("z") instanceof Number z) {
                Block b = world.getBlockAt(x.intValue(), y.intValue(), z.intValue());
                if (b.isEmpty()) openedCoal.put(b.getLocation(), type.createBlockData());
            }
        }
        if (!recovery.contains("mine-blocks")) return;
        restoreUnusedCoal();
        if (openedCoal.isEmpty()) { recovery.set("mine-blocks",null); persistRecovery(); }
    }

    private void collectCoal(Player p, Participant data, TaskPoint task, Location point) {
        Set<Location> mined = data.mined.computeIfAbsent(task, unused -> new HashSet<>());
        if (mined.contains(point) || !taskTargets.getOrDefault(task,Set.of()).contains(point)) return;
        Block block = point.getBlock();
        BlockData original = openedCoal.get(point);
        if (original != null && !block.isEmpty()) return;
        if (original == null) original = block.getBlockData();
        Material type = original.getMaterial();
        if (type != Material.COAL_BLOCK && type != Material.COAL_ORE && type != Material.DEEPSLATE_COAL_ORE) return;
        ItemStack coal = new ItemStack(Material.COAL);
        ItemMeta meta = coal.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "Уголь задания • " + task.name);
        meta.getPersistentDataContainer().set(taskCoalKey, PersistentDataType.STRING, taskCoalToken(task));
        coal.setItemMeta(meta);
        if (!p.getInventory().addItem(coal).isEmpty()) {
            p.sendMessage(PREFIX + "Сначала отнеси добытый уголь в бочку."); return;
        }
        mined.add(point);
        data.digging = null;
        if (openedCoal.putIfAbsent(point,original) == null) {
            block.setType(Material.AIR,false);
            // Reapply each nearby viewer's own state after the world update.
            for (Player viewer : point.getWorld().getPlayers()) {
                if (viewer.getLocation().distanceSquared(point) <= 256 * 256) syncCoalSoon(viewer);
            }
        }
        sendMineView(p,Set.of(point));
        p.playSound(point,Sound.BLOCK_STONE_BREAK,.6f,1.1f);
        p.spawnParticle(Particle.BLOCK,point.clone().add(.5,.5,.5),12,.24,.24,.24,original);
        if (mined.size() == targetCount(task)) {
            Location barrel = taskBarrels.get(task);
            p.sendMessage(PREFIX + "§aВесь уголь собран. §fПКМ по бочке на " + barrel.getBlockX() + " "
                + barrel.getBlockY() + " " + barrel.getBlockZ() + ", затем нажми на уголь в инвентаре.");
        }
    }

    private void createTaskMarkers() {
        cleanupTaskMarkers();
        for (Participant data : players.values()) {
            Player owner = Bukkit.getPlayer(data.id);
            if (owner == null) continue;
            BossBar bar = Bukkit.createBossBar(ChatColor.AQUA + "Задания", BarColor.BLUE, BarStyle.SOLID);
            bar.addPlayer(owner);
            taskBars.put(data.id, bar);
            for (TaskPoint task : data.tasks) createMarker(owner,task);
        }
    }

    private void createMarker(Player owner,TaskPoint task) {
        Location point = task.center();
        if (point == null) return;
        BlockDisplay marker = point.getWorld().spawn(point, BlockDisplay.class, display -> {
            display.setBlock(Material.CYAN_STAINED_GLASS.createBlockData());
            display.setTransformation(new Transformation(new Vector3f(-.19f,-.19f,-.19f),
                new Quaternionf(),new Vector3f(.38f),new Quaternionf()));
            display.setVisibleByDefault(false);
            display.setGlowing(true);
            display.setGlowColorOverride(Color.AQUA);
            display.setBrightness(new Display.Brightness(15, 15));
            display.setViewRange(96f);
            display.setPersistent(false);
        });
        owner.showEntity(this, marker);
        taskMarkers.computeIfAbsent(owner.getUniqueId(),unused -> new HashMap<>()).put(task,marker.getUniqueId());
    }

    private void showTaskMarker(UUID playerId, TaskPoint task, boolean visible) {
        Player p = Bukkit.getPlayer(playerId);
        UUID markerId = taskMarkers.getOrDefault(playerId, Map.of()).get(task);
        Entity marker = markerId == null ? null : Bukkit.getEntity(markerId);
        if (p == null || marker == null) return;
        if (visible) p.showEntity(this, marker); else p.hideEntity(this, marker);
    }

    private void cleanupTaskMarkers() {
        for (Map<TaskPoint, UUID> personal : taskMarkers.values())
            for (UUID markerId : personal.values()) {
                Entity marker = Bukkit.getEntity(markerId);
                if (marker != null) marker.remove();
            }
        taskMarkers.clear();
        for (BossBar bar : taskBars.values()) bar.removeAll();
        taskBars.clear();
    }

    private void cleanupTaskFor(UUID playerId) {
        waiting.remove(playerId);
        Map<TaskPoint, UUID> personal = taskMarkers.remove(playerId);
        if (personal != null) for (UUID markerId : personal.values()) {
            Entity marker = Bukkit.getEntity(markerId);
            if (marker != null) marker.remove();
        }
        BossBar bar = taskBars.remove(playerId);
        if (bar != null) bar.removeAll();
        UUID sabotageMarker = sabotageMarkers.remove(playerId);
        if (sabotageMarker != null) {
            Entity marker = Bukkit.getEntity(sabotageMarker);
            if (marker != null) marker.remove();
        }
        if (sabotageBar != null) {
            Player p = Bukkit.getPlayer(playerId);
            if (p != null) sabotageBar.removePlayer(p);
        }
    }

    private void configure(CommandSender sender, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage(PREFIX + "/as pos1, pos2, button, tower, sabotage pos1|pos2");
            sender.sendMessage(PREFIX + "/as task pos1, pos2, mine|wires|range|fish <название>");
            sender.sendMessage(PREFIX + "/as task add <название>, list, remove <номер>");
            sender.sendMessage(PREFIX + "/as task addplace <материал> <название> — старый точечный формат");
            sender.sendMessage(PREFIX + "/as check • /as preview • /as practice [all] • /as status • /as stop • /as reload");
            sender.sendMessage(PREFIX + "/startas • /astasks • /asvote <ник|skip>");
            return;
        }
        if (args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(PREFIX + "Фаза: " + phase + ", игроков: " + players.size()
                + ", заданий на карте: " + taskPoints.size() + ", башня: " + towerBuilt + "/" + towerHeight()
                + ", выполнено мирными: " + players.values().stream()
                    .filter(data -> !data.killer).mapToInt(data -> data.completedTasks).sum()
                + ", саботаж: " + (sabotageActive ? sabotageDigs + "/" + sabotageTarget() : "нет"));
            return;
        }
        if (!sender.hasPermission("amongtasks.admin")) { sender.sendMessage(PREFIX + "Нет прав."); return; }
        if (phase != Phase.IDLE && !args[0].equalsIgnoreCase("stop")) {
            sender.sendMessage(PREFIX + "Настройку карты меняй после завершения раунда."); return;
        }
        switch (args[0].toLowerCase()) {
            case "check" -> {
                cleanupPendingTower();
                if (ready(sender)) {
                    sender.sendMessage(PREFIX + "§aКарта готова. Кнопка, дом, башня и саботаж проверены.");
                    for (TaskPoint t : taskPoints) if (t.world.equals(getConfig().getString("house.world")))
                        sender.sendMessage("§b • " + t.name + " §7" + t.action + " §f" + switch (t.action) {
                            case LAB -> "Пульт и 4 колонны";
                            case FISH -> "5 тресок";
                            case MINE -> "Уголь • " + targetCount(t) + "  Бочка • 1";
                            case RANGE -> "Мишени • " + targetCount(t);
                            case WIRES -> "Лампы • " + targetCount(t);
                            default -> "Готово";
                        });
                    sender.sendMessage("§c • Саботаж §fЛампы • " + repairLamps.size() + "  Плиты • " + repairPlates.size());
                }
            }
            case "practice" -> {
                if (!(sender instanceof Player)) { sender.sendMessage("Команда только для игрока."); return; }
                if (args.length > 2 || (args.length == 2 && !args[1].equalsIgnoreCase("all"))) {
                    sender.sendMessage(PREFIX + "/as practice или /as practice all"); return;
                }
                start(sender, true, args.length == 2);
            }
            case "preview" -> previewTower(sender);
            case "stop" -> { if (phase == Phase.IDLE) sender.sendMessage(PREFIX + "Раунд не идёт.");
                else finish(ChatColor.YELLOW + "Раунд остановлен администратором."); }
            case "reload" -> { if (phase != Phase.IDLE) { sender.sendMessage(PREFIX + "Останови раунд перед перезагрузкой."); return; }
                reloadConfig(); loadTasks(); sender.sendMessage(PREFIX + "Конфигурация загружена."); }
            case "pos1", "pos2" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Эта команда только для игрока."); return; }
                int corner = args[0].equalsIgnoreCase("pos1") ? 1 : 2;
                String world = getConfig().getString("house.world", "");
                if (corner == 2 && !world.isBlank() && !world.equals(p.getWorld().getName())) {
                    sender.sendMessage(PREFIX + "Оба угла должны быть в одном мире."); return;
                }
                getConfig().set("house.world", p.getWorld().getName());
                getConfig().set("house.x" + corner, p.getLocation().getBlockX());
                getConfig().set("house.y" + corner, p.getLocation().getBlockY());
                getConfig().set("house.z" + corner, p.getLocation().getBlockZ());
                saveConfig();
                sender.sendMessage(PREFIX + "Угол " + corner + " сохранён: " + p.getLocation().getBlockX()
                    + ", " + p.getLocation().getBlockY() + ", " + p.getLocation().getBlockZ());
            }
            case "button" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Эта команда только для игрока."); return; }
                Block b = p.getTargetBlockExact(7);
                if (b == null || b.getType() != Material.STONE_BUTTON) {
                    sender.sendMessage(PREFIX + "Посмотри на каменную кнопку на расстоянии до 7 блоков."); return;
                }
                getConfig().set("meeting-button.world", b.getWorld().getName());
                getConfig().set("meeting-button.x", b.getX());
                getConfig().set("meeting-button.y", b.getY());
                getConfig().set("meeting-button.z", b.getZ());
                saveConfig(); sender.sendMessage(PREFIX + "Кнопка сбора сохранена.");
            }
            case "tower" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Посмотри на основание башни в игре."); return; }
                Block base = p.getTargetBlockExact(7);
                if (base == null || base.getType().isAir()) { sender.sendMessage(PREFIX + "Посмотри на твёрдый блок основания."); return; }
                getConfig().set("tower.world", base.getWorld().getName());
                getConfig().set("tower.x", base.getX());
                getConfig().set("tower.y", base.getY() + 1);
                getConfig().set("tower.z", base.getZ());
                saveConfig(); sender.sendMessage(PREFIX + "Основание башни сохранено. Над ним нужно 18 свободных блоков.");
            }
            case "sabotage" -> {
                if (!(sender instanceof Player p) || args.length < 2
                    || (!args[1].equalsIgnoreCase("pos1") && !args[1].equalsIgnoreCase("pos2"))) {
                    sender.sendMessage(PREFIX + "Встань в угол зоны и введи /as sabotage pos1 или pos2."); return;
                }
                int corner = args[1].equalsIgnoreCase("pos1") ? 1 : 2;
                String world = getConfig().getString("sabotage.zone.world", "");
                if (corner == 2 && !world.isBlank() && !world.equals(p.getWorld().getName())) {
                    sender.sendMessage(PREFIX + "Оба угла саботажа должны быть в одном мире."); return;
                }
                getConfig().set("sabotage.zone.world", p.getWorld().getName());
                getConfig().set("sabotage.zone.x" + corner, p.getLocation().getBlockX());
                getConfig().set("sabotage.zone.y" + corner, p.getLocation().getBlockY());
                getConfig().set("sabotage.zone.z" + corner, p.getLocation().getBlockZ());
                saveConfig(); sender.sendMessage(PREFIX + "Угол зоны саботажа " + corner + " сохранён.");
            }
            case "task" -> configureTask(sender, args);
            default -> sender.sendMessage(PREFIX + "Неизвестная команда. /as help");
        }
    }

    private void configureTask(CommandSender sender, String[] args) {
        if (args.length < 2) { sender.sendMessage(PREFIX + "/as task pos1 | pos2 | mine|wires|range|fish <название>"); return; }
        if (args.length > 2 && Set.of("саботаж", "sabotage").contains(taskName(args, 2).toLowerCase(java.util.Locale.ROOT))) {
            sender.sendMessage(PREFIX + "Саботаж настраивается отдельно через /as sabotage pos1 и pos2."); return;
        }
        switch (args[1].toLowerCase()) {
            case "pos1", "pos2" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Выделяй углы в игре."); return; }
                Location here = p.getLocation().getBlock().getLocation();
                if (args[1].equalsIgnoreCase("pos1")) {
                    taskPos1.put(p.getUniqueId(), here);
                    taskPos2.remove(p.getUniqueId());
                    sender.sendMessage(PREFIX + "Первый угол задания: " + here.getBlockX() + " "
                        + here.getBlockY() + " " + here.getBlockZ() + ". Теперь встань в другой угол: /as task pos2");
                } else {
                    Location first = taskPos1.get(p.getUniqueId());
                    if (first == null) { sender.sendMessage(PREFIX + "Сначала выдели /as task pos1."); return; }
                    if (!first.getWorld().equals(here.getWorld())) {
                        sender.sendMessage(PREFIX + "Оба угла должны быть в одном мире."); return;
                    }
                    TaskZone zone = new TaskZone(here.getWorld().getName(), first.getBlockX(), first.getBlockY(),
                        first.getBlockZ(), here.getBlockX(), here.getBlockY(), here.getBlockZ());
                    if (zone.volume() > 100000) { sender.sendMessage(PREFIX + "Зона слишком велика."); return; }
                    taskPos2.put(p.getUniqueId(), here);
                    sender.sendMessage(PREFIX + "Второй угол: " + here.getBlockX() + " " + here.getBlockY()
                        + " " + here.getBlockZ() + ". Сохрани: /as task mine|wires|range|fish <название>");
                }
            }
            case "list" -> {
                if (taskPoints.isEmpty()) { sender.sendMessage(PREFIX + "Заданий пока нет."); return; }
                for (int i = 0; i < taskPoints.size(); i++) {
                    TaskPoint t = taskPoints.get(i);
                    sender.sendMessage(PREFIX + (i + 1) + ". " + t.name + " — " + t.action + " "
                        + t.world + " " + (t.zone == null ? t.x + " " + t.y + " " + t.z
                            : "[" + t.zone.x1 + " " + t.zone.y1 + " " + t.zone.z1 + "]…["
                                + t.zone.x2 + " " + t.zone.y2 + " " + t.zone.z2 + "]"));
                }
            }
            case "clear" -> {
                if (sender instanceof Player p) { taskPos1.remove(p.getUniqueId()); taskPos2.remove(p.getUniqueId()); }
                sender.sendMessage(PREFIX + "Выделение сброшено.");
            }
            case "mine", "wires", "range", "fish" -> addTypedTask(sender, args);
            case "add" -> {
                if (!(sender instanceof Player p) || args.length < 3) {
                    sender.sendMessage(PREFIX + "Смотри на блок и введи /as task add <название>."); return;
                }
                String name = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length))
                    .replace('|', ' ').trim();
                if (name.length() >= 2 && ((name.startsWith("'") && name.endsWith("'"))
                    || (name.startsWith("\"") && name.endsWith("\"")))) name = name.substring(1, name.length() - 1).trim();
                if (name.length() > 40) name = name.substring(0, 40);
                if (name.isBlank()) { sender.sendMessage(PREFIX + "Укажи название задания."); return; }
                Location first = taskPos1.get(p.getUniqueId()), second = taskPos2.get(p.getUniqueId());
                if (first != null && second == null) {
                    sender.sendMessage(PREFIX + "Сначала выдели второй угол: /as task pos2."); return;
                }
                if (first != null) {
                    TaskZone zone = new TaskZone(first.getWorld().getName(), first.getBlockX(), first.getBlockY(),
                        first.getBlockZ(), second.getBlockX(), second.getBlockY(), second.getBlockZ());
                    if (zone.volume() > 100000) { sender.sendMessage(PREFIX + "Зона слишком велика."); return; }
                    for (TaskPoint t : taskPoints) if (t.name.equalsIgnoreCase(name)) {
                        sender.sendMessage(PREFIX + "Задание с таким названием уже есть."); return;
                    }
                    Location center = zone.center();
                    taskPoints.add(new TaskPoint(name, zone.world, center.getBlockX(), center.getBlockY(),
                        center.getBlockZ(), TaskAction.ANY, null, 3, zone));
                    taskPos1.remove(p.getUniqueId()); taskPos2.remove(p.getUniqueId());
                    saveTasks(); sender.sendMessage(PREFIX + "Зона задания добавлена: " + name
                        + ". В раунде назначенный игрок сможет копать, ставить блоки и брать предметы из сундуков.");
                    return;
                }
                Block b = p.getTargetBlockExact(7);
                if (b == null || b.getType().isAir()) { sender.sendMessage(PREFIX + "Посмотри на блок задания или выдели /as task pos1 и pos2."); return; }
                for (TaskPoint t : taskPoints) if (t.matches(b)) {
                    sender.sendMessage(PREFIX + "На этом блоке уже есть задание."); return;
                }
                taskPoints.add(new TaskPoint(name, b.getWorld().getName(), b.getX(), b.getY(), b.getZ(),
                    TaskAction.BREAK, b.getType(), 3));
                saveTasks(); sender.sendMessage(PREFIX + "Задание добавлено: " + name);
            }
            case "addplace" -> {
                if (!(sender instanceof Player p) || args.length < 4) {
                    sender.sendMessage(PREFIX + "Смотри на опорный блок: /as task addplace <материал> <название>."); return;
                }
                Material material = Material.matchMaterial(args[2]);
                if (material == null || !material.isBlock() || material.isAir()) {
                    sender.sendMessage(PREFIX + "Укажи существующий блок, например STONE."); return;
                }
                Block support = p.getTargetBlockExact(7);
                org.bukkit.block.BlockFace face = p.getTargetBlockFace(7);
                if (support == null || face == null) { sender.sendMessage(PREFIX + "Посмотри на опорный блок."); return; }
                Block target = support.getRelative(face);
                if (!target.getType().isAir()) { sender.sendMessage(PREFIX + "Место установки должно быть пустым."); return; }
                for (TaskPoint t : taskPoints) if (t.matches(target)) {
                    sender.sendMessage(PREFIX + "На этом месте уже есть задание."); return;
                }
                String name = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)).replace('|', ' ').trim();
                if (name.length() > 40) name = name.substring(0, 40);
                if (name.isBlank()) { sender.sendMessage(PREFIX + "Укажи название задания."); return; }
                taskPoints.add(new TaskPoint(name, target.getWorld().getName(), target.getX(), target.getY(),
                    target.getZ(), TaskAction.PLACE, material, 3));
                saveTasks(); sender.sendMessage(PREFIX + "Задание на установку добавлено: " + name);
            }
            case "remove" -> {
                if (args.length < 3) { sender.sendMessage(PREFIX + "Укажи номер из /as task list."); return; }
                try {
                    int index = Integer.parseInt(args[2]) - 1;
                    if (index < 0 || index >= taskPoints.size()) throw new NumberFormatException();
                    String name = taskPoints.remove(index).name;
                    saveTasks(); sender.sendMessage(PREFIX + "Задание удалено: " + name);
                } catch (NumberFormatException e) { sender.sendMessage(PREFIX + "Неверный номер задания."); }
            }
            default -> sender.sendMessage(PREFIX + "/as task pos1 | pos2 | mine|wires|range|fish <название>");
        }
    }

    private String taskName(String[] args, int from) {
        String name = String.join(" ", Arrays.copyOfRange(args, from, args.length)).replace('|', ' ').trim();
        if (name.length() >= 2 && ((name.startsWith("'") && name.endsWith("'"))
            || (name.startsWith("\"") && name.endsWith("\"")))) name = name.substring(1, name.length() - 1).trim();
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    private void addTypedTask(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p) || args.length < 3) {
            sender.sendMessage(PREFIX + "Выдели два угла и введи /as task " + args[1] + " <название>."); return;
        }
        Location first = taskPos1.get(p.getUniqueId()), second = taskPos2.get(p.getUniqueId());
        if (first == null || second == null || !first.getWorld().equals(second.getWorld())) {
            sender.sendMessage(PREFIX + "Сначала выдели зону: /as task pos1, затем /as task pos2."); return;
        }
        TaskZone zone = new TaskZone(first.getWorld().getName(), first.getBlockX(), first.getBlockY(),
            first.getBlockZ(), second.getBlockX(), second.getBlockY(), second.getBlockZ());
        if (zone.volume() > 100000) { sender.sendMessage(PREFIX + "Зона слишком велика."); return; }
        String name = taskName(args, 2);
        if (name.isBlank()) { sender.sendMessage(PREFIX + "Укажи название задания."); return; }
        TaskAction action = switch (args[1].toLowerCase()) {
            case "mine" -> TaskAction.MINE;
            case "wires" -> TaskAction.WIRES;
            case "range" -> TaskAction.RANGE;
            default -> TaskAction.FISH;
        };
        if (action == TaskAction.MINE) {
            if (blocksOf(zone, Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE, Material.COAL_BLOCK).isEmpty()
                || blocksOf(zone, Material.BARREL).size() != 1) {
                sender.sendMessage(PREFIX + "Для шахты нужны угольные блоки и ровно одна бочка в зоне."); return;
            }
        } else if (action == TaskAction.WIRES && blocksOf(zone, Material.REDSTONE_LAMP).size() < 2) {
            sender.sendMessage(PREFIX + "Для проводов нужны хотя бы две редстоуновые лампы в зоне."); return;
        } else if (action == TaskAction.RANGE && blocksOf(zone, Material.TARGET).isEmpty()) {
            sender.sendMessage(PREFIX + "Для тира нужна хотя бы одна мишень в зоне."); return;
        } else if (action == TaskAction.FISH && blocksOf(zone, Material.WATER).isEmpty()) {
            sender.sendMessage(PREFIX + "Для рыбалки нужна вода в зоне."); return;
        }
        Location center = zone.center();
        taskPoints.removeIf(t -> t.name.equalsIgnoreCase(name));
        taskPoints.add(new TaskPoint(name, zone.world, center.getBlockX(), center.getBlockY(), center.getBlockZ(),
            action, null, 3, zone));
        taskPos1.remove(p.getUniqueId()); taskPos2.remove(p.getUniqueId());
        saveTasks();
        sender.sendMessage(PREFIX + "Задание «" + name + "» создано: " + action
            + ". Если было старое задание с таким именем, оно заменено. Запусти /startas для проверки.");
    }

    private void saveTasks() {
        getConfig().set("tasks", taskPoints.stream().map(TaskPoint::asConfig).toList());
        saveConfig();
    }

    private void showTasks(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Только для игрока."); return; }
        Participant data = players.get(p.getUniqueId());
        if (data == null) { sender.sendMessage(PREFIX + "Ты не участвуешь в раунде."); return; }
        sender.sendMessage(PREFIX + (data.killer ? ChatColor.RED + "Твои прикрытия:" : ChatColor.AQUA + "Твои задания:"));
        sender.sendMessage(PREFIX + "Выполнено за раунд: " + data.completedTasks);
        sender.sendMessage(PREFIX + "Башня: " + towerBuilt + "/" + towerHeight() + " • основание: "
            + getConfig().getInt("tower.x") + " " + (getConfig().getInt("tower.y") - 1) + " " + getConfig().getInt("tower.z"));
        if (sabotageActive) sender.sendMessage(PREFIX + ChatColor.RED + "Саботаж: "
            + (sabotageDigs < sabotageTarget() ? "вскопайте лампы " + sabotageDigs + "/" + sabotageTarget()
                : practice ? "встань на деревянную плиту" : "встаньте вдвоём на деревянные плиты"));
        if (rotating && data.alive && data.tasks.isEmpty()) sender.sendMessage(PREFIX + waitingText(data));
        List<TaskPoint> listed = new ArrayList<>(data.tasks);
        if (rotating) listed.addAll(data.finished);
        for (TaskPoint task : listed) sender.sendMessage("  " + (data.finished.contains(task)
            ? ChatColor.GREEN + "✔ " + (data.nextTaskAt.containsKey(task)
                ? Math.max(0, (data.nextTaskAt.get(task) - System.currentTimeMillis() + 999)/1000) + " с • " : "выйди из зоны • ")
            : ChatColor.YELLOW + "○ ") + task.name + ChatColor.GRAY
            + " [" + task.action + "] (" + task.x + ", " + task.y + ", " + task.z + ")"
            + (progressText(data, task).isEmpty() ? "" : ChatColor.AQUA + " — " + progressText(data, task)));
    }

    private boolean meetingButton(Block b) {
        return b != null && b.getType() == Material.STONE_BUTTON
            && b.getWorld().getName().equals(getConfig().getString("meeting-button.world", ""))
            && b.getX() == getConfig().getInt("meeting-button.x")
            && b.getY() == getConfig().getInt("meeting-button.y")
            && b.getZ() == getConfig().getInt("meeting-button.z");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (phase == Phase.IDLE) return;
        if (event.getHand() == org.bukkit.inventory.EquipmentSlot.OFF_HAND) {
            if (players.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
            return;
        }
        Player p = event.getPlayer();
        Participant data = players.get(p.getUniqueId());
        if (data == null || !data.alive) return;
        if (phase == Phase.COUNTDOWN) { event.setCancelled(true); return; }
        if ((event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)
            && (data.killer || practice) && isKillerControl(p.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
            openKillerMenu(p);
            return;
        }
        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            beginCoalDig(p,data,event.getClickedBlock());
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block b = event.getClickedBlock();
        if (b == null) return;
        if (openedCoal.containsKey(b.getLocation())) {
            event.setCancelled(true);
            syncCoalSoon(p);
            return;
        }
        if (meetingButton(b)) {
            if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
            if (phase != Phase.PLAYING) { p.sendMessage(PREFIX + "Собрание уже идёт или раунд ещё не начался."); return; }
            int cooldown = setting("meeting-cooldown-seconds", 60, 0, 3600);
            long wait = lastMeetingAt + cooldown * 1000L - System.currentTimeMillis();
            if (lastMeetingAt != 0 && wait > 0) {
                p.sendMessage(PREFIX + "Кнопка будет доступна через " + ((wait + 999) / 1000) + " с."); return;
            }
            beginMeeting("кнопка в главном доме");
            return;
        }
        if (phase != Phase.PLAYING) return;
        if (!data.killer && isTowerBlock(b)) {
            event.setCancelled(true);
            placeTowerBlock(p);
            return;
        }
        for (TaskPoint task : data.tasks) {
            if (task.lab == null || !task.world.equals(b.getWorld().getName())) continue;
            CrystalLab.Node node = task.lab.clicked(b);
            if (node == null) continue;
            event.setCancelled(true);
            useLab(p, data, task, node);
            return;
        }
        if (b.getType() == Material.BARREL) {
            for (TaskPoint task : data.tasks) {
                if (task.action == TaskAction.MINE && b.getLocation().equals(taskBarrels.get(task))
                    && inTaskZone(p.getLocation(), task)) {
                    event.setCancelled(true);
                    if (phase == Phase.PLAYING && !data.finished.contains(task)) openTaskBarrel(p, data, task);
                    return;
                }
            }
        }
        if (b.getState() instanceof org.bukkit.block.Container) {
            if (!(b.getState() instanceof org.bukkit.block.Chest)
                || assignedZone(data, b.getLocation(), p.getLocation()) == null) event.setCancelled(true);
            return;
        }
        for (TaskPoint t : data.tasks) {
            if (t.action == TaskAction.INTERACT && t.matches(b)) {
                event.setCancelled(true);
                completeTask(p, data, t);
                return;
            }
        }
    }

    private void useLab(Player p, Participant data, TaskPoint task, CrystalLab.Node node) {
        if (!inTaskZone(p.getLocation(),task)) { p.sendMessage(PREFIX + "Войди в лабораторию."); return; }
        if (data.finished.contains(task)) { p.sendMessage(PREFIX + "Калибровка закончена. Выйди из лаборатории."); return; }
        if (sabotageActive && !data.killer) { p.sendMessage(PREFIX + "Сначала останови саботаж."); return; }
        CrystalLab.Run run = data.labs.get(task);
        if (node == CrystalLab.Node.DESK) {
            if (run != null && run.charged()) {
                if (completeTask(p,data,task)) {
                    task.lab.pulse(p,node);
                    p.sendMessage("§b✦ §fСпектр восстановлен. Все четыре канала работают!");
                }
                return;
            }
            if (run == null) {
                run = new CrystalLab.Run();
                data.labs.put(task,run);
                p.sendMessage("§b✦ §fСпектр сбился. Включи колонны правой кнопкой мыши в указанном порядке.");
            }
            p.sendMessage("§b✦ §fТвой порядок  " + run.route());
        } else if (run == null) {
            p.sendMessage(PREFIX + "Сначала нажми ПКМ по пульту с кристаллом в центре.");
            return;
        } else if (run.charged()) {
            p.sendMessage(PREFIX + "Все четыре канала включены. Подтверди на пульте.");
            return;
        } else if (node != run.next()) {
            run.step = 0;
            p.sendMessage("§cСбой! §fПовтори с начала  " + run.route());
            return;
        } else {
            run.step++;
            p.sendMessage("§a✔ " + run.hint());
        }
        task.lab.pulse(p,node);
        objective(p,data,task);
    }

    private boolean completeTask(Player p, Participant data, TaskPoint task) {
        if (phase != Phase.PLAYING || !data.alive) return false;
        if (rotating && !data.tasks.contains(task)) return false;
        if (task.lab != null && (!data.labs.containsKey(task) || !data.labs.get(task).charged())) return false;
        if (task.action == TaskAction.MINE && (targetCount(task) == 0
            || data.mined.getOrDefault(task, Set.of()).size() != targetCount(task)
            || data.deposited.getOrDefault(task, 0) != targetCount(task))) return false;
        if (!inTaskZone(p.getLocation(), task)) { p.sendMessage(PREFIX + "Подойди ближе к заданию."); return false; }
        if (sabotageActive && !data.killer) { p.sendMessage(PREFIX + ChatColor.RED + "Сначала останови саботаж."); return false; }
        if (data.finished.contains(task)) { p.sendMessage(PREFIX + "Выйди из зоны и дождись повторного задания."); return false; }
        if (!data.killer && !giveStones(p, 2)) {
            p.sendMessage(PREFIX + "Поставь камни в башню, чтобы освободить место для награды."); return false;
        }
        data.finished.add(task);
        data.completedTasks++;
        showTaskMarker(data.id, task, false);
        releaseTask(data,task);
        if (!data.killer) {
            p.sendMessage("§b◆ §fВозьми камень и нажми ПКМ по основанию башни. Стрелка укажет путь.");
        }
        p.sendMessage(PREFIX + ChatColor.GREEN + "Задание выполнено: " + task.name
            + (data.killer ? ChatColor.GRAY + " • Прикрытие, предатель не получает камни" : ChatColor.AQUA + " • +2 резных каменных кирпича"));
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.3f);
        p.spawnParticle(Particle.HAPPY_VILLAGER, task.center(), 14, .3, .4, .3);
        return true;
    }

    private void openTaskBarrel(Player p, Participant data, TaskPoint task) {
        if (data.mined.getOrDefault(task, Set.of()).size() >= targetCount(task)
            && data.deposited.getOrDefault(task, 0) >= targetCount(task)
            && completeTask(p, data, task)) return;
        TaskBarrelHolder holder = new TaskBarrelHolder(task, p.getUniqueId());
        holder.inventory = Bukkit.createInventory(holder, 27, ChatColor.GOLD + "Бочка • "
            + task.name.substring(0, Math.min(20, task.name.length())));
        updateTaskBarrel(holder, data);
        p.openInventory(holder.inventory);
    }

    private void updateTaskBarrel(TaskBarrelHolder holder, Participant data) {
        int deposited = data.deposited.getOrDefault(holder.task, 0);
        ItemStack display = new ItemStack(deposited == 0 ? Material.GRAY_STAINED_GLASS_PANE : Material.COAL,
            Math.max(1, Math.min(64, deposited)));
        ItemMeta meta = display.getItemMeta();
        meta.setDisplayName(ChatColor.YELLOW + "Уголь в бочке: " + deposited + "/" + targetCount(holder.task));
        meta.setLore(List.of(ChatColor.GRAY + "Нажми на добытый уголь в своём инвентаре, чтобы сложить его сюда."));
        display.setItemMeta(meta);
        holder.inventory.setItem(13, display);
    }

    private ItemStack towerStones(int count) {
        ItemStack stack = new ItemStack(towerMaterial(), count);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName("§bКамень башни");
        meta.setLore(List.of("§7ПКМ по основанию или колонне", "§f" + getConfig().getInt("tower.x")
            + " " + (getConfig().getInt("tower.y") - 1) + " " + getConfig().getInt("tower.z")));
        meta.getPersistentDataContainer().set(stoneKey, PersistentDataType.BYTE, (byte)1);
        stack.setItemMeta(meta);
        return stack;
    }

    private boolean isStone(ItemStack stack) {
        return stack != null && stack.getType() == towerMaterial() && stack.hasItemMeta()
            && stack.getItemMeta().getPersistentDataContainer().has(stoneKey, PersistentDataType.BYTE);
    }

    private boolean giveStones(Player p, int amount) {
        PlayerInventory inventory = p.getInventory();
        ItemStack[] slots = inventory.getStorageContents();
        ItemStack reward = towerStones(amount);
        // Prefer a visible hotbar stack, then a free hotbar slot, then backpack.
        for (int start : new int[]{0, 9}) {
            int end = start == 0 ? Math.min(9, slots.length) : slots.length;
            int free = -1;
            for (int slot = start; slot < end; slot++) {
                ItemStack stack = slots[slot];
                if (stack == null || stack.getType().isAir()) {
                    if (free < 0) free = slot;
                } else if (reward.isSimilar(stack) && stack.getAmount() + amount <= stack.getMaxStackSize()) {
                    reward.setAmount(stack.getAmount() + amount);
                    free = slot;
                    break;
                }
            }
            if (free < 0) continue;
            inventory.setItem(free, reward);
            int index = free;
            Bukkit.getScheduler().runTask(this, () -> {
                if (!p.isOnline() || !players.containsKey(p.getUniqueId())) return;
                p.updateInventory();
                if (index >= 9) p.sendMessage(PREFIX + "Камни в рюкзаке. Наведи на них курсор и нажми цифру слота.");
            });
            return true;
        }
        return false;
    }

    private Material towerMaterial() {
        Material material = Material.matchMaterial(getConfig().getString("tower.block", "CHISELED_STONE_BRICKS"));
        return material != null && material.isBlock() && material.isItem() && material.isSolid() && !material.hasGravity()
            && material.getMaxStackSize() >= 2 ? material : Material.CHISELED_STONE_BRICKS;
    }

    private boolean isTowerBlock(Block b) {
        Block base = towerBase();
        if (base == null || !base.getWorld().equals(b.getWorld()) || base.getX() != b.getX() || base.getZ() != b.getZ()) return false;
        return b.getY() >= base.getY() && b.getY() <= base.getY() + towerBuilt;
    }

    private void openKillerMenu(Player p) {
        KillerMenuHolder holder = new KillerMenuHolder();
        Inventory menu = Bukkit.createInventory(holder, 27, ChatColor.DARK_RED + "Пульт предателя");
        holder.inventory = menu;
        int alive = (int) players.values().stream().filter(data -> data.alive).count();
        long wait = Math.max(0, lastSabotageAt + Math.max(0, getConfig().getInt("sabotage.cooldown-seconds", 120)) * 1000L
            - System.currentTimeMillis());
        menu.setItem(11, menuItem(Material.BLACK_WOOL, ChatColor.DARK_RED + "САБОТАЖ",
            sabotageActive ? "Уже идёт" : wait > 0 ? "Доступен через " + ((wait + 999) / 1000) + " с" : "Нажми для запуска"));
        menu.setItem(13, menuItem(Material.YELLOW_CONCRETE, ChatColor.YELLOW + "Игроков осталось: " + alive,
            "Считаются живые игроки"));
        menu.setItem(15, menuItem(Material.GREEN_CONCRETE, ChatColor.GREEN + "Башня: "
            + Math.round(100.0 * towerBuilt / towerHeight()) + "%", towerBuilt + "/" + towerHeight() + " блоков"));
        p.openInventory(menu);
    }

    private ItemStack menuItem(Material material, String name, String detail) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(List.of(ChatColor.GRAY + detail));
        item.setItemMeta(meta);
        return item;
    }

    private void placeTowerBlock(Player p) {
        if (sabotageActive) { p.sendMessage(PREFIX + ChatColor.RED + "Сначала останови саботаж."); return; }
        if (towerAnimating) { p.sendMessage(PREFIX + "Дождись установки предыдущего блока."); return; }
        if (towerBuilt >= towerHeight()) return;
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!isStone(held) || held.getAmount() < 1) {
            p.sendMessage(PREFIX + "Возьми резной камень в руку и нажми ПКМ по основанию башни."); return;
        }
        Block base = towerBase();
        if (base == null) return;
        Block next = base.getRelative(0, towerBuilt + 1, 0);
        if (!next.getType().isAir()) { p.sendMessage(PREFIX + "Следующий уровень башни занят другим блоком."); return; }
        held.setAmount(held.getAmount() - 1);
        if (held.getAmount() <= 0) p.getInventory().setItemInMainHand(new ItemStack(Material.AIR));
        Location target = next.getLocation();
        long epoch = round;
        Location from = target.clone().add(0, 1.5, 0);
        BlockDisplay display = next.getWorld().spawn(from, BlockDisplay.class, d -> {
            d.setBlock(towerMaterial().createBlockData());
            d.setTeleportDuration(12);
            d.setPersistent(false);
        });
        towerDisplay = display.getUniqueId();
        towerAnimating = true;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (round == epoch && display.isValid()) display.teleport(target);
        }, 2L);
        next.getWorld().playSound(next.getLocation(), Sound.BLOCK_STONE_PLACE, 1f, 1.15f);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (round != epoch || !display.getUniqueId().equals(towerDisplay)) return;
            display.remove(); towerDisplay = null; towerAnimating = false;
            Participant builder = players.get(p.getUniqueId());
            if (builder == null || !builder.alive) return;
            if (!next.getType().isAir() || phase != Phase.PLAYING || sabotageActive) {
                p.getInventory().addItem(towerStones(1));
                p.sendMessage(PREFIX + "Установка прервана. Камень возвращён.");
                return;
            }
            next.setType(towerMaterial(), false);
            towerPlaced.add(next.getLocation());
            towerBuilt++;
            next.getWorld().spawnParticle(Particle.END_ROD, target.clone().add(.5, .5, .5), 18, .4, .4, .4);
            broadcast(ChatColor.GREEN + "Башня построена на " + towerBuilt + "/" + towerHeight() + " блоков ("
                + Math.round(100.0 * towerBuilt / towerHeight()) + "%).");
            checkWin();
        }, 14L);
    }

    private void previewTower(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Посмотреть башню можно в игре."); return; }
        Block base = towerBase();
        if (base == null || !p.getWorld().equals(base.getWorld()) || p.getLocation().distanceSquared(base.getLocation()) > 64*64) {
            p.sendMessage(PREFIX + "Подойди к основанию башни и повтори /as preview."); return;
        }
        if (!previews.isEmpty()) { p.sendMessage(PREFIX + "Показ уже идёт."); return; }
        int height = towerHeight();
        for (int i = 1; i <= height; i++) if (!base.getRelative(0,i,0).getType().isAir()) {
            p.sendMessage(PREFIX + "Уровень " + i + " занят."); return;
        }
        long epoch = round;
        p.sendMessage(PREFIX + "§bПоказ башни только для тебя. Блоки исчезнут через 5 секунд после постройки.");
        new org.bukkit.scheduler.BukkitRunnable() {
            int step;
            @Override public void run() {
                if (epoch != round || !p.isOnline() || !p.getWorld().equals(base.getWorld()) || step >= height + 12) {
                    removeDisplays(previews); cancel(); return;
                }
                if (step++ >= height) return;
                Location point = base.getRelative(0,step,0).getLocation();
                BlockDisplay display = base.getWorld().spawn(point.clone().add(0,1.5,0), BlockDisplay.class, d -> {
                    d.setBlock(towerMaterial().createBlockData());
                    d.setTeleportDuration(6); d.setPersistent(false); d.setVisibleByDefault(false);
                });
                previews.add(display.getUniqueId());
                p.showEntity(AmongTasks.this, display);
                Bukkit.getScheduler().runTaskLater(AmongTasks.this, () -> {
                    if (display.isValid()) display.teleport(point);
                }, 2L);
                p.playSound(point, Sound.BLOCK_STONE_PLACE, .7f, 1.1f);
                p.sendActionBar(LegacyComponentSerializer.legacySection().deserialize("§bБашня  §f" + step + " / " + height
                    + "  §a" + Math.round(100.0 * step / height) + "%"));
            }
        }.runTaskTimer(this, 0L, 8L);
    }

    private void removeDisplays(Set<UUID> ids) {
        for (UUID id : ids) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) entity.remove();
        }
        ids.clear();
    }

    private int sabotageTarget() { return Math.max(1, Math.min(500, getConfig().getInt("sabotage.digs-required", 25))); }

    private void startSabotage(Player killer) {
        if (phase != Phase.PLAYING || sabotageActive) { killer.sendMessage(PREFIX + "Сейчас саботаж недоступен."); return; }
        long livingCrew = players.values().stream().filter(data -> data.alive && !data.killer).count();
        if (!practice && livingCrew < 2) { killer.sendMessage(PREFIX + "Для саботажа нужны хотя бы два живых мирных."); return; }
        int cooldown = Math.max(0, getConfig().getInt("sabotage.cooldown-seconds", 120));
        long wait = lastSabotageAt + cooldown * 1000L - System.currentTimeMillis();
        if (lastSabotageAt != 0 && wait > 0) {
            killer.sendMessage(PREFIX + "Саботаж доступен через " + ((wait + 999) / 1000) + " с."); return;
        }
        sabotageActive = true; sabotageDigs = 0; plateHoldSeconds = 0;
        plateSince = 0;
        lastSabotageAt = System.currentTimeMillis();
        sabotageBar = Bukkit.createBossBar(ChatColor.RED + "САБОТАЖ: вскопайте лампы 0/" + sabotageTarget(),
            BarColor.RED, BarStyle.SOLID);
        sabotageBar.setProgress(0);
        killer.sendMessage(PREFIX + ChatColor.RED + "Саботаж запущен.");
        for (Participant data : players.values()) {
            if (data.killer || !data.alive) continue;
            Player p = Bukkit.getPlayer(data.id);
            if (p == null) continue;
            PotionEffect blindness = p.getPotionEffect(PotionEffectType.BLINDNESS);
            PotionEffect slowness = p.getPotionEffect(PotionEffectType.SLOWNESS);
            if (blindness != null) priorBlindness.put(data.id, blindness);
            if (slowness != null) priorSlowness.put(data.id, slowness);
            for (TaskPoint task : data.tasks) showTaskMarker(data.id, task, false);
            applySabotageEffects(p);
            Location center = sabotageGoal(p);
            if (center != null) {
                BlockDisplay marker = center.getWorld().spawn(center, BlockDisplay.class, display -> {
                    display.setBlock(Material.RED_STAINED_GLASS.createBlockData());
                    display.setVisibleByDefault(false);
                    display.setGlowing(true);
                    display.setGlowColorOverride(Color.RED);
                    display.setBrightness(new Display.Brightness(15, 15));
                    display.setViewRange(96f);
                    display.setPersistent(false);
                });
                p.showEntity(this, marker);
                sabotageMarkers.put(data.id, marker.getUniqueId());
            }
            p.sendTitle(ChatColor.RED + "САБОТАЖ", ChatColor.YELLOW + "Вскопайте лампы в зоне саботажа!", 5, 60, 10);
            p.sendMessage(PREFIX + "§cРазбейте лампы " + sabotageTarget() + " раз. "
                + (practice ? "В тренировке достаточно одной плиты." : "Затем встаньте вдвоём на разные деревянные плиты."));
        }
        soundAll(Sound.BLOCK_BELL_USE);
    }

    private void updateSabotage() {
        if (!sabotageActive || sabotageBar == null) return;
        Set<Location> occupiedPlates = new HashSet<>();
        for (Participant data : players.values()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p == null || !data.alive || data.killer) continue;
            applySabotageEffects(p);
            UUID markerId = sabotageMarkers.get(data.id);
            Entity marker = markerId == null ? null : Bukkit.getEntity(markerId);
            Location goal = sabotageGoal(p);
            if (marker != null && goal != null && !marker.getLocation().equals(goal)) marker.teleport(goal);
            if (inSabotageZone(p.getLocation())) {
                if (!sabotageBar.getPlayers().contains(p)) sabotageBar.addPlayer(p);
                if (sabotageDigs >= sabotageTarget() && p.isOnGround()) {
                    Block feet = p.getLocation().getBlock();
                    Block plate = feet;
                    if (woodenPlate(plate.getType()) && inSabotageZone(plate.getLocation())) occupiedPlates.add(plate.getLocation());
                }
            } else sabotageBar.removePlayer(p);
        }
        if (sabotageDigs < sabotageTarget()) {
            sabotageBar.setTitle(ChatColor.RED + "САБОТАЖ: вскопайте лампы " + sabotageDigs + "/" + sabotageTarget());
            sabotageBar.setProgress(Math.min(1, (double) sabotageDigs / sabotageTarget()));
            return;
        }
        int required = practice ? 1 : 2;
        int hold = Math.clamp(getConfig().getInt("sabotage.plate-hold-seconds", 3), 1, 120);
        long now = System.currentTimeMillis();
        if (occupiedPlates.size() < required || phase != Phase.PLAYING) plateSince = 0;
        else if (plateSince == 0) plateSince = now;
        plateHoldSeconds = plateSince == 0 ? 0 : (int)((now - plateSince) / 1000);
        sabotageBar.setTitle("§6Плиты §f" + Math.min(required, occupiedPlates.size()) + "/" + required
            + " §7• §eУдерживайте ещё " + Math.max(0, hold - plateHoldSeconds) + " с");
        sabotageBar.setProgress(plateSince == 0 ? 0 : Math.min(1, (now - plateSince) / (1000.0 * hold)));
        if (plateHoldSeconds >= hold) {
            sabotageActive = false;
            cleanupSabotageMarkers();
            for (Participant data : players.values()) {
                Player p = Bukkit.getPlayer(data.id);
                if (p != null && !data.killer && data.alive) {
                    clearSabotageEffects(p);
                    for (TaskPoint task : data.tasks) if (!data.finished.contains(task)) showTaskMarker(data.id, task, true);
                }
            }
            sabotageBar.removeAll(); sabotageBar = null;
            broadcast(ChatColor.GREEN + "Саботаж остановлен. Задания и башня снова доступны!");
            titleAll(ChatColor.GREEN + "САБОТАЖ ОСТАНОВЛЕН", "", 5, 40, 10);
        }
    }

    private Location sabotageCenter() {
        World world = Bukkit.getWorld(getConfig().getString("sabotage.zone.world", ""));
        if (world == null) return null;
        return new Location(world,
            (getConfig().getInt("sabotage.zone.x1") + getConfig().getInt("sabotage.zone.x2")) / 2.0 + .5,
            (getConfig().getInt("sabotage.zone.y1") + getConfig().getInt("sabotage.zone.y2")) / 2.0 + 1.5,
            (getConfig().getInt("sabotage.zone.z1") + getConfig().getInt("sabotage.zone.z2")) / 2.0 + .5);
    }

    private void cleanupSabotageMarkers() {
        for (UUID markerId : sabotageMarkers.values()) {
            Entity marker = Bukkit.getEntity(markerId);
            if (marker != null) marker.remove();
        }
        sabotageMarkers.clear();
    }

    private void applySabotageEffects(Player p) {
        p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 60, 0, true, false, false));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1, true, false, false));
    }

    private void clearSabotageEffects(Player p) {
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.removePotionEffect(PotionEffectType.SLOWNESS);
        PotionEffect oldBlindness = priorBlindness.remove(p.getUniqueId());
        PotionEffect oldSlowness = priorSlowness.remove(p.getUniqueId());
        if (oldBlindness != null) p.addPotionEffect(oldBlindness);
        if (oldSlowness != null) p.addPotionEffect(oldSlowness);
    }

    private void restoreLater(Location location, BlockData original, int delayTicks) {
        long epoch = round;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (round == epoch && temporarilyChanged.get(location) == original) {
                temporarilyChanged.remove(location);
                location.getBlock().setBlockData(original, false);
            }
        }, delayTicks);
    }

    private void changeTemporarily(Block block, BlockData replacement, int delayTicks) {
        Location location = block.getLocation();
        BlockData original = block.getBlockData().clone();
        temporarilyChanged.put(location, original);
        block.setBlockData(replacement, false);
        restoreLater(location, original, delayTicks);
    }

    private void beginMeeting(String cause) {
        if (phase != Phase.PLAYING) return;
        phase = Phase.GATHER;
        secondsLeft = setting("gather-seconds", 25, 5, 300);
        votes.clear();
        if (sabotageBar != null) sabotageBar.setVisible(false);
        lastMeetingAt = System.currentTimeMillis();
        for (Participant participant : players.values()) {
            Player player = Bukkit.getPlayer(participant.id);
            if (player != null) player.closeInventory();
            BossBar bar = taskBars.get(participant.id);
            if (bar != null) bar.setVisible(false);
        }
        broadcast(ChatColor.RED + "Объявлен сбор: " + cause + ". Бегите в главный дом! Телепортации нет.");
        titleAll(ChatColor.RED + "СБОР В ГЛАВНОМ ДОМЕ", ChatColor.YELLOW + "Убийства остановлены", 5, 70, 10);
        soundAll(Sound.BLOCK_BELL_USE);
    }

    private List<String> candidates() {
        List<String> result = players.values().stream().filter(d -> d.alive)
            .map(d -> Bukkit.getPlayer(d.id)).filter(java.util.Objects::nonNull).map(Player::getName)
            .sorted().collect(Collectors.toCollection(ArrayList::new));
        result.add("skip");
        return result;
    }

    private void ballot(Player p) {
        var line = net.kyori.adventure.text.Component.text("Голосование  ", net.kyori.adventure.text.format.NamedTextColor.GOLD);
        for (String name : candidates()) {
            boolean skip = name.equals("skip");
            line = line.append(net.kyori.adventure.text.Component.text("[" + (skip ? "Пропуск" : name) + "] ",
                skip ? net.kyori.adventure.text.format.NamedTextColor.GRAY : net.kyori.adventure.text.format.NamedTextColor.AQUA)
                .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/asvote " + name)));
        }
        p.sendMessage(line);
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = List.of();
        if (command.getName().equals("asvote") && phase == Phase.VOTING && args.length == 1
            && sender instanceof Player p && players.containsKey(p.getUniqueId())) options = candidates();
        if (command.getName().equals("as")) {
            if (args.length == 1) options = sender.hasPermission("amongtasks.admin")
                ? List.of("help","status","check","preview","practice","stop","reload","task","pos1","pos2","tower","button","sabotage")
                : List.of("help","status");
            if (args.length == 2 && sender.hasPermission("amongtasks.admin")) {
                if (args[0].equalsIgnoreCase("practice")) options = List.of("all");
                if (args[0].equalsIgnoreCase("task")) options = List.of("pos1","pos2","clear","mine","wires","range","fish","add","addplace","list","remove");
                if (args[0].equalsIgnoreCase("sabotage")) options = List.of("pos1","pos2");
            }
        }
        String prefix = args.length == 0 ? "" : args[args.length-1].toLowerCase(java.util.Locale.ROOT);
        return options.stream().filter(s -> s.toLowerCase(java.util.Locale.ROOT).startsWith(prefix)).toList();
    }

    private void vote(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage(PREFIX + "Только для игрока."); return; }
        Participant self = players.get(p.getUniqueId());
        if (phase != Phase.VOTING || self == null || !self.alive) {
            sender.sendMessage(PREFIX + "Сейчас ты не можешь голосовать."); return;
        }
        if (!inHouse(p.getLocation())) { sender.sendMessage(PREFIX + "Для голосования зайди в главный дом."); return; }
        if (votes.containsKey(self.id)) { sender.sendMessage(PREFIX + "Ты уже проголосовал."); return; }
        if (args.length == 0) { ballot(p); return; }
        if (args[0].equalsIgnoreCase("skip")) {
            votes.put(self.id, new UUID(0, 0));
            sender.sendMessage(PREFIX + "Ты пропустил голосование.");
        } else {
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !players.containsKey(target.getUniqueId()) || !players.get(target.getUniqueId()).alive) {
                sender.sendMessage(PREFIX + "Такого живого игрока нет."); return;
            }
            votes.put(self.id, target.getUniqueId());
            sender.sendMessage(PREFIX + "Голос за " + target.getName() + " принят.");
        }
        long eligible = players.values().stream().filter(d -> d.alive).count();
        if (votes.size() >= eligible) resolveVote();
    }

    private void resolveVote() {
        if (phase != Phase.VOTING) return;
        Map<UUID, Integer> counts = new HashMap<>();
        for (UUID target : votes.values()) counts.merge(target, 1, Integer::sum);
        UUID skip = new UUID(0, 0);
        UUID winner = null;
        int best = 0;
        boolean tie = false;
        for (Map.Entry<UUID, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > best) { best = entry.getValue(); winner = entry.getKey(); tie = false; }
            else if (entry.getValue() == best) tie = true;
        }
        if (winner == null || winner.equals(skip) || tie) {
            broadcast(ChatColor.YELLOW + "Никого не исключили: пропуск или равенство голосов.");
        } else {
            Participant data = players.get(winner);
            Player p = Bukkit.getPlayer(winner);
            if (data != null && data.alive) {
                data.alive = false;
                eliminations++;
                for (TaskPoint task : new ArrayList<>(data.placedWires.keySet())) restoreTaskWires(data, task);
                if (p != null && sabotageActive && !data.killer) clearSabotageEffects(p);
                if (p != null) { restoreMines(p, data); p.setGameMode(GameMode.SPECTATOR); }
                cleanupTaskFor(data.id);
                broadcast(ChatColor.GOLD + (p == null ? winner.toString() : p.getName()) + " исключён. Роль: "
                    + (data.killer ? ChatColor.RED + "ПРЕДАТЕЛЬ" : ChatColor.GREEN + "МИРНЫЙ") + ChatColor.GOLD + ".");
            }
        }
        votes.clear();
        clearBodies();
        if (sabotageBar != null) sabotageBar.setVisible(true);
        phase = Phase.PLAYING;
        long now = System.currentTimeMillis();
        long next = now + setting("kill-cooldown-seconds", 25, 0, 3600) * 1000L;
        for (Participant data : players.values()) if (data.killer) data.nextKillAt = Math.max(firstKillAt, next);
        checkWin();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent event) {
        if (phase == Phase.IDLE) return;
        if (event.getEntity() instanceof Player p && players.containsKey(p.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (phase == Phase.IDLE) return;
        if (event.getDamager() instanceof Player actor && players.containsKey(actor.getUniqueId())
            || arrows.contains(event.getDamager().getUniqueId())) event.setCancelled(true);
        if (!(event.getEntity() instanceof Player victim)) return;
        Participant target = players.get(victim.getUniqueId());
        if (target == null) return;
        event.setCancelled(true);
        if (!(event.getDamager() instanceof Player attacker)) return;
        Participant source = players.get(attacker.getUniqueId());
        if (source == null || !source.alive || !target.alive || !source.killer || source.id.equals(target.id)) return;
        if (phase != Phase.PLAYING) { attacker.sendMessage(PREFIX + "Во время сбора и голосования убийства запрещены."); return; }
        if (!isKillerSword(attacker.getInventory().getItemInMainHand())) return;
        long wait = source.nextKillAt - System.currentTimeMillis();
        if (wait > 0) { attacker.sendMessage(PREFIX + "Меч откроется через " + ((wait + 999) / 1000) + " с."); return; }
        source.nextKillAt = System.currentTimeMillis() + setting("kill-cooldown-seconds", 25, 0, 3600) * 1000L;
        kill(victim, attacker);
    }

    private void kill(Player victim, Player attacker) {
        Participant data = players.get(victim.getUniqueId());
        if (data == null || !data.alive) return;
        data.alive = false;
        eliminations++;
        for (TaskPoint task : new ArrayList<>(data.placedWires.keySet())) restoreTaskWires(data, task);
        createBody(victim);
        restoreMines(victim, data);
        victim.setGameMode(GameMode.SPECTATOR);
        if (sabotageActive && !data.killer) clearSabotageEffects(victim);
        cleanupTaskFor(data.id);
        int blindness = setting("blindness-seconds", 20, 0, 300);
        if (blindness > 0) victim.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS,
            blindness * 20, 0, false, false, false));
        victim.sendTitle(ChatColor.DARK_RED + "ТЫ ПОГИБ", ChatColor.GRAY + "Теперь ты наблюдатель", 5, 60, 15);
        attacker.sendMessage(PREFIX + ChatColor.RED + "Убийство совершено. Следующая атака после задержки.");
        for (Participant other : players.values()) {
            Player p = Bukkit.getPlayer(other.id);
            if (p != null && !other.id.equals(victim.getUniqueId()) && !other.id.equals(attacker.getUniqueId()))
                p.sendMessage(PREFIX + ChatColor.GRAY + "Кто-то пропал... Ищите тело.");
        }
        checkWin();
    }

    private void createBody(Player victim) {
        Location floor = victim.getLocation().clone();
        var hit = victim.getWorld().rayTraceBlocks(floor.clone().add(0, .35, 0),
            new org.bukkit.util.Vector(0, -1, 0), 24, org.bukkit.FluidCollisionMode.NEVER, true);
        if (hit != null) floor.setY(hit.getHitPosition().getY());
        floor.setPitch(0); floor.setYaw(0);
        World world = floor.getWorld();
        Interaction body = world.spawn(floor, Interaction.class, entity -> {
            entity.setInteractionWidth(1.7f); entity.setInteractionHeight(.65f);
            entity.setResponsive(true); entity.setPersistent(false);
        });
        bodies.put(body.getUniqueId(), victim.getUniqueId());
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        meta.setOwningPlayer(victim); head.setItemMeta(meta);
        ItemDisplay face = world.spawn(floor.clone().add(0,1.52,0), ItemDisplay.class, d -> {
            d.setItemStack(head);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new Quaternionf().rotateX((float)Math.PI/2),
                new Vector3f(.93f), new Quaternionf()));
            d.setTeleportDuration(8); d.setPersistent(false);
        });
        settle(face, floor.clone().add(0,.27,-.67));
        bodyPiece(floor, Material.CYAN_TERRACOTTA, -.26f, -.42f, .52f, .76f, .35f);
        bodyPiece(floor, Material.BLUE_TERRACOTTA, -.245f, .34f, .22f, .6f, .26f);
        bodyPiece(floor, Material.BLUE_TERRACOTTA, .025f, .34f, .22f, .6f, .26f);
        bodyPiece(floor, Material.LIGHT_GRAY_TERRACOTTA, -.46f, -.39f, .18f, .68f, .22f);
        bodyPiece(floor, Material.LIGHT_GRAY_TERRACOTTA, .28f, -.39f, .18f, .68f, .22f);
        TextDisplay label = world.spawn(floor.clone().add(0,.8,0), TextDisplay.class, d -> {
            d.setPersistent(false); d.setBillboard(Display.Billboard.CENTER);
            d.text(LegacyComponentSerializer.legacySection().deserialize("§c" + victim.getName() + "  §fПКМ • Сообщить"));
        });
        bodyParts.add(label.getUniqueId());
        world.playSound(floor, Sound.ENTITY_PLAYER_HURT, 1f, .6f);
    }

    private void bodyPiece(Location floor, Material material, float x, float z, float w, float depth, float h) {
        BlockDisplay part = floor.getWorld().spawn(floor.clone().add(x, .92 - z, 0), BlockDisplay.class, d -> {
            d.setBlock(material.createBlockData()); d.setPersistent(false); d.setTeleportDuration(8);
            d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                new Vector3f(w,h,depth), new Quaternionf()));
        });
        settle(part, floor.clone().add(x,.025,z));
    }

    private void settle(Display part, Location destination) {
        bodyParts.add(part.getUniqueId());
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (part.isValid() && bodyParts.contains(part.getUniqueId())) part.teleport(destination);
        }, 2L);
    }

    private void clearBodies() {
        removeDisplays(bodyParts);
        removeDisplays(bodies.keySet());
        reportedBodies.clear();
    }

    @EventHandler(ignoreCancelled = false)
    public void onBodyClick(PlayerInteractEntityEvent event) {
        if (phase != Phase.PLAYING) return;
        UUID bodyId = event.getRightClicked().getUniqueId();
        if (!bodies.containsKey(bodyId)) return;
        event.setCancelled(true);
        Participant reporter = players.get(event.getPlayer().getUniqueId());
        if (reporter == null || !reporter.alive || reportedBodies.contains(bodyId)) return;
        reportedBodies.add(bodyId);
        UUID dead = bodies.get(bodyId);
        Player victim = Bukkit.getPlayer(dead);
        beginMeeting("найдено тело " + (victim == null ? "игрока" : victim.getName()));
    }

    private void checkWin() {
        if (phase == Phase.IDLE || phase == Phase.COUNTDOWN) return;
        long aliveKillers = players.values().stream().filter(p -> p.alive && p.killer).count();
        long aliveCrew = players.values().stream().filter(p -> p.alive && !p.killer).count();
        if (!practice && aliveKillers == 0) { finish(ChatColor.GREEN + "МИРНЫЕ ПОБЕДИЛИ: все предатели выбыли!"); return; }
        if (towerBuilt >= towerHeight()) {
            finish(ChatColor.GREEN + "МИРНЫЕ ПОБЕДИЛИ: башня построена!"); return;
        }
        if (!practice && eliminations > 0 && aliveCrew <= 1) {
            finish(ChatColor.RED + "ПРЕДАТЕЛИ ПОБЕДИЛИ: остался не более одного мирного!");
        }
    }

    private void finish(String announcement) {
        if (phase == Phase.IDLE) return;
        round++;
        practice = false;
        rotating = false; waiting.clear();
        boolean towerVictory = announcement != null && towerBuilt >= towerHeight();
        if (announcement != null) {
            broadcast(announcement);
            titleAll(announcement, ChatColor.GRAY + "Раунд завершён", 10, 75, 15);
        }
        clearBodies();
        removeDisplays(arrows);
        cleanupTaskMarkers();
        cleanupSabotageMarkers();
        priorBlindness.clear(); priorSlowness.clear();
        if (sabotageBar != null) { sabotageBar.removeAll(); sabotageBar = null; }
        for (Participant data : players.values())
            for (TaskPoint task : new ArrayList<>(data.placedWires.keySet())) restoreTaskWires(data, task);
        for (Map.Entry<Location, BlockData> entry : temporarilyChanged.entrySet())
            entry.getKey().getBlock().setBlockData(entry.getValue(), false);
        temporarilyChanged.clear();
        if (towerDisplay != null) {
            Entity display = Bukkit.getEntity(towerDisplay);
            if (display != null) display.remove();
        }
        pendingTowerCleanup.addAll(towerPlaced);
        towerPlaced.clear(); towerDisplay = null; towerAnimating = false; towerBuilt = 0;
        long epoch = round;
        if (towerVictory) Bukkit.getScheduler().runTaskLater(this, () -> {
            if (round == epoch) cleanupPendingTower();
        }, 100L);
        else cleanupPendingTower();
        sabotageActive = false; sabotageDigs = 0; plateHoldSeconds = 0;
        for (Participant data : players.values()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p != null) try {
                p.closeInventory();
                restoreMines(p, data);
                data.restore(p);
                recovery.set("players." + data.id, null);
            } catch (RuntimeException error) {
                getLogger().severe("Inventory recovery pending for " + data.id + ": " + error);
            }
        }
        players.clear();
        restoreUnusedCoal();
        if (openedCoal.isEmpty()) recovery.set("mine-blocks",null);
        persistRecovery();
        bodies.clear(); reportedBodies.clear(); votes.clear();
        phase = Phase.IDLE; gameWorld = null; firstKillAt = 0; lastMeetingAt = 0; lastSabotageAt = 0; eliminations = 0;
    }

    private void cleanupPendingTower() {
        for (Location location : pendingTowerCleanup) if (location.getBlock().getType() == towerMaterial())
            location.getBlock().setType(Material.AIR, false);
        pendingTowerCleanup.clear();
    }

    @EventHandler public void onMove(PlayerMoveEvent event) {
        if (sabotageActive && plateSince != 0 && (event.hasChangedBlock() || event.getTo().getY() > event.getFrom().getY() + .1)
            && players.containsKey(event.getPlayer().getUniqueId())
            && !players.get(event.getPlayer().getUniqueId()).killer
            && repairPlates.contains(event.getFrom().getBlock().getLocation())) plateSince = 0;
        if (phase != Phase.COUNTDOWN || !players.containsKey(event.getPlayer().getUniqueId())) return;
        Location from = event.getFrom(), to = event.getTo();
        if (to == null) return;
        if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
            event.setTo(new Location(from.getWorld(), from.getX(), from.getY(), from.getZ(), to.getYaw(), to.getPitch()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onTeleport(PlayerTeleportEvent event) {
        if (phase != Phase.IDLE && players.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRoundCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        if (!players.containsKey(event.getPlayer().getUniqueId())) return;
        String cmd = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
        if (cmd.startsWith("amongtasks:")) cmd = cmd.substring("amongtasks:".length());
        if (Set.of("as","asvote","astasks","startas","report").contains(cmd)) return;
        if (!getConfig().getBoolean("game.restrict-commands", true)) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(PREFIX + "Команды раунда • /astasks, /asvote, /as status, /as stop");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false) public void onBreak(BlockBreakEvent event) {
        if (phase == Phase.IDLE) return;
        Player p = event.getPlayer();
        Participant data = players.get(p.getUniqueId());
        if (data == null) return;
        event.setCancelled(true);
        if (!data.alive || phase != Phase.PLAYING) return;
        Block block = event.getBlock();
        for (TaskPoint task : data.tasks) {
            Set<Location> wires = data.placedWires.get(task);
            if (task.action != TaskAction.WIRES || wires == null || !wires.remove(block.getLocation())) continue;
            BlockData original = temporarilyChanged.remove(block.getLocation());
            if (original != null) block.setBlockData(original, true);
            if (wires.isEmpty()) resetCircuitIfIdle(task);
            p.getInventory().addItem(new ItemStack(Material.REDSTONE));
            return;
        }
        if (sabotageActive && !data.killer && inSabotageZone(p.getLocation()) && repairLamps.contains(block.getLocation())
            && block.getType() == Material.REDSTONE_LAMP && sabotageDigs < sabotageTarget()) {
            changeTemporarily(block, Material.AIR.createBlockData(),
                Math.max(2, getConfig().getInt("sabotage.lamp-restore-ticks", 10)));
            sabotageDigs++;
            if (sabotageBar != null) sabotageBar.setProgress((double)sabotageDigs / sabotageTarget());
            p.playSound(block.getLocation(), Sound.BLOCK_GLASS_BREAK, 1f, 1f);
            if (sabotageDigs >= sabotageTarget())
                broadcast(practice ? "§eВстань на одну деревянную плиту." : "§eЛампы готовы! Встаньте вдвоём на разные деревянные плиты.");
            return;
        }
        for (TaskPoint task : data.tasks) {
            if (task.action != TaskAction.MINE || !taskTargets.getOrDefault(task, Set.of()).contains(block.getLocation())) continue;
            Set<Location> mined = data.mined.get(task);
            if (mined != null && mined.contains(block.getLocation())) {
                syncCoalSoon(p);
                return;
            }
            if (!data.finished.contains(task) && (!sabotageActive || data.killer) && inTaskZone(p.getLocation(), task))
                collectCoal(p, data, task, block.getLocation());
            return;
        }
        for (TaskPoint task : data.tasks) {
            if (task.action == TaskAction.BREAK && task.matches(block)) {
                if (block.getState() instanceof org.bukkit.block.TileState) {
                    completeTask(p, data, task);
                    return;
                }
                if (task.material != null && block.getType() != task.material) return;
                if (completeTask(p, data, task)) changeTemporarily(block, Material.AIR.createBlockData(), 10);
                return;
            }
        }
        TaskPoint zone = assignedZone(data, block.getLocation(), p.getLocation());
        if (zone != null && block.getType().isBlock() && !block.getType().isAir()
            && !(block.getState() instanceof org.bukkit.block.TileState)
            && block.getType() != Material.BEDROCK && block.getType() != Material.BARRIER
            && !meetingButton(block)
            && !isTowerBlock(block) && !(sabotageActive && !data.killer)) {
            if (!data.finished.contains(zone)) completeTask(p, data, zone);
            if (temporarilyChanged.containsKey(block.getLocation())) return;
            changeTemporarily(block, Material.AIR.createBlockData(), 10);
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false) public void onPlace(BlockPlaceEvent event) {
        if (phase == Phase.IDLE) return;
        Player p = event.getPlayer();
        Participant data = players.get(p.getUniqueId());
        if (data == null) return;
        event.setCancelled(true);
        if (!data.alive || phase != Phase.PLAYING) return;
        Block block = event.getBlockPlaced();
        if (isStone(event.getItemInHand()) || isKillerControl(event.getItemInHand())) return;
        if (block.getType() == Material.REDSTONE_WIRE && (!sabotageActive || data.killer))
            for (TaskPoint task : data.tasks) {
                if (task.action != TaskAction.WIRES || data.finished.contains(task)
                    || !inTaskZone(p.getLocation(), task) || !task.zone.contains(block.getLocation())) continue;
                Location location = block.getLocation();
                if (temporarilyChanged.containsKey(location)) return;
                temporarilyChanged.put(location, event.getBlockReplacedState().getBlockData().clone());
                data.placedWires.computeIfAbsent(task, ignored -> new HashSet<>()).add(location);
                event.setBuild(true);
                event.setCancelled(false);
                return;
            }
        for (TaskPoint task : data.tasks) {
            if (task.action == TaskAction.PLACE && task.matches(block) && block.getType() == task.material) {
                if (!completeTask(p, data, task)) return;
                event.setBuild(true);
                event.setCancelled(false);
                Location location = block.getLocation();
                temporarilyChanged.put(location, event.getBlockReplacedState().getBlockData().clone());
                restoreLater(location, temporarilyChanged.get(location), 10);
                return;
            }
        }
        TaskPoint zone = assignedZone(data, block.getLocation(), p.getLocation());
        if (zone != null && !isTowerBlock(block) && !(sabotageActive && !data.killer)) {
            if (temporarilyChanged.containsKey(block.getLocation())) return;
            if (!data.finished.contains(zone)) completeTask(p, data, zone);
            event.setBuild(true);
            event.setCancelled(false);
            Location location = block.getLocation();
            temporarilyChanged.put(location, event.getBlockReplacedState().getBlockData().clone());
            restoreLater(location, temporarilyChanged.get(location), 10);
        }
    }
    @EventHandler(ignoreCancelled = true)
    public void onShoot(org.bukkit.event.entity.EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof Player p)) return;
        Participant data = players.get(p.getUniqueId());
        if (data == null) return;
        if (!data.alive || phase != Phase.PLAYING || (sabotageActive && !data.killer)
            || data.tasks.stream().noneMatch(t -> t.action == TaskAction.RANGE && !data.finished.contains(t)
                && inTaskZone(p.getLocation(), t))) {
            event.setCancelled(true);
            p.sendMessage(PREFIX + "Стрелять можно только на задании в тире."); return;
        }
        if (event.getProjectile() instanceof org.bukkit.entity.AbstractArrow arrow) {
            arrow.setPickupStatus(org.bukkit.entity.AbstractArrow.PickupStatus.DISALLOWED);
            arrow.setPersistent(false);
            arrows.add(arrow.getUniqueId());
            event.setConsumeItem(false);
        }
    }

    @EventHandler public void onPickup(EntityPickupItemEvent event) {
        if (phase != Phase.IDLE && event.getEntity() instanceof Player p && players.containsKey(p.getUniqueId()))
            event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProjectileHit(ProjectileHitEvent event) {
        if (!arrows.contains(event.getEntity().getUniqueId())) return;
        Bukkit.getScheduler().runTask(this, () -> {
            arrows.remove(event.getEntity().getUniqueId()); event.getEntity().remove();
        });
        if (phase != Phase.PLAYING || !(event.getEntity() instanceof org.bukkit.entity.Arrow)
            || !(event.getEntity().getShooter() instanceof Player p)) return;
        Participant data = players.get(p.getUniqueId());
        Block hit = event.getHitBlock();
        if (data == null || !data.alive || hit == null || hit.getType() != Material.TARGET
            || (sabotageActive && !data.killer)) return;
        for (TaskPoint task : data.tasks) {
            if (task.action != TaskAction.RANGE || data.finished.contains(task)
                || !taskTargets.getOrDefault(task, Set.of()).contains(hit.getLocation())
                || !inTaskZone(p.getLocation(), task)) continue;
            Set<Location> hits = data.hitTargets.computeIfAbsent(task, ignored -> new HashSet<>());
            if (!hits.add(hit.getLocation())) {
                if (hits.size() >= targetCount(task)) completeTask(p, data, task);
                return;
            }
            p.sendMessage(PREFIX + "Мишени: " + hits.size() + "/" + targetCount(task));
            if (hits.size() >= targetCount(task)) completeTask(p, data, task);
            return;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        Player p = event.getPlayer();
        Participant data = players.get(p.getUniqueId());
        if (data == null) return;
        if (event.getState() == PlayerFishEvent.State.CAUGHT_ENTITY) { event.setCancelled(true); return; }
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(event.getCaught() instanceof Item caught)) return;
        event.setExpToDrop(0);
        caught.remove();
        if (phase != Phase.PLAYING || !data.alive || (sabotageActive && !data.killer)
            || caught.getItemStack().getType() != Material.COD) return;
        for (TaskPoint task : data.tasks) {
            if (task.action != TaskAction.FISH || data.finished.contains(task)
                || !inTaskZone(p.getLocation(), task) || !task.zone.contains(event.getHook().getLocation())) continue;
            int count = data.codCaught.merge(task, 1, Integer::sum);
            p.sendMessage(PREFIX + "Треска: " + count + "/5");
            if (count >= 5) completeTask(p, data, task);
            return;
        }
    }
    @EventHandler public void onSwap(org.bukkit.event.player.PlayerSwapHandItemsEvent event) {
        if (players.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler public void onFood(org.bukkit.event.entity.FoodLevelChangeEvent event) {
        if (players.containsKey(event.getEntity().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler public void onDrop(PlayerDropItemEvent event) {
        if (phase != Phase.IDLE && players.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false) public void onInventory(InventoryClickEvent event) {
        if (phase == Phase.IDLE || !(event.getWhoClicked() instanceof Player p)) return;
        Participant data = players.get(p.getUniqueId());
        if (data == null) return;
        event.setCancelled(true);
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (phase == Phase.PLAYING && data.alive && event.getView().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING
            && event.getClickedInventory() == p.getInventory() && event.getSlot() >= 0 && event.getSlot() < 36
            && event.getClick() == org.bukkit.event.inventory.ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
            event.setCancelled(false); return;
        }
        if (holder instanceof TaskBarrelHolder barrel) {
            TaskPoint task = barrel.task;
            if (phase != Phase.PLAYING || !data.alive || !p.getUniqueId().equals(barrel.playerId)
                || !data.tasks.contains(task) || data.finished.contains(task)
                || !inTaskZone(p.getLocation(), task) || (sabotageActive && !data.killer)) return;
            if (event.getClickedInventory() == null || event.getRawSlot() < top.getSize()) return;
            ItemStack coal = event.getCurrentItem();
            if (!isTaskCoal(coal, task)) return;
            int needed = targetCount(task) - data.deposited.getOrDefault(task, 0);
            int amount = Math.min(needed, Math.min(coal.getAmount(),
                data.mined.getOrDefault(task, Set.of()).size() - data.deposited.getOrDefault(task, 0)));
            if (amount <= 0) return;
            if (coal.getAmount() == amount) p.getInventory().setItem(event.getSlot(), null);
            else coal.setAmount(coal.getAmount() - amount);
            data.deposited.merge(task, amount, Integer::sum);
            updateTaskBarrel(barrel, data);
            p.sendMessage(PREFIX + "Уголь в бочке: " + data.deposited.get(task) + "/" + targetCount(task));
            if (data.mined.getOrDefault(task, Set.of()).size() >= targetCount(task)
                && data.deposited.get(task) >= targetCount(task)) {
                if (completeTask(p, data, task)) Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
            }
            p.updateInventory();
            return;
        }
        Location chestLocation = top.getLocation();
        if (chestLocation == null && holder instanceof org.bukkit.block.DoubleChest doubleChest)
            chestLocation = doubleChest.getLocation();
        if (phase == Phase.PLAYING && data.alive && chestLocation != null
            && (holder instanceof org.bukkit.block.Chest || holder instanceof org.bukkit.block.DoubleChest)
            && event.getClickedInventory() == top && event.getRawSlot() < top.getSize()
            && (event.getClick().isLeftClick() || event.getClick().isRightClick())
            && !event.isShiftClick() && (event.getCursor() == null || event.getCursor().getType().isAir())) {
            TaskPoint zone = assignedZone(data, chestLocation, p.getLocation());
            ItemStack item = event.getCurrentItem();
            if (zone != null && item != null && !item.getType().isAir()
                && !data.finished.contains(zone) && p.getInventory().firstEmpty() >= 0
                && completeTask(p, data, zone)) {
                ItemStack reward = item.clone(); reward.setAmount(1);
                p.getInventory().addItem(reward);
                p.updateInventory();
            }
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof KillerMenuHolder && data.alive && (data.killer || practice)
            && event.getRawSlot() == 11) {
            Bukkit.getScheduler().runTask(this, () -> {
                if (!p.isOnline() || !data.alive || players.get(data.id) != data) return;
                p.closeInventory();
                startSabotage(p);
            });
        }
    }
    @EventHandler public void onInventoryDrag(InventoryDragEvent event) {
        if (phase != Phase.IDLE && event.getWhoClicked() instanceof Player p
            && players.containsKey(p.getUniqueId())) event.setCancelled(true);
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) {
        taskPos1.remove(event.getPlayer().getUniqueId());
        taskPos2.remove(event.getPlayer().getUniqueId());
        if (phase == Phase.IDLE) return;
        Participant data = players.remove(event.getPlayer().getUniqueId());
        if (data == null) return;
        for (TaskPoint task : new ArrayList<>(data.placedWires.keySet())) restoreTaskWires(data, task);
        cleanupTaskFor(data.id);
        if (sabotageActive && !data.killer && data.alive) clearSabotageEffects(event.getPlayer());
        restoreMines(event.getPlayer(),data);
        data.restore(event.getPlayer());
        // Keep the recovery copy until the next authenticated login: AuthMe may still
        // alter the inventory later in the logout sequence.
        votes.remove(data.id);
        votes.values().removeIf(data.id::equals);
        if (data.alive) eliminations++;
        broadcast(ChatColor.YELLOW + event.getPlayer().getName() + " вышел из раунда.");
        if (players.isEmpty()) finish(null);
        else {
            checkWin();
            if (phase == Phase.VOTING && votes.size() >= players.values().stream().filter(d -> d.alive).count()) resolveVote();
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        scheduleRecovery(event.getPlayer());
    }

    private boolean authenticated(Player p) {
        return Bukkit.getPluginManager().getPlugin("AuthMe") == null
            || (Bukkit.getPluginManager().isPluginEnabled("AuthMe") && AuthEvents.loggedIn(p));
    }

    private final class AuthEvents implements Listener {
        static boolean loggedIn(Player p) { return AuthMeApi.getInstance().isAuthenticated(p); }
        @EventHandler public void onAuthenticated(LoginEvent event) {
            scheduleRecovery(event.getPlayer());
        }
    }

    private void scheduleRecovery(Player p) {
        if (recovery.getConfigurationSection("players." + p.getUniqueId()) != null)
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (p.isOnline() && !players.containsKey(p.getUniqueId()) && authenticated(p)) recover(p);
            }, 10L);
    }

    private void broadcast(String message) {
        for (Participant data : players.values()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p != null) p.sendMessage(PREFIX + message);
        }
    }
    private void titleAll(String title, String subtitle, int in, int stay, int out) {
        for (Participant data : players.values()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p != null) p.sendTitle(title, subtitle, in, stay, out);
        }
    }
    private void soundAll(Sound sound) {
        for (Participant data : players.values()) {
            Player p = Bukkit.getPlayer(data.id);
            if (p != null) p.playSound(p.getLocation(), sound, 1f, 1f);
        }
    }
}
