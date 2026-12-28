package clre20.itemSkin.display;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinType;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Rotatable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 放好的黏液科技方塊也顯示外觀（只用 3D 外觀）。方塊本身不變，黏液科技照常運作；外觀是只存在封包裡的顯示用實體：
 * <ul>
 *   <li>Java 版：物品顯示實體（item_display），比方塊大一點點，把原本的方塊蓋住。</li>
 *   <li>基岩版：隱形的標記盔甲座「戴著」外觀，基岩版材質包的 head 動畫把模型移到方塊上。</li>
 *   <li>伺服器世界裡不產生任何實體；每位玩家只收到自己那一版、而且只收到附近（{@code view-distance}）最近的
 *       {@code max-per-player} 個。</li>
 *   <li>位置資料依「世界 → 區塊」存放，區塊載入、卸載時只處理那個區塊。</li>
 *   <li>放置、破壞、爆炸用事件更新；機器人移動等沒有事件的變動，由每 tick 有時間上限的檢查分批找出來，
 *       只檢查有玩家看得到的區塊。</li>
 * </ul>
 * 資料結構都可以多執行緒存取；目前所有工作都排在主執行緒。
 */
public final class BlockDisplayService implements Listener {

    /** 一個有外觀的黏液科技方塊（只在區塊載入時存在）。 */
    private static final class Entry {
        final World world;
        final int x;
        final int y;
        final int z;
        final long key;
        final int javaId;
        final int bedrockId;
        final UUID javaUuid = UUID.randomUUID();
        final UUID bedrockUuid = UUID.randomUUID();
        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        volatile String skinId;
        volatile String slimefunId;
        volatile ItemStack item;
        /** 轉成封包用的物品（第一次送出時轉換，之後重複使用）。 */
        volatile Object packetItem;
        volatile float angle;
        volatile float scale;
        volatile float tx;
        volatile float ty;
        volatile float tz;
        volatile double bedrockY;
        volatile float bedrockYaw;
        volatile int light = -1;
        volatile boolean enclosed;

        Entry(World world, int x, int y, int z, int javaId, int bedrockId) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.key = Block.getBlockKey(x, y, z);
            this.javaId = javaId;
            this.bedrockId = bedrockId;
        }

        double dist2(double px, double py, double pz) {
            double dx = x + 0.5 - px;
            double dy = y + 0.5 - py;
            double dz = z + 0.5 - pz;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    /** 一位玩家目前看到的外觀。 */
    private static final class Viewer {
        final UUID id;
        final boolean bedrock;
        final Map<Long, Entry> shown = new ConcurrentHashMap<>();
        /** 等著送出的外觀（近的在前）。 */
        final java.util.LinkedHashMap<Long, Entry> pending = new java.util.LinkedHashMap<>();
        volatile UUID world;
        volatile double lx = Double.NaN;
        volatile double ly;
        volatile double lz;
        volatile boolean dirty = true;
        /** 上次重算的 tick；走路觸發的重算最快每 MOVE_RECOMPUTE_TICKS tick 一次（傳送、登入、換世界不受限）。 */
        volatile long lastTick = Long.MIN_VALUE / 2;
        volatile boolean moved;

        Viewer(UUID id, boolean bedrock) {
            this.id = id;
            this.bedrock = bedrock;
        }
    }

    /** 剛不見的方塊：之後幾秒內在隔壁找同一個黏液科技方塊（機器人一次走一格）。 */
    private record Vanished(World world, int x, int y, int z, String slimefunId, long until) {
    }

    private static final BlockFace[] NEIGHBOURS = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN};
    private static final long VANISHED_TICKS = 100;
    private static final int VANISHED_MAX = 256;
    private static final long MOVE_RECOMPUTE_TICKS = 5;

    private final ItemSkin plugin;
    /** 世界 → 區塊 → 黏液科技方塊位置（所有方塊，包含沒載入的區塊；只存座標）。 */
    private final Map<UUID, Map<Long, Set<Long>>> known = new ConcurrentHashMap<>();
    /** 世界 → 區塊 → 已載入區塊裡有外觀的方塊。 */
    private final Map<UUID, Map<Long, Map<Long, Entry>>> active = new ConcurrentHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final List<Vanished> vanished = new ArrayList<>();
    private BukkitTask task;
    private BukkitTask rescanTask;
    private long tick;
    private boolean running;

    // 檢查的游標：目前要檢查的方塊（每輪重新取有玩家看得到的區塊）
    private Iterator<Entry> cursor = java.util.Collections.emptyIterator();
    private int watchedSize;

    // 統計
    private long statTicks;
    private long statNanos;
    private long statMaxNanos;
    private long lastWindowNanos;
    private long lastWindowTicks;
    private long lastWindowMax;
    private long lastViewNanos;
    private long maxViewNanos;
    private long spawnsSent;
    private long destroysSent;

    public BlockDisplayService(ItemSkin plugin) {
        this.plugin = plugin;
    }

    private boolean enabled() {
        return running && plugin.config().blockDisplayEnabled() && plugin.rules().ready()
                && plugin.rules().slimefun().available();
    }

    /** 伺服器啟動完成（黏液科技的方塊資料讀完）後開始；設定變更後重新開始。 */
    public void start() {
        stop();
        if (!plugin.config().blockDisplayEnabled()) {
            return;
        }
        if (!VirtualPackets.available()) {
            plugin.getLogger().warning(plugin.messages().console("block-display-no-packetevents"));
            return;
        }
        running = true;
        rebuildKnown();
        for (World w : Bukkit.getWorlds()) {
            for (Chunk c : w.getLoadedChunks()) {
                loadChunk(w, c.getX(), c.getZ());
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            viewer(p);
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        int minutes = plugin.config().blockDisplayRescanMinutes();
        if (minutes > 0) {
            long period = minutes * 1200L;
            rescanTask = Bukkit.getScheduler().runTaskTimer(plugin, this::rescan, period, period);
        }
    }

    public void stop() {
        running = false;
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (rescanTask != null) {
            rescanTask.cancel();
            rescanTask = null;
        }
        if (VirtualPackets.available()) {
            for (Viewer v : viewers.values()) {
                Player p = Bukkit.getPlayer(v.id);
                if (p != null && !v.shown.isEmpty()) {
                    VirtualPackets.destroy(p, ids(v, v.shown.values()));
                }
            }
        }
        viewers.clear();
        known.clear();
        active.clear();
        vanished.clear();
        cursor = java.util.Collections.emptyIterator();
    }

    // ───────── 統計（/itemskin display） ─────────

    public record Stats(int known, int active, int hidden, int viewers, int links, int entryLinks, int pending,
                        double avgTickMs,
                        double maxTickMs, double lastViewMs, double maxViewMs, long spawns, long destroys,
                        boolean running) {
    }

    public Stats stats() {
        int k = 0;
        for (Map<Long, Set<Long>> m : known.values()) {
            for (Set<Long> s : m.values()) {
                k += s.size();
            }
        }
        int a = 0;
        int h = 0;
        int el = 0;
        for (Map<Long, Map<Long, Entry>> m : active.values()) {
            for (Map<Long, Entry> c : m.values()) {
                a += c.size();
                for (Entry e : c.values()) {
                    el += e.viewers.size();
                    if (e.enclosed) {
                        h++;
                    }
                }
            }
        }
        int links = 0;
        int pend = 0;
        for (Viewer v : viewers.values()) {
            links += v.shown.size();
            pend += v.pending.size();
        }
        long t = lastWindowTicks > 0 ? lastWindowTicks : Math.max(1, statTicks);
        long n = lastWindowTicks > 0 ? lastWindowNanos : statNanos;
        long mx = lastWindowTicks > 0 ? lastWindowMax : statMaxNanos;
        return new Stats(k, a, h, viewers.size(), links, el, pend, n / 1e6 / t, mx / 1e6, lastViewNanos / 1e6,
                maxViewNanos / 1e6, spawnsSent, destroysSent, running);
    }

    public void resetMaxView() {
        maxViewNanos = 0;
    }

    public int count() {
        int a = 0;
        for (Map<Long, Map<Long, Entry>> m : active.values()) {
            for (Map<Long, Entry> c : m.values()) {
                a += c.size();
            }
        }
        return a;
    }

    // ───────── 方塊資料 ─────────

    private static long chunkOf(int x, int z) {
        return Chunk.getChunkKey(x >> 4, z >> 4);
    }

    /** 從黏液科技的方塊資料重建「世界 → 區塊 → 位置」。只在啟動與定時重掃時做一次。 */
    private void rebuildKnown() {
        known.clear();
        for (World w : Bukkit.getWorlds()) {
            Map<Long, Set<Long>> chunks = new ConcurrentHashMap<>();
            for (Location l : plugin.rules().slimefun().locations(w)) {
                chunks.computeIfAbsent(chunkOf(l.getBlockX(), l.getBlockZ()), k -> ConcurrentHashMap.newKeySet())
                        .add(Block.getBlockKey(l.getBlockX(), l.getBlockY(), l.getBlockZ()));
            }
            known.put(w.getUID(), chunks);
        }
    }

    /**
     * 定時重掃（預設 10 分鐘）：補上沒有事件的變動（其他插件改動黏液科技方塊等）。
     * 只更新已載入的區塊，結果和現在不同的才處理。
     */
    private void rescan() {
        if (!enabled()) {
            return;
        }
        Map<UUID, Map<Long, Set<Long>>> old = new HashMap<>(known);
        rebuildKnown();
        for (World w : Bukkit.getWorlds()) {
            Map<Long, Set<Long>> now = known.getOrDefault(w.getUID(), Map.of());
            Map<Long, Set<Long>> before = old.getOrDefault(w.getUID(), Map.of());
            Set<Long> chunks = new HashSet<>(now.keySet());
            chunks.addAll(before.keySet());
            for (long ck : chunks) {
                Set<Long> a = now.getOrDefault(ck, Set.of());
                Set<Long> b = before.getOrDefault(ck, Set.of());
                if (a.equals(b)) {
                    continue;
                }
                int cx = (int) ck;
                int cz = (int) (ck >> 32);
                if (w.isChunkLoaded(cx, cz)) {
                    for (long k : b) {
                        if (!a.contains(k)) {
                            removeEntry(w, k);
                        }
                    }
                    for (long k : a) {
                        if (!b.contains(k)) {
                            refresh(w, Block.getBlockKeyX(k), Block.getBlockKeyY(k), Block.getBlockKeyZ(k));
                        }
                    }
                }
            }
        }
    }

    private Map<Long, Entry> chunkEntries(World w, long ck, boolean create) {
        Map<Long, Map<Long, Entry>> chunks = create
                ? active.computeIfAbsent(w.getUID(), k -> new ConcurrentHashMap<>())
                : active.get(w.getUID());
        if (chunks == null) {
            return null;
        }
        return create ? chunks.computeIfAbsent(ck, k -> new ConcurrentHashMap<>()) : chunks.get(ck);
    }

    private Entry entryAt(World w, long key) {
        Map<Long, Entry> c = chunkEntries(w, chunkOf(Block.getBlockKeyX(key), Block.getBlockKeyZ(key)), false);
        return c == null ? null : c.get(key);
    }

    private void loadChunk(World w, int cx, int cz) {
        Map<Long, Set<Long>> chunks = known.get(w.getUID());
        Set<Long> locs = chunks == null ? null : chunks.get(Chunk.getChunkKey(cx, cz));
        if (locs == null || locs.isEmpty()) {
            return;
        }
        for (long k : locs.toArray(Long[]::new)) {
            refresh(w, Block.getBlockKeyX(k), Block.getBlockKeyY(k), Block.getBlockKeyZ(k));
        }
    }

    private void unloadChunk(World w, int cx, int cz) {
        Map<Long, Map<Long, Entry>> chunks = active.get(w.getUID());
        Map<Long, Entry> c = chunks == null ? null : chunks.remove(Chunk.getChunkKey(cx, cz));
        if (c != null) {
            for (Entry e : c.values()) {
                hideFromAll(e);
            }
        }
    }

    /**
     * 這個位置該顯示什麼就顯示什麼：不是黏液科技方塊或沒有 3D 外觀時移除；換了外觀就重送給看得到的玩家。
     * 也同步「世界 → 區塊 → 位置」。
     */
    private void refresh(World w, int x, int y, int z) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        long key = Block.getBlockKey(x, y, z);
        long ck = chunkOf(x, z);
        Block block = w.getBlockAt(x, y, z);
        String sfId = block.isEmpty() ? null : plugin.rules().slimefun().idAt(block.getLocation());
        Map<Long, Set<Long>> chunks = known.computeIfAbsent(w.getUID(), k -> new ConcurrentHashMap<>());
        if (sfId == null) {
            Set<Long> s = chunks.get(ck);
            if (s != null) {
                s.remove(key);
            }
            removeEntry(w, key);
            return;
        }
        chunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(key);
        String skinId = skinFor(sfId);
        Entry cur = entryAt(w, key);
        if (skinId == null) {
            removeEntry(w, key);
            return;
        }
        if (cur != null && skinId.equals(cur.skinId) && sfId.equals(cur.slimefunId)) {
            updateLight(cur, block);
            updateEnclosed(cur, block);
            return;
        }
        if (cur != null) {
            removeEntry(w, key);
        }
        Entry e = build(w, block, sfId, skinId);
        if (e != null) {
            chunkEntries(w, ck, true).put(key, e);
            markNearby(w, x, z);
        }
    }

    private String skinFor(String id) {
        // 會自己變色的方塊（彩虹羊毛等）：變色就是它的外觀，蓋上固定的模型反而看不到變色
        if (plugin.rules().slimefun().isColorCycling(id)) {
            return null;
        }
        String skinId = plugin.rules().skinForSlimefun(id);
        if (skinId == null) {
            return null;
        }
        Skin skin = plugin.packs().library().get(skinId);
        return skin != null && skin.type() == SkinType.THREE_D ? skinId : null;
    }

    private Entry build(World w, Block block, String sfId, String skinId) {
        Skin skin = plugin.packs().library().get(skinId);
        Material type = block.getType();
        if (skin == null || type.isAir()) {
            return null;
        }
        // 物品材質用黏液科技物品本身的材質：基岩版的自訂物品只對應這個材質（放好的方塊種類可能和物品不同）
        Material itemType = plugin.rules().slimefun().materialOf(sfId);
        if (itemType == null) {
            itemType = itemMaterial(type);
        }
        ItemStack item = new ItemStack(itemType);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return null;
        }
        meta.setItemModel(plugin.items().modelKey(skin, itemType, false));
        item.setItemMeta(meta);
        float angle = frontAngle(block.getBlockData());
        // 頭顱不佔滿一格：地上的頭顱在下半格，壁掛頭顱貼著牆、在中間高度（外觀模型的頭顱是置中的）
        float sx = 0;
        float sy = 0;
        float sz = 0;
        if (type == Material.PLAYER_HEAD) {
            sy = -0.25f;
        } else if (type == Material.PLAYER_WALL_HEAD && block.getBlockData() instanceof Directional d) {
            sx = (float) -d.getFacing().getModX() * 0.25f;
            sz = (float) -d.getFacing().getModZ() * 0.25f;
        }
        // 頭顱的外層（帽子層）比頭大一圈（每邊 0.25 像素），有畫外層的頭顱會從模型裡透出來：頭顱用 1.07 倍蓋過外層
        boolean head = type == Material.PLAYER_HEAD || type == Material.PLAYER_WALL_HEAD;
        float scale = head ? 1.07f : 1.01f;
        if (!head) {
            // 放大是以方塊中心為準：比半格矮的模型（太陽能板、全息投影機）放大後頂面反而往下，會被原本的方塊蓋住。
            // 改成以方塊底部為準放大（底部往下 0.002 格），每個面都會比原本的方塊稍微大一點
            sy += (scale - 1) * 0.5f - 0.002f;
        }
        Entry e = new Entry(w, block.getX(), block.getY(), block.getZ(), VirtualPackets.nextId(w), VirtualPackets.nextId(w));
        e.slimefunId = sfId;
        e.skinId = skinId;
        e.item = item;
        e.angle = angle;
        e.scale = scale;
        e.tx = sx;
        e.ty = sy;
        e.tz = sz;
        // 基岩版：站在方塊上面一格（實體的亮度取自所在的方塊，站在方塊裡會全黑）；
        // head 動畫把模型底部放在方塊底部；壁掛頭顱再往上、往牆邊移
        e.bedrockY = 1.0 + (type == Material.PLAYER_WALL_HEAD ? 0.25 : 0);
        e.bedrockYaw = bedrockYaw(angle);
        updateLight(e, block);
        updateEnclosed(e, block);
        return e;
    }

    /** 方塊本身不透光，顯示實體在方塊裡會全黑：亮度改用上方那格的光。有變才送。 */
    private void updateLight(Entry e, Block block) {
        Block up = block.getRelative(BlockFace.UP);
        int light = VirtualPackets.packLight(up.getLightFromBlocks(), up.getLightFromSky());
        if (light == e.light) {
            return;
        }
        boolean first = e.light == -1;
        e.light = light;
        if (first) {
            return;
        }
        for (UUID id : e.viewers) {
            Viewer v = viewers.get(id);
            Player p = Bukkit.getPlayer(id);
            if (v != null && p != null && !v.bedrock) {
                VirtualPackets.brightness(p, e.javaId, light);
            }
        }
    }

    /** 六面都被不透明方塊包住就不顯示（看不到）。 */
    private void updateEnclosed(Entry e, Block block) {
        boolean enclosed = false;
        if (plugin.config().blockDisplayHideEnclosed()) {
            enclosed = true;
            for (BlockFace f : NEIGHBOURS) {
                if (!block.getRelative(f).getType().isOccluding()) {
                    enclosed = false;
                    break;
                }
            }
        }
        if (enclosed == e.enclosed) {
            return;
        }
        e.enclosed = enclosed;
        if (enclosed) {
            hideFromAll(e);
        } else {
            markNearby(e.world, e.x, e.z);
        }
    }

    private void removeEntry(World w, long key) {
        Map<Long, Entry> c = chunkEntries(w, chunkOf(Block.getBlockKeyX(key), Block.getBlockKeyZ(key)), false);
        Entry e = c == null ? null : c.remove(key);
        if (e != null) {
            hideFromAll(e);
        }
    }

    /** 從所有看得到的玩家畫面上移除。 */
    private void hideFromAll(Entry e) {
        for (UUID id : e.viewers.toArray(UUID[]::new)) {
            Viewer v = viewers.get(id);
            if (v != null) {
                v.shown.remove(e.key);
                v.pending.remove(e.key, e);
                Player p = Bukkit.getPlayer(id);
                if (p != null) {
                    VirtualPackets.destroy(p, v.bedrock ? e.bedrockId : e.javaId);
                    destroysSent++;
                }
            }
        }
        e.viewers.clear();
    }

    /** 附近的玩家下一次要重算看得到哪些。 */
    private void markNearby(World w, int x, int z) {
        double r = plugin.config().blockDisplayDistance() + 16;
        for (Viewer v : viewers.values()) {
            if (w.getUID().equals(v.world) && !Double.isNaN(v.lx)) {
                double dx = v.lx - x;
                double dz = v.lz - z;
                if (dx * dx + dz * dz <= r * r) {
                    v.dirty = true;
                }
            }
        }
    }

    // ───────── 每 tick ─────────

    private void tick() {
        if (!enabled()) {
            return;
        }
        long t0 = System.nanoTime();
        tick++;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Viewer v = viewer(p);
            Location l = p.getLocation();
            UUID wid = l.getWorld().getUID();
            if (!wid.equals(v.world)) {
                v.world = wid;
                v.dirty = true;
            }
            if (!v.dirty && !Double.isNaN(v.lx)) {
                double dx = l.getX() - v.lx;
                double dy = l.getY() - v.ly;
                double dz = l.getZ() - v.lz;
                if (dx * dx + dy * dy + dz * dz >= 16) {
                    v.moved = true;
                }
            }
            // 快速飛行時不要每 tick 重算：走路觸發的重算有間隔，傳送等（dirty）馬上算
            if (v.moved && tick - v.lastTick >= MOVE_RECOMPUTE_TICKS) {
                v.dirty = true;
            }
            if (v.dirty) {
                long s = System.nanoTime();
                recompute(p, v, l);
                long d = System.nanoTime() - s;
                lastViewNanos = d;
                maxViewNanos = Math.max(maxViewNanos, d);
            }
            sendPending(p, v);
        }
        check(t0);
        long d = System.nanoTime() - t0;
        statTicks++;
        statNanos += d;
        statMaxNanos = Math.max(statMaxNanos, d);
        if (statTicks >= 200) {
            lastWindowTicks = statTicks;
            lastWindowNanos = statNanos;
            lastWindowMax = statMaxNanos;
            statTicks = 0;
            statNanos = 0;
            statMaxNanos = 0;
        }
    }

    private Viewer viewer(Player p) {
        return viewers.computeIfAbsent(p.getUniqueId(), id -> new Viewer(id, isBedrock(p)));
    }

    /** 算出這位玩家該看到哪些（附近、最近的 max-per-player 個），和現在的差異送出。 */
    private void recompute(Player p, Viewer v, Location l) {
        v.dirty = false;
        v.moved = false;
        v.lastTick = tick;
        v.lx = l.getX();
        v.ly = l.getY();
        v.lz = l.getZ();
        if (v.bedrock && !plugin.config().blockDisplayBedrock()) {
            return;
        }
        double r = plugin.config().blockDisplayDistance();
        double r2 = r * r;
        int max = plugin.config().blockDisplayMaxPerPlayer();
        Map<Long, Map<Long, Entry>> chunks = active.get(l.getWorld().getUID());
        List<Entry> near = new ArrayList<>();
        double[] dist = new double[64];
        if (chunks != null && !chunks.isEmpty()) {
            int cr = (int) Math.ceil(r / 16.0);
            int pcx = l.getBlockX() >> 4;
            int pcz = l.getBlockZ() >> 4;
            for (int cx = pcx - cr; cx <= pcx + cr; cx++) {
                for (int cz = pcz - cr; cz <= pcz + cr; cz++) {
                    Map<Long, Entry> c = chunks.get(Chunk.getChunkKey(cx, cz));
                    if (c == null) {
                        continue;
                    }
                    for (Entry e : c.values()) {
                        if (e.enclosed) {
                            continue;
                        }
                        double d = e.dist2(v.lx, v.ly, v.lz);
                        if (d <= r2) {
                            if (near.size() == dist.length) {
                                dist = java.util.Arrays.copyOf(dist, dist.length * 2);
                            }
                            dist[near.size()] = d;
                            near.add(e);
                        }
                    }
                }
            }
        }
        List<Entry> found = nearest(near, dist, max);
        Map<Long, Entry> want = new HashMap<>(found.size() * 2);
        for (Entry e : found) {
            want.put(e.key, e);
        }
        List<Entry> gone = new ArrayList<>();
        for (Entry e : v.shown.values()) {
            if (want.get(e.key) != e) {
                gone.add(e);
            }
        }
        if (!gone.isEmpty()) {
            for (Entry e : gone) {
                v.shown.remove(e.key);
                e.viewers.remove(v.id);
            }
            VirtualPackets.destroy(p, ids(v, gone));
            destroysSent += gone.size();
        }
        v.pending.clear();
        for (Entry e : found) {
            if (!v.shown.containsKey(e.key)) {
                v.pending.put(e.key, e);
            }
        }
    }

    /** 最近的 max 個，近的在前（先用快速選擇切出 max 個，再只排序這些）。 */
    private static List<Entry> nearest(List<Entry> list, double[] dist, int max) {
        int n = list.size();
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) {
            idx[i] = i;
        }
        if (n > max) {
            int lo = 0;
            int hi = n - 1;
            int k = max - 1;
            java.util.concurrent.ThreadLocalRandom rnd = java.util.concurrent.ThreadLocalRandom.current();
            while (lo < hi) {
                double pv = dist[idx[lo + rnd.nextInt(hi - lo + 1)]];
                int i = lo;
                int j = hi;
                while (i <= j) {
                    while (dist[idx[i]] < pv) {
                        i++;
                    }
                    while (dist[idx[j]] > pv) {
                        j--;
                    }
                    if (i <= j) {
                        int t = idx[i];
                        idx[i] = idx[j];
                        idx[j] = t;
                        i++;
                        j--;
                    }
                }
                if (k <= j) {
                    hi = j;
                } else if (k >= i) {
                    lo = i;
                } else {
                    break;
                }
            }
            n = max;
        }
        long[] packed = new long[n];
        for (int i = 0; i < n; i++) {
            // 距離（正數的 double 位元可直接比大小）只取高 40 位，低 24 位放索引
            packed[i] = (Double.doubleToLongBits(dist[idx[i]]) & ~0xFFFFFFL) | idx[i];
        }
        java.util.Arrays.sort(packed);
        List<Entry> out = new ArrayList<>(n);
        for (long x : packed) {
            out.add(list.get((int) (x & 0xFFFFFFL)));
        }
        return out;
    }

    /** 一次送太多會塞住連線：每位玩家每 tick 最多送 spawn-per-tick 個，近的先送。 */
    private void sendPending(Player p, Viewer v) {
        int n = plugin.config().blockDisplaySpawnPerTick();
        Iterator<Entry> it = v.pending.values().iterator();
        while (n-- > 0 && it.hasNext()) {
            Entry e = it.next();
            it.remove();
            if (e.enclosed || v.shown.containsKey(e.key)) {
                continue;
            }
            v.shown.put(e.key, e);
            e.viewers.add(v.id);
            if (v.bedrock) {
                VirtualPackets.spawnHeadStand(p, e.bedrockId, e.bedrockUuid, e.x + 0.5 + e.tx, e.y + e.bedrockY,
                        e.z + 0.5 + e.tz, e.bedrockYaw, packetItem(e), 1.0);
            } else {
                VirtualPackets.spawnItemDisplay(p, e.javaId, e.javaUuid, e.x + 0.5, e.y + 0.5, e.z + 0.5, packetItem(e),
                        e.tx, e.ty, e.tz, e.angle, e.scale, e.light, plugin.config().blockDisplayViewRange());
            }
            spawnsSent++;
        }
    }

    private static Object packetItem(Entry e) {
        Object o = e.packetItem;
        if (o == null) {
            o = VirtualPackets.convert(e.item);
            e.packetItem = o;
        }
        return o;
    }

    private static int[] ids(Viewer v, Collection<Entry> list) {
        int[] out = new int[list.size()];
        int i = 0;
        for (Entry e : list) {
            out[i++] = v.bedrock ? e.bedrockId : e.javaId;
        }
        return out;
    }

    /**
     * 沒有事件的變動（機器人移動、連鎖挖掘、其他插件）：每 tick 檢查一批有玩家看得到的方塊，
     * 時間到（check-budget-ms，預設 0.5 ms）就停，下一 tick 接著檢查。同時更新亮度與是否被包住。
     */
    private void check(long t0) {
        long budget = (long) (plugin.config().blockDisplayCheckBudgetMs() * 1_000_000L);
        long end = System.nanoTime() + budget;
        // 剛不見的方塊：在隔壁找同一個黏液科技方塊
        if (!vanished.isEmpty()) {
            for (Iterator<Vanished> it = vanished.iterator(); it.hasNext() && System.nanoTime() < end; ) {
                Vanished vn = it.next();
                boolean found = false;
                for (BlockFace f : NEIGHBOURS) {
                    int nx = vn.x() + f.getModX();
                    int ny = vn.y() + f.getModY();
                    int nz = vn.z() + f.getModZ();
                    if (!vn.world().isChunkLoaded(nx >> 4, nz >> 4)
                            || entryAt(vn.world(), Block.getBlockKey(nx, ny, nz)) != null) {
                        continue;
                    }
                    Block b = vn.world().getBlockAt(nx, ny, nz);
                    if (!b.isEmpty() && vn.slimefunId().equals(plugin.rules().slimefun().idAt(b.getLocation()))) {
                        refresh(vn.world(), nx, ny, nz);
                        found = true;
                    }
                }
                if (found || tick >= vn.until()) {
                    it.remove();
                }
            }
        }
        // 每個方塊每隔 check-interval-seconds 秒檢查一次：每 tick 只檢查 總數 ÷ (秒數 × 20) 個，而且不超過時間上限
        int quota = Math.max(1, (int) Math.ceil(watchedSize / (plugin.config().blockDisplayCheckIntervalSeconds() * 20.0)));
        while (quota-- > 0 && System.nanoTime() < end) {
            if (!cursor.hasNext()) {
                List<Entry> w = watched();
                watchedSize = w.size();
                cursor = w.iterator();
                if (!cursor.hasNext()) {
                    return;
                }
            }
            Entry e = cursor.next();
            Map<Long, Entry> c = chunkEntries(e.world, chunkOf(e.x, e.z), false);
            if (c == null || c.get(e.key) != e || !e.world.isChunkLoaded(e.x >> 4, e.z >> 4)) {
                continue;
            }
            Block b = e.world.getBlockAt(e.x, e.y, e.z);
            String id = b.isEmpty() ? null : plugin.rules().slimefun().idAt(b.getLocation());
            if (!e.slimefunId.equals(id)) {
                String old = e.slimefunId;
                refresh(e.world, e.x, e.y, e.z);
                // 大量方塊同時不見（WorldEdit 清除等）不是機器人移動：只追蹤前 VANISHED_MAX 個
                if (id == null && vanished.size() < VANISHED_MAX) {
                    vanished.add(new Vanished(e.world, e.x, e.y, e.z, old, tick + VANISHED_TICKS));
                }
                continue;
            }
            updateLight(e, b);
            updateEnclosed(e, b);
        }
    }

    /** 有玩家在附近的區塊裡的方塊（每輪重新取一次）。 */
    private List<Entry> watched() {
        Set<Long> seen = new HashSet<>();
        List<Entry> out = new ArrayList<>();
        int cr = (int) Math.ceil(plugin.config().blockDisplayDistance() / 16.0);
        for (Viewer v : viewers.values()) {
            if (v.world == null || Double.isNaN(v.lx)) {
                continue;
            }
            Map<Long, Map<Long, Entry>> chunks = active.get(v.world);
            if (chunks == null) {
                continue;
            }
            int pcx = (int) Math.floor(v.lx) >> 4;
            int pcz = (int) Math.floor(v.lz) >> 4;
            for (int cx = pcx - cr; cx <= pcx + cr; cx++) {
                for (int cz = pcz - cr; cz <= pcz + cr; cz++) {
                    long ck = Chunk.getChunkKey(cx, cz);
                    Map<Long, Entry> c = chunks.get(ck);
                    if (c != null && seen.add(ck ^ v.world.getMostSignificantBits())) {
                        out.addAll(c.values());
                    }
                }
            }
        }
        return out;
    }

    // ───────── 方向 ─────────

    /**
     * 外觀模型的正面在東面（+X，背包圖示的左面）。回傳讓正面朝向方塊方向的繞 Y 軸角度（度，逆時針為正）。
     * 有方向的方塊（熔爐、發射器）看 facing，頭顱看 rotation；沒有方向時朝南。
     */
    static float frontAngle(BlockData data) {
        BlockFace face = BlockFace.SOUTH;
        if (data instanceof Directional d) {
            face = d.getFacing();
        } else if (data instanceof Rotatable r) {
            face = r.getRotation();
        }
        double dx = face.getDirection().getX();
        double dz = face.getDirection().getZ();
        if (dx == 0 && dz == 0) {
            dz = 1; // 朝上、朝下的方塊：正面朝南
        }
        // +X 轉 θ 後 = (cosθ, -sinθ)
        return (float) Math.toDegrees(Math.atan2(-dz, dx));
    }

    /** 基岩版盔甲座的轉向（度）。由實測對齊，見 config 的 block-display.bedrock-yaw-offset。 */
    private float bedrockYaw(float angle) {
        return (float) (-angle + plugin.config().blockDisplayBedrockYawOffset());
    }

    /** 方塊對應的物品材質（壁掛頭顱 → 頭顱）；基岩版用這個材質找自訂物品對應。 */
    private static Material itemMaterial(Material block) {
        return switch (block) {
            case PLAYER_WALL_HEAD -> Material.PLAYER_HEAD;
            default -> block.isItem() ? block : Material.PLAYER_HEAD;
        };
    }

    static boolean isBedrock(Player p) {
        // Floodgate 的玩家 UUID 前 64 位元是 0
        return p.getUniqueId().getMostSignificantBits() == 0L;
    }

    // ───────── 玩家事件 ─────────

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (running) {
            viewer(event.getPlayer()).dirty = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Viewer v = viewers.remove(event.getPlayer().getUniqueId());
        if (v != null) {
            for (Entry e : v.shown.values()) {
                e.viewers.remove(v.id);
            }
            v.shown.clear();
            v.pending.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Viewer v = viewers.get(event.getPlayer().getUniqueId());
        if (v != null) {
            v.dirty = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Viewer v = viewers.get(event.getPlayer().getUniqueId());
        if (v != null) {
            // 換世界時用戶端已經清掉舊世界的實體：只清紀錄
            for (Entry e : v.shown.values()) {
                e.viewers.remove(v.id);
            }
            v.shown.clear();
            v.pending.clear();
            v.dirty = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Viewer v = viewers.get(event.getPlayer().getUniqueId());
        if (v != null) {
            for (Entry e : v.shown.values()) {
                e.viewers.remove(v.id);
            }
            v.shown.clear();
            v.pending.clear();
            v.dirty = true;
        }
    }

    // ───────── 方塊事件 ─────────

    /** 幾 tick 後再檢查（黏液科技在同一個事件裡才寫入或刪除方塊資料）；連同六個鄰居（是否被包住會變）。 */
    private void later(List<Block> blocks) {
        if (!enabled() || blocks.isEmpty()) {
            return;
        }
        List<int[]> pos = new ArrayList<>(blocks.size());
        World w = blocks.get(0).getWorld();
        for (Block b : blocks) {
            pos.add(new int[]{b.getX(), b.getY(), b.getZ()});
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!enabled()) {
                return;
            }
            Set<Long> done = new HashSet<>();
            for (int[] p : pos) {
                if (done.add(Block.getBlockKey(p[0], p[1], p[2]))) {
                    refresh(w, p[0], p[1], p[2]);
                }
                for (BlockFace f : NEIGHBOURS) {
                    long k = Block.getBlockKey(p[0] + f.getModX(), p[1] + f.getModY(), p[2] + f.getModZ());
                    Entry e = entryAt(w, k);
                    if (e != null && done.add(k) && w.isChunkLoaded(e.x >> 4, e.z >> 4)) {
                        updateEnclosed(e, w.getBlockAt(e.x, e.y, e.z));
                    }
                }
            }
        }, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        later(List.of(event.getBlock()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!enabled()) {
            return;
        }
        // 先移除，避免方塊挖掉後外觀還留著；如果其實沒被挖掉，稍後的檢查會再補上
        Block b = event.getBlock();
        removeEntry(b.getWorld(), Block.getBlockKey(b.getX(), b.getY(), b.getZ()));
        later(List.of(b));
    }

    /**
     * 爆炸：黏液科技在自己的監聽器裡把它的方塊從清單拿掉、自己決定要不要炸掉，所以最後的清單裡看不到。
     * 先在最早的時候記下爆炸範圍內有外觀的方塊，2 tick 後逐一重新檢查（沒被炸掉的會維持原樣）。
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityExplodeEarly(EntityExplodeEvent event) {
        explodedEarly(event.blockList());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockExplodeEarly(BlockExplodeEvent event) {
        explodedEarly(event.blockList());
    }

    private void explodedEarly(List<Block> blocks) {
        if (!enabled() || blocks.isEmpty()) {
            return;
        }
        List<Block> shownHere = new ArrayList<>();
        for (Block b : blocks) {
            if (entryAt(b.getWorld(), Block.getBlockKey(b.getX(), b.getY(), b.getZ())) != null) {
                shownHere.add(b);
            }
        }
        later(shownHere);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        exploded(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        exploded(event.blockList());
    }

    private void exploded(List<Block> blocks) {
        if (!enabled() || blocks.isEmpty()) {
            return;
        }
        for (Block b : blocks) {
            removeEntry(b.getWorld(), Block.getBlockKey(b.getX(), b.getY(), b.getZ()));
        }
        later(new ArrayList<>(blocks));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!enabled()) {
            return;
        }
        World w = event.getWorld();
        int cx = event.getChunk().getX();
        int cz = event.getChunk().getZ();
        // 下一 tick 再讀：區塊載入事件裡讀方塊可能拿到還沒準備好的資料
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (enabled() && w.isChunkLoaded(cx, cz)) {
                loadChunk(w, cx, cz);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        if (running) {
            unloadChunk(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
        }
    }
}
