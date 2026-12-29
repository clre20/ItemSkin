package clre20.itemSkin.rule;

import clre20.itemSkin.ItemSkin;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 清掉舊版（1.8.0 以前）寫進物品的規則外觀：規則外觀改成只在封包裡套之後，伺服器上的物品要和新做出來的一樣，
 * 黏液科技的物流、蓬鬆桶、儲存單元、原版容器的疊放才會正常。
 * <ul>
 *   <li>黏液科技機器的格子：伺服器啟動完成時一次掃完（機器開始運作、儲存單元快取範本之前），改過的機器標記存檔。</li>
 *   <li>原版容器（箱子、木桶、界伏盒、漏斗等）：區塊載入時排隊，每 tick 有時間上限，同一個區塊這次開機只掃一次。</li>
 *   <li>玩家背包、打開的容器、掉落物、展示框由 {@link RuleService} 原本的事件處理。</li>
 * </ul>
 * 只在主執行緒使用。
 */
public final class LegacyCleanup implements Listener {

    private static final long BUDGET_NANOS = 1_000_000L;

    private final ItemSkin plugin;
    private final ArrayDeque<long[]> queue = new ArrayDeque<>();
    private final Map<UUID, Set<Long>> done = new HashMap<>();
    private final Map<UUID, Integer> worldIndex = new HashMap<>();
    private final java.util.List<UUID> worlds = new java.util.ArrayList<>();
    private BukkitTask task;
    private int cleanedSlots;

    public LegacyCleanup(ItemSkin plugin) {
        this.plugin = plugin;
    }

    private boolean containersOn() {
        return plugin.rules().clientSide() && plugin.config().ruleCleanupContainers();
    }

    /** 伺服器啟動完成（或插件中途載入）時呼叫：掃黏液科技機器，並把已載入的區塊排進佇列。 */
    public void start() {
        if (!plugin.rules().clientSide()) {
            return;
        }
        if (plugin.config().ruleCleanupSlimefun()) {
            // 黏液科技在伺服器開始運作後的第一個排程才讀方塊資料：分幾次掃，已清過的格子不會再動
            for (long delay : new long[]{1L, 20L, 100L, 600L}) {
                Bukkit.getScheduler().runTaskLater(plugin, this::sweepSlimefun, delay);
            }
        }
        if (containersOn()) {
            for (World w : Bukkit.getWorlds()) {
                for (Chunk c : w.getLoadedChunks()) {
                    enqueue(w, c.getX(), c.getZ());
                }
            }
        }
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        queue.clear();
    }

    private void sweepSlimefun() {
        SlimefunHook sf = plugin.rules().slimefun();
        if (!sf.available() || !plugin.rules().clientSide()) {
            return;
        }
        long start = System.nanoTime();
        int machines = 0;
        int slots = 0;
        for (World w : Bukkit.getWorlds()) {
            for (Location loc : sf.locations(w)) {
                Object menu = sf.menuAt(loc);
                Inventory inv = sf.inventoryOf(menu);
                if (inv == null) {
                    continue;
                }
                int n = cleanInventory(inv);
                if (n > 0) {
                    sf.markDirty(menu);
                    sf.rebuildStorageCache(loc, menu);
                    machines++;
                    slots += n;
                }
            }
        }
        long ms = (System.nanoTime() - start) / 1_000_000L;
        if (slots > 0 || ms > 50) {
            plugin.getLogger().info(plugin.messages().console("cleanup-slimefun",
                    "machines", machines, "slots", slots, "ms", ms));
        }
    }

    private int cleanInventory(Inventory inv) {
        RuleService rules = plugin.rules();
        int changed = 0;
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && rules.clean(item)) {
                inv.setItem(i, item);
                changed++;
            }
        }
        return changed;
    }

    /** 伺服器啟動完成：黏液科技的方塊資料已讀完，機器還沒開始運作。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onServerLoad(org.bukkit.event.server.ServerLoadEvent event) {
        start();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (containersOn()) {
            enqueue(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
        }
    }

    private void enqueue(World w, int x, int z) {
        long key = Chunk.getChunkKey(x, z);
        if (!done.computeIfAbsent(w.getUID(), k -> new HashSet<>()).add(key)) {
            return;
        }
        Integer idx = worldIndex.get(w.getUID());
        if (idx == null) {
            idx = worlds.size();
            worlds.add(w.getUID());
            worldIndex.put(w.getUID(), idx);
        }
        queue.add(new long[]{idx, x, z});
        if (task == null) {
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        }
    }

    private void tick() {
        long until = System.nanoTime() + BUDGET_NANOS;
        while (!queue.isEmpty() && System.nanoTime() < until) {
            long[] e = queue.poll();
            World w = Bukkit.getWorld(worlds.get((int) e[0]));
            if (w == null || !w.isChunkLoaded((int) e[1], (int) e[2])) {
                // 已經卸載：下次載入時再排
                if (w != null) {
                    Set<Long> d = done.get(w.getUID());
                    if (d != null) {
                        d.remove(Chunk.getChunkKey((int) e[1], (int) e[2]));
                    }
                }
                continue;
            }
            for (BlockState state : w.getChunkAt((int) e[1], (int) e[2]).getTileEntities(false)) {
                if (state instanceof Container c) {
                    cleanedSlots += cleanInventory(c.getInventory());
                }
            }
        }
        if (queue.isEmpty() && task != null) {
            task.cancel();
            task = null;
        }
    }

    /** /itemskin display 用：這次開機清掉的原版容器格數、還在排隊的區塊數。 */
    public int cleanedSlots() {
        return cleanedSlots;
    }

    public int queued() {
        return queue.size();
    }
}
