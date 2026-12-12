package de.candycraft.lootdrops;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Kleiner Countdown (nur eine schmale Leiste oben) in den letzten Sekunden vor jeder vollen Stunde. */
final class Countdown {

    private final CandyDrops plugin;
    private final Map<UUID, BossBar> bars = new HashMap<>();
    private int lastSecs = -1;

    Countdown(CandyDrops plugin) {
        this.plugin = plugin;
    }

    void update(int slot, int secs) {
        int total = Math.max(1, plugin.countdownSeconds());
        Component name = Component.text("❄ ", NamedTextColor.WHITE)
                .append(Component.text("LootDrop", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text(" startet in: ", NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(secs + (secs == 1 ? " Sekunde" : " Sekunden"),
                        NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text("  –  Mach dich bereit!", NamedTextColor.GRAY));
        float prog = Math.max(0f, Math.min(1f, secs / (float) total));

        for (Player p : Bukkit.getOnlinePlayers()) {
            BossBar b = bars.get(p.getUniqueId());
            if (b == null) {
                b = BossBar.bossBar(name, prog, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
                bars.put(p.getUniqueId(), b);
                p.showBossBar(b);
            }
            b.name(name);
            b.progress(prog);
        }

        if (lastSecs != secs) {
            boolean first = lastSecs == -1;
            lastSecs = secs;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (first && secs > 5) {
                    p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.2f);
                } else if (secs <= 5) {
                    p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, 0.8f + (5 - secs) * 0.15f);
                }
            }
        }
    }

    void stop() {
        if (!bars.isEmpty()) {
            for (Map.Entry<UUID, BossBar> en : bars.entrySet()) {
                Player p = Bukkit.getPlayer(en.getKey());
                if (p != null) p.hideBossBar(en.getValue());
            }
            bars.clear();
        }
        lastSecs = -1;
    }

    void remove(Player p) {
        BossBar b = bars.remove(p.getUniqueId());
        if (b != null) p.hideBossBar(b);
    }
}
