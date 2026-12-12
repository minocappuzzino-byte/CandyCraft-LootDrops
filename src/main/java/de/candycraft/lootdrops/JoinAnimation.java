package de.candycraft.lootdrops;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.time.Duration;
import java.time.ZonedDateTime;

/** Join-Animation: Der Weihnachtsmann hat Geschenke verloren. Echte Animation, kein grosses Bild. */
final class JoinAnimation {

    private static final int TOTAL_TICKS = 290;
    private static final TextColor PURPLE = TextColor.color(0xE060FF);
    private static final TextColor GREEN = TextColor.color(0x55FF55);

    private final CandyDrops plugin;

    JoinAnimation(CandyDrops plugin) {
        this.plugin = plugin;
    }

    void play(Player p, boolean withSanta) {
        // Glockenspiel (Jingle-Bells-Anfang)
        int[] ticks = {0, 4, 8, 16, 20, 24, 32, 36, 40, 44, 48};
        int[] notes = {10, 10, 10, 10, 10, 10, 10, 13, 6, 8, 10};
        for (int i = 0; i < ticks.length; i++) {
            final float pitch = (float) Math.pow(2.0, (notes[i] - 12) / 12.0);
            later(p, ticks[i], () -> p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 1f, pitch));
        }

        // Leiste oben: Zeit bis zum naechsten LootDrop (laeuft live mit)
        BossBar bar = BossBar.bossBar(Component.text("❄ CandyCraft ❄", NamedTextColor.RED, TextDecoration.BOLD),
                0f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        p.showBossBar(bar);

        // 1) Der Weihnachtsmann hat Geschenke verloren
        later(p, 0, () -> title(p,
                Component.text("Der Weihnachtsmann", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text("hat Geschenke verloren!", NamedTextColor.WHITE, TextDecoration.BOLD), 60));

        // 2) Heute in jeder vollen Stunde ...
        later(p, 70, () -> {
            title(p,
                    Component.text("Heute in jeder ", NamedTextColor.WHITE, TextDecoration.BOLD)
                            .append(Component.text("vollen Stunde", NamedTextColor.GOLD, TextDecoration.BOLD)),
                    Component.text("ein ", NamedTextColor.WHITE)
                            .append(Component.text("LootDrop", PURPLE, TextDecoration.BOLD))
                            .append(Component.text(" von ", NamedTextColor.WHITE))
                            .append(Component.text(plugin.firstHour() + " bis " + plugin.lastHour() + " Uhr!",
                                    GREEN, TextDecoration.BOLD)), 70);
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
        });

        // 3) Naechster LootDrop
        later(p, 150, () -> {
            title(p, Component.text("Nächster LootDrop:", NamedTextColor.WHITE, TextDecoration.BOLD),
                    nextDropText(), 70);
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 1.2f);
        });

        // 4) Viel Spass
        later(p, 230, () -> title(p, Component.text(" "),
                Component.text("Viel Spaß auf ", NamedTextColor.WHITE, TextDecoration.BOLD)
                        .append(Component.text("Candy", NamedTextColor.RED, TextDecoration.BOLD))
                        .append(Component.text("Craft", NamedTextColor.WHITE, TextDecoration.BOLD))
                        .append(Component.text("!", NamedTextColor.WHITE, TextDecoration.BOLD)), 55));

        // Weihnachtsmann (nur fuer diesen Spieler sichtbar) + Partikel + Leiste
        final ItemDisplay santa = withSanta ? spawnSanta(p) : null;
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t > TOTAL_TICKS) {
                    p.hideBossBar(bar);
                    if (santa != null && santa.isValid()) santa.remove();
                    cancel();
                    return;
                }
                if (t % 20 == 0) {
                    ZonedDateTime now = plugin.now();
                    int next = plugin.nextSlot(now);
                    if (next >= 0) {
                        long secs = Math.max(0, Duration.between(now, plugin.slotTime(next)).toSeconds());
                        long h = secs / 3600, m = (secs % 3600) / 60, s = secs % 60;
                        String clock = h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%02d:%02d", m, s);
                        bar.name(Component.text("❄ Nächster LootDrop in ", NamedTextColor.WHITE, TextDecoration.BOLD)
                                .append(Component.text(clock, NamedTextColor.GOLD, TextDecoration.BOLD))
                                .append(Component.text("  (" + Util.hour(next) + " Uhr)", NamedTextColor.GRAY)));
                    }
                }
                bar.progress(Math.min(1f, t / (float) TOTAL_TICKS));

                Location base = p.getLocation();
                double ang = t * 0.35;
                double h = (t % 40) / 40.0 * 2.3;
                for (int k = 0; k < 2; k++) {
                    double a = ang + k * Math.PI;
                    Location l = base.clone().add(Math.cos(a) * 1.2, h, Math.sin(a) * 1.2);
                    Color c = (k == 0) ? Color.RED : Color.WHITE;
                    p.spawnParticle(Particle.DUST, l, 1, 0, 0, 0, 0, new Particle.DustOptions(c, 1.4f));
                }
                p.spawnParticle(Particle.SNOWFLAKE, base.clone().add(0, 2.8, 0), 4, 1.6, 0.3, 1.6, 0.01);

                if (santa != null && santa.isValid()) {
                    Vector dir = p.getLocation().getDirection().setY(0);
                    if (dir.lengthSquared() < 0.0001) dir = new Vector(0, 0, 1);
                    dir.normalize();
                    Vector right = new Vector(-dir.getZ(), 0, dir.getX());
                    double bob = Math.sin(t * 0.18) * 0.12;
                    Location target = p.getEyeLocation().add(dir.multiply(3.2)).add(right.multiply(1.5))
                            .add(0, 0.1 + bob, 0);
                    santa.teleport(target);
                }
                t += 2;
            }
        }.runTaskTimer(plugin, 0L, 2L);

        // Kurze Chat-Info
        later(p, 20, () -> {
            p.sendMessage(Component.text("❄ Der Weihnachtsmann hat heute Geschenke verloren! ", NamedTextColor.RED,
                    TextDecoration.BOLD));
            p.sendMessage(Component.text("  Jede volle Stunde von " + plugin.firstHour() + " bis "
                    + plugin.lastHour() + " Uhr fällt ein LootDrop vom Himmel.", NamedTextColor.GRAY));
        });
    }

    private Component nextDropText() {
        ZonedDateTime now = plugin.now();
        int next = plugin.nextSlot(now);
        DropManager.Drop d = plugin.drops().active();
        if (d != null && !d.opened) {
            return Component.text("Ein LootDrop wartet gerade – folge dem roten Strahl!", NamedTextColor.GOLD,
                    TextDecoration.BOLD);
        }
        if (next < 0) {
            return Component.text("Heute folgen keine weiteren LootDrops", NamedTextColor.GRAY);
        }
        long min = Math.max(1, (long) Math.ceil(Duration.between(now, plugin.slotTime(next)).toSeconds() / 60.0));
        return Component.text("in ", NamedTextColor.WHITE)
                .append(Component.text(Util.duration(min), NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text(" (um " + Util.hour(next) + " Uhr)", NamedTextColor.GRAY));
    }

    private ItemDisplay spawnSanta(Player p) {
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(NamespacedKey.fromString("candycraft:santa"));
        it.setItemMeta(m);
        Location l = p.getEyeLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(3.2));
        return p.getWorld().spawn(l, ItemDisplay.class, e -> {
            e.setVisibleByDefault(false);
            e.setItemStack(it);
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            e.setBillboard(Display.Billboard.CENTER);
            e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(1.8f, 1.8f, 1.8f), new AxisAngle4f()));
            e.setBrightness(new Display.Brightness(15, 15));
            e.setTeleportDuration(3);
            e.setPersistent(false);
            e.addScoreboardTag(DropManager.TAG);
            p.showEntity(plugin, e);
        });
    }

    private void title(Player p, Component main, Component sub, int stayTicks) {
        p.showTitle(Title.title(main, sub, Title.Times.times(
                Duration.ofMillis(400), Duration.ofMillis(stayTicks * 50L), Duration.ofMillis(400))));
    }

    private void later(Player p, int delay, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) r.run();
        }, Math.max(1, delay));
    }
}
