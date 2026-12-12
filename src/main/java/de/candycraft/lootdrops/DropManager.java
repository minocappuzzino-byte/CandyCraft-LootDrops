package de.candycraft.lootdrops;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/** Spawnt, bewegt, markiert und entfernt die Lootdrops. */
final class DropManager {

    static final String TAG = "candydrops_entity";

    static final class Drop {
        final int slot;
        final boolean test;
        final World world;
        final Block chest;
        final double baseX, baseZ;
        double currentY;
        BlockData groundData;
        ItemDisplay crate;
        final List<ItemDisplay> balloon = new ArrayList<>();
        TextDisplay label;
        BukkitTask descent;
        BukkitTask timeout;
        boolean arrived, landed, opened;

        Drop(int slot, boolean test, Block chest) {
            this.slot = slot;
            this.test = test;
            this.world = chest.getWorld();
            this.chest = chest;
            this.baseX = chest.getX() + 0.5;
            this.baseZ = chest.getZ() + 0.5;
        }
    }

    private final CandyDrops plugin;
    private Drop active;
    private boolean pending;
    private Location lastGround;
    private final Map<UUID, BossBar> bars = new HashMap<>();
    private BukkitTask markerTask;

    DropManager(CandyDrops plugin) {
        this.plugin = plugin;
    }

    Drop active() { return active; }

    // ------------------------------------------------------------------ Spawnen

    void spawn(int slot, boolean test) {
        if (pending) return;
        removeActive();
        if (!test) {
            plugin.data().spawned.add(slot);
            plugin.data().save();
        }
        pending = true;
        findGround(plugin.eventWorld(), 0, ground -> create(slot, test, ground));
    }

    private void findGround(World w, int attempt, Consumer<Block> done) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        boolean fallback = attempt >= 60;
        Location sp = w.getSpawnLocation();
        double radius = plugin.getConfig().getDouble("radius", 2000);
        double minDist = plugin.getConfig().getDouble("mindest-abstand", 400);

        double ang = rnd.nextDouble(Math.PI * 2);
        double r = fallback ? rnd.nextDouble(30, 120)
                : Math.max(150, Math.sqrt(rnd.nextDouble()) * radius);
        int x = sp.getBlockX() + (int) Math.round(Math.cos(ang) * r);
        int z = sp.getBlockZ() + (int) Math.round(Math.sin(ang) * r);

        if (!fallback) {
            if (!w.getWorldBorder().isInside(new Location(w, x, 64, z))) {
                findGround(w, attempt + 1, done);
                return;
            }
            if (lastGround != null && lastGround.getWorld() == w) {
                double dx = lastGround.getX() - x, dz = lastGround.getZ() - z;
                if (dx * dx + dz * dz < minDist * minDist) {
                    findGround(w, attempt + 1, done);
                    return;
                }
            }
        }

        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {
            int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Block g = w.getBlockAt(x, y, z);
            if (!fallback && (g.isLiquid() || y <= w.getMinHeight() + 4)) {
                findGround(w, attempt + 1, done);
            } else {
                done.accept(g);
            }
        }).exceptionally(ex -> {
            pending = false;
            plugin.getLogger().warning("Drop-Position konnte nicht geladen werden: " + ex);
            return null;
        });
    }

    private void create(int slot, boolean test, Block ground) {
        pending = false;
        World w = ground.getWorld();
        Block chest = ground.getRelative(BlockFace.UP);
        Drop d = new Drop(slot, test, chest);
        active = d;
        lastGround = chest.getLocation();

        int cx = chest.getX() >> 4, cz = chest.getZ() >> 4;
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                w.addPluginChunkTicket(cx + dx, cz + dz, plugin);

        // Roter Lichtstrahl: Leuchtfeuer im Boden + rote Glasscheibe ueber der Kiste.
        d.groundData = ground.getBlockData();
        ground.setType(Material.BEACON, false);
        chest.getRelative(BlockFace.UP).setType(Material.RED_STAINED_GLASS_PANE, false);

        if (!test) {
            DataStore ds = plugin.data();
            ds.activeSlot = slot;
            ds.activeOpened = false;
            ds.activeWorld = w.getName();
            ds.ax = chest.getX();
            ds.ay = chest.getY();
            ds.az = chest.getZ();
            ds.activeGround = d.groundData.getAsString();
            ds.save();
        }

        double startHeight = plugin.getConfig().getDouble("starthoehe", 80);
        d.currentY = Math.min(chest.getY() + startHeight, w.getMaxHeight() - 16);

        buildFalling(d);
        announce(d);
        startDescent(d);
        ensureMarkerTask();

        long minutes = plugin.getConfig().getLong("despawn-nach-minuten", 300);
        d.timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> expire(d), minutes * 60L * 20L);
    }

    // ------------------------------------------------------------------ Optik (Resource Pack)

    private static ItemStack model(String name) {
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(NamespacedKey.fromString("candycraft:" + name));
        it.setItemMeta(m);
        return it;
    }

    private ItemDisplay itemDisplay(World w, double x, double y, double z, String model,
                                    float scale, float tx, float ty, float tz, int tele) {
        return w.spawn(new Location(w, x, y, z), ItemDisplay.class, e -> {
            e.setItemStack(model(model));
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            e.setTransformation(new Transformation(new Vector3f(tx, ty, tz), new AxisAngle4f(),
                    new Vector3f(scale, scale, scale), new AxisAngle4f()));
            e.setBrightness(new Display.Brightness(15, 15));
            e.setViewRange(4.0f);
            e.setPersistent(false);
            e.addScoreboardTag(TAG);
            if (tele > 0) e.setTeleportDuration(tele);
        });
    }

    /** Kiste mit Goldkronen + rot-weiss-gruener Ballon (Modelle aus dem Resource Pack). */
    private void buildFalling(Drop d) {
        World w = d.world;
        d.crate = itemDisplay(w, d.baseX, d.currentY, d.baseZ, "crate", 1.0f, 0f, 0.5f, 0f, 20);
        d.crate.setGlowing(true);
        d.crate.setGlowColorOverride(Color.fromRGB(255, 60, 60));
        d.balloon.add(itemDisplay(w, d.baseX, d.currentY, d.baseZ, "balloon", 3.0f, 0f, 2.5f, 0f, 20));
    }

    private void startDescent(Drop d) {
        double speed = plugin.getConfig().getDouble("fallgeschwindigkeit", 4.0);
        d.descent = new BukkitRunnable() {
            @Override
            public void run() {
                if (active != d) {
                    cancel();
                    return;
                }
                if (d.arrived) {
                    cancel();
                    land(d);
                    return;
                }
                double ground = d.chest.getY();
                double next = Math.max(ground, d.currentY - speed);
                d.currentY = next;
                moveTo(d.crate, next);
                for (ItemDisplay e : d.balloon) moveTo(e, next);
                Location trail = new Location(d.world, d.baseX, next + 3.5, d.baseZ);
                d.world.spawnParticle(Particle.SNOWFLAKE, trail, 12, 0.8, 0.3, 0.8, 0.01, null, true);
                if (next <= ground) d.arrived = true;
            }
        }.runTaskTimer(plugin, 10L, 20L);
    }

    private void moveTo(Entity e, double y) {
        Location l = e.getLocation();
        l.setY(y);
        e.teleport(l);
    }

    private void land(Drop d) {
        World w = d.world;
        Block b = d.chest;
        Location pop = new Location(w, d.baseX, b.getY() + 1, d.baseZ);

        w.spawnParticle(Particle.FIREWORK, pop, 80, 0.6, 0.8, 0.6, 0.12, null, true);
        w.playSound(pop, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 4f, 1f);
        w.playSound(pop, Sound.BLOCK_NOTE_BLOCK_BELL, 4f, 1.4f);

        // Ballon loest sich und schwebt davon
        List<ItemDisplay> balloon = new ArrayList<>(d.balloon);
        d.balloon.clear();
        for (ItemDisplay e : balloon) {
            Location l = e.getLocation();
            l.add(0, 45, 0);
            e.setTeleportDuration(59);
            e.teleport(l);
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (ItemDisplay e : balloon) if (e.isValid()) e.remove();
        }, 70L);

        // Echte Kiste (steckt unsichtbar im Kisten-Modell)
        b.setType(Material.CHEST);
        if (b.getBlockData() instanceof Directional dir) {
            BlockFace[] faces = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
            dir.setFacing(faces[ThreadLocalRandom.current().nextInt(4)]);
            b.setBlockData(dir);
        }
        if (b.getState() instanceof Chest st) {
            st.customName(Component.text("Weihnachtsmann-LootDrop", NamedTextColor.RED, TextDecoration.BOLD));
            st.update();
        }
        if (b.getState() instanceof Chest st) {
            Inventory inv = st.getBlockInventory();
            List<ItemStack> loot = LootTable.forHour(d.slot);
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < inv.getSize(); i++) slots.add(i);
            Collections.shuffle(slots);
            for (int i = 0; i < loot.size() && i < slots.size(); i++) inv.setItem(slots.get(i), loot.get(i));
        }

        // Kiste ein wenig groesser, damit die echte Kiste komplett verdeckt ist
        d.crate.setTransformation(new Transformation(new Vector3f(0f, 0.5f, 0f), new AxisAngle4f(),
                new Vector3f(1.06f, 1.06f, 1.06f), new AxisAngle4f()));

        boolean finale = d.slot == plugin.lastHour();
        Location ll = new Location(w, d.baseX, b.getY() + 2.1, d.baseZ);
        d.label = w.spawn(ll, TextDisplay.class, e -> {
            e.text(Component.text(finale ? "★ FINALER LOOTDROP ★" : "★ LOOTDROP ★",
                            NamedTextColor.RED, TextDecoration.BOLD)
                    .appendNewline()
                    .append(Component.text(Util.hour(d.slot) + " Uhr", NamedTextColor.WHITE))
                    .appendNewline()
                    .append(Component.text("Rechtsklick zum Öffnen", NamedTextColor.GOLD)));
            e.setBillboard(Display.Billboard.CENTER);
            e.setShadowed(true);
            e.setBackgroundColor(Color.fromARGB(120, 0, 0, 0));
            e.setViewRange(3.0f);
            e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(1.2f, 1.2f, 1.2f), new AxisAngle4f()));
            e.setPersistent(false);
            e.addScoreboardTag(TAG);
        });

        d.landed = true;
    }

    // ------------------------------------------------------------------ Ankuendigung

    private void announce(Drop d) {
        Component main = Component.text("❄ ", NamedTextColor.WHITE)
                .append(Component.text("Loot", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text("Drop", NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(" ❄", NamedTextColor.WHITE));
        Location target = d.chest.getLocation().add(0.5, 0.5, 0.5);
        for (Player p : Bukkit.getOnlinePlayers()) {
            Component sub;
            if (p.getWorld() == d.world) {
                sub = Component.text("»» ", NamedTextColor.GRAY)
                        .append(Component.text("Richtung: ", NamedTextColor.WHITE))
                        .append(Component.text(Util.direction(p.getLocation(), target), NamedTextColor.RED,
                                TextDecoration.BOLD))
                        .append(Component.text(" ««", NamedTextColor.GRAY));
            } else {
                sub = Component.text("in einer anderen Welt", NamedTextColor.GRAY);
            }
            p.showTitle(Title.title(main, sub, Title.Times.times(
                    Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofMillis(800))));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1f);
        }
        Bukkit.broadcast(Component.text("❄ ", NamedTextColor.WHITE)
                .append(Component.text("Ein " + (d.slot == plugin.lastHour() ? "FINALER " : "")
                        + "LootDrop (" + Util.hour(d.slot) + " Uhr) fällt vom Himmel! ",
                        NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text("Folge dem roten Strahl.", NamedTextColor.GRAY)));
    }

    // ------------------------------------------------------------------ HUD / Marker

    private void ensureMarkerTask() {
        if (markerTask != null) return;
        markerTask = new BukkitRunnable() {
            @Override
            public void run() {
                Drop d = active;
                if (d == null || d.opened) {
                    stopMarkers();
                    return;
                }
                updateHud(d);
            }
        }.runTaskTimer(plugin, 5L, 20L);
    }

    /** Oben Richtung (Bossbar), darunter die Entfernung (Actionbar), fuer jeden Spieler einzeln. */
    private void updateHud(Drop d) {
        double radius = plugin.getConfig().getDouble("radius", 2000);
        Location target = d.chest.getLocation().add(0.5, 0.5, 0.5);
        for (Player p : Bukkit.getOnlinePlayers()) {
            BossBar bar = bars.get(p.getUniqueId());
            boolean created = false;
            if (bar == null) {
                bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
                bars.put(p.getUniqueId(), bar);
                created = true;
            }
            float progress = 1f;
            Component name;
            Component action;
            if (p.getWorld() != d.world) {
                name = Component.text("★ LOOTDROP ★", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("  in einer anderen Welt", NamedTextColor.GRAY));
                action = Component.text("Der LootDrop ist in einer anderen Welt", NamedTextColor.GRAY);
            } else {
                double dist = p.getLocation().distance(target);
                progress = (float) Math.max(0.03, 1.0 - Math.min(1.0, dist / (radius * 1.5)));
                name = Component.text("★ LOOTDROP ★  ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("»» ", NamedTextColor.GRAY))
                        .append(Component.text("Richtung: ", NamedTextColor.WHITE, TextDecoration.BOLD))
                        .append(Component.text(Util.direction(p.getLocation(), target),
                                NamedTextColor.RED, TextDecoration.BOLD))
                        .append(Component.text(" ««", NamedTextColor.GRAY));
                action = Component.text("➤ ", NamedTextColor.GOLD)
                        .append(Component.text(Util.num(Math.round(dist)), NamedTextColor.RED, TextDecoration.BOLD))
                        .append(Component.text(" Blöcke entfernt!", NamedTextColor.WHITE, TextDecoration.BOLD));
                p.setCompassTarget(target);
            }
            bar.name(name);
            bar.progress(progress);
            if (created) p.showBossBar(bar);
            p.sendActionBar(action);
        }
    }

    void stopMarkers() {
        if (markerTask != null) {
            markerTask.cancel();
            markerTask = null;
        }
        for (Map.Entry<UUID, BossBar> en : bars.entrySet()) {
            Player p = Bukkit.getPlayer(en.getKey());
            if (p != null) {
                p.hideBossBar(en.getValue());
                p.sendActionBar(Component.empty());
            }
        }
        bars.clear();
    }

    void removeBar(Player p) {
        BossBar b = bars.remove(p.getUniqueId());
        if (b != null) p.hideBossBar(b);
    }

    // ------------------------------------------------------------------ Schutz / Oeffnen / Entfernen

    private boolean at(Drop d, Block b, int dy) {
        return b.getWorld() == d.world && b.getX() == d.chest.getX()
                && b.getZ() == d.chest.getZ() && b.getY() == d.chest.getY() + dy;
    }

    boolean isDropChest(Block b) {
        Drop d = active;
        return d != null && d.landed && at(d, b, 0);
    }

    boolean isDropChest(Location l) {
        return l != null && l.getWorld() != null && isDropChest(l.getBlock());
    }

    /** Kiste, Leuchtfeuer und Glasscheibe des Drops sind geschuetzt. */
    boolean isProtected(Block b) {
        Drop d = active;
        if (d == null) return false;
        if (d.landed && at(d, b, 0)) return true;
        return !d.opened && (at(d, b, -1) || at(d, b, 1));
    }

    boolean isBeacon(Block b) {
        Drop d = active;
        return d != null && !d.opened && at(d, b, -1);
    }

    private void restoreTerrain(Drop d) {
        Block g = d.chest.getRelative(BlockFace.DOWN);
        if (g.getType() == Material.BEACON && d.groundData != null) g.setBlockData(d.groundData, false);
        Block p = d.chest.getRelative(BlockFace.UP);
        if (p.getType() == Material.RED_STAINED_GLASS_PANE) p.setType(Material.AIR, false);
    }

    void open(Drop d, Player p) {
        if (d.opened) return;
        d.opened = true;
        if (d.timeout != null) d.timeout.cancel();
        stopMarkers();
        restoreTerrain(d);                      // Strahl weg
        if (d.crate != null) d.crate.setGlowing(false);
        if (d.label != null) {
            d.label.text(Component.text("Geöffnet von " + p.getName(), NamedTextColor.GREEN, TextDecoration.BOLD));
        }

        boolean finale = !d.test && d.slot == plugin.lastHour();
        if (!d.test) {
            DataStore ds = plugin.data();
            ds.activeOpened = true;
            if (finale) ds.finished = true;
            ds.save();
        }

        Location l = d.chest.getLocation().add(0.5, 1.2, 0.5);
        d.world.spawnParticle(Particle.FIREWORK, l, 100, 0.8, 1.0, 0.8, 0.15, null, true);
        d.world.playSound(l, Sound.ENTITY_PLAYER_LEVELUP, 3f, 1f);

        // Claim-Animation fuer alle Spieler
        Component main = Component.text("Loot", NamedTextColor.RED, TextDecoration.BOLD)
                .append(Component.text("Drop", NamedTextColor.WHITE, TextDecoration.BOLD));
        Component sub = Component.text("erfolgreich geclaimed von ", NamedTextColor.WHITE)
                .append(Component.text(p.getName(), NamedTextColor.GREEN, TextDecoration.BOLD))
                .append(Component.text("!", NamedTextColor.WHITE));
        for (Player pl : Bukkit.getOnlinePlayers()) {
            pl.showTitle(Title.title(main, sub, Title.Times.times(
                    Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofSeconds(1))));
            pl.playSound(pl.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
        }
        Bukkit.broadcast(Component.text("❄ ", NamedTextColor.WHITE)
                .append(Component.text(p.getName(), NamedTextColor.GREEN, TextDecoration.BOLD))
                .append(Component.text(" hat den " + Util.hour(d.slot) + "-Uhr-LootDrop geclaimed!",
                        NamedTextColor.WHITE)));

        if (finale) {
            plugin.countdown().stop();
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Component t = Component.text("★ Das war der letzte LootDrop ★", NamedTextColor.RED, TextDecoration.BOLD);
                Component s = Component.text("Frohe Weihnachten von CandyCraft!", NamedTextColor.WHITE);
                for (Player pl : Bukkit.getOnlinePlayers()) {
                    pl.showTitle(Title.title(t, s, Title.Times.times(
                            Duration.ofMillis(400), Duration.ofSeconds(5), Duration.ofSeconds(1))));
                }
            }, 120L);
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                ZonedDateTime now = plugin.now();
                int next = plugin.nextSlot(now);
                if (next < 0) return;
                long min = Math.max(1, (long) Math.ceil(
                        Duration.between(now, plugin.slotTime(next)).toSeconds() / 60.0));
                Component t = Component.text("Nächster LootDrop", NamedTextColor.RED, TextDecoration.BOLD);
                Component s = Component.text("um " + Util.hour(next) + " Uhr (in ", NamedTextColor.WHITE)
                        .append(Component.text(Util.duration(min), NamedTextColor.GOLD, TextDecoration.BOLD))
                        .append(Component.text(")", NamedTextColor.WHITE));
                for (Player pl : Bukkit.getOnlinePlayers()) {
                    pl.showTitle(Title.title(t, s, Title.Times.times(
                            Duration.ofMillis(400), Duration.ofSeconds(4), Duration.ofSeconds(1))));
                }
            }, 120L);
        }
    }

    /** Niemand hat den Drop geholt -> alles verschwindet. */
    private void expire(Drop d) {
        if (active != d || d.opened) return;
        boolean finale = !d.test && d.slot == plugin.lastHour();
        Bukkit.broadcast(Component.text("❄ Der " + Util.hour(d.slot)
                + "-Uhr-LootDrop wurde nicht abgeholt und ist verschwunden.", NamedTextColor.GRAY));
        removeActive();
        if (finale) {
            plugin.data().finished = true;
            plugin.data().save();
            plugin.countdown().stop();
        }
    }

    /** Kiste wurde leer geraeumt -> aufraeumen. */
    void removeEmptied(Drop d) {
        if (active == d) removeActive();
    }

    private void removeVisuals(Drop d) {
        if (d.descent != null) d.descent.cancel();
        if (d.timeout != null) d.timeout.cancel();
        if (d.crate != null) d.crate.remove();
        for (ItemDisplay e : d.balloon) e.remove();
        d.balloon.clear();
        if (d.label != null) d.label.remove();
    }

    void removeActive() {
        Drop d = active;
        if (d == null) return;
        active = null;
        stopMarkers();
        removeVisuals(d);
        restoreTerrain(d);

        if (d.landed) {
            Block b = d.chest;
            if (b.getState() instanceof Chest ch) ch.getBlockInventory().clear();
            if (b.getType() == Material.CHEST) b.setType(Material.AIR);
        }

        int cx = d.chest.getX() >> 4, cz = d.chest.getZ() >> 4;
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                d.world.removePluginChunkTicket(cx + dx, cz + dz, plugin);

        if (!d.test) {
            plugin.data().activeSlot = -1;
            plugin.data().save();
        }
    }

    /** Beim Abschalten: Welt aufraeumen, Datenstand behalten (ungeoeffneter Drop wird neu gespawnt). */
    void shutdown() {
        Drop d = active;
        stopMarkers();
        if (d == null) return;
        removeVisuals(d);
        restoreTerrain(d);
        if (d.landed) {
            Block b = d.chest;
            if (b.getState() instanceof Chest ch) ch.getBlockInventory().clear();
            if (b.getType() == Material.CHEST) b.setType(Material.AIR);
        }
    }

    /** Nach Neustart: Reste entfernen, ungeoeffneten Drop neu spawnen lassen. */
    void cleanupAfterRestart() {
        DataStore ds = plugin.data();
        if (ds.activeSlot < 0) return;
        World w = Bukkit.getWorld(ds.activeWorld);
        final int x = ds.ax, y = ds.ay, z = ds.az;
        final String ground = ds.activeGround;
        if (w != null) {
            w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(c -> {
                Block g = w.getBlockAt(x, y - 1, z);
                if (g.getType() == Material.BEACON && ground != null && !ground.isEmpty()) {
                    g.setBlockData(Bukkit.createBlockData(ground), false);
                }
                Block pane = w.getBlockAt(x, y + 1, z);
                if (pane.getType() == Material.RED_STAINED_GLASS_PANE) pane.setType(Material.AIR, false);
                Block b = w.getBlockAt(x, y, z);
                if (b.getType() == Material.CHEST) {
                    if (b.getState() instanceof Chest ch) ch.getBlockInventory().clear();
                    b.setType(Material.AIR);
                }
            });
        }
        if (!ds.activeOpened) ds.spawned.remove(ds.activeSlot);
        ds.activeSlot = -1;
        ds.save();
    }
}
