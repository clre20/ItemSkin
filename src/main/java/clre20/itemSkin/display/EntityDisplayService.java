package clre20.itemSkin.display;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基岩版的掉落物與展示框也顯示 3D 模型。
 * <p>
 * 基岩版的 attachable（3D 模型）只用在拿在手上、戴在頭上的物品；掉落物和展示框一律畫成平面圖示。
 * 所以有 3D 外觀的掉落物／展示框物品，另外送一個只存在封包裡的隱形標記盔甲座「戴著」同一個外觀，只送給附近的基岩版玩家，
 * 基岩版材質包的 head 動畫把模型畫出來；掉落物本身對這些基岩版玩家隱藏（伺服器照常處理撿取、合併、消失）。
 * 展示框不隱藏（隱藏會連框一起不見），模型放在框的正前方把平面圖示蓋住。
 * <p>
 * 伺服器世界裡不產生實體。掉落物移動時用低頻率（follow-ticks，預設每 10 tick、而且有時間上限）送移動封包，
 * 中間由用戶端補間。Java 玩家不受影響。資料結構都可以多執行緒存取；目前所有工作都排在主執行緒。
 */
public final class EntityDisplayService implements Listener {

    private static final class Proxy {
        final UUID target;
        final boolean frame;
        final int standId;
        final UUID standUuid = UUID.randomUUID();
        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        volatile UUID world;
        volatile String skinId;
        volatile ItemStack shown;
        volatile double scale;
        volatile double x;
        volatile double y;
        volatile double z;
        volatile float yaw;

        Proxy(UUID target, boolean frame, int standId) {
            this.target = target;
            this.frame = frame;
            this.standId = standId;
        }
    }

    private final ItemSkin plugin;
    private final Map<UUID, Proxy> proxies = new ConcurrentHashMap<>();
    /** 基岩版玩家 → 看得到的代理（目標實體 UUID）。 */
    private final Map<UUID, Set<UUID>> seen = new ConcurrentHashMap<>();
    private BukkitTask task;
    private boolean running;
    private Iterator<Proxy> cursor = java.util.Collections.emptyIterator();

    public EntityDisplayService(ItemSkin plugin) {
        this.plugin = plugin;
    }

    private boolean geyser() {
        return Bukkit.getPluginManager().getPlugin("Geyser-Spigot") != null
                || Bukkit.getPluginManager().getPlugin("floodgate") != null;
    }

    private boolean drops() {
        return running && plugin.config().bedrock3dDrops();
    }

    private boolean frames() {
        return running && plugin.config().bedrock3dItemFrames();
    }

    public void start() {
        stop();
        if (!plugin.config().bedrock3dDrops() && !plugin.config().bedrock3dItemFrames() || !geyser()) {
            return;
        }
        if (!VirtualPackets.available()) {
            plugin.getLogger().warning(plugin.messages().console("block-display-no-packetevents"));
            return;
        }
        running = true;
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntitiesByClasses(Item.class, ItemFrame.class)) {
                track(e);
            }
        }
        int period = Math.max(2, plugin.config().bedrock3dFollowTicks());
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::follow, period, period);
    }

    public void stop() {
        running = false;
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (Proxy p : new ArrayList<>(proxies.values())) {
            untrack(p);
        }
        proxies.clear();
        seen.clear();
        cursor = java.util.Collections.emptyIterator();
    }

    public int count() {
        return proxies.size();
    }

    public int links() {
        int n = 0;
        for (Set<UUID> s : seen.values()) {
            n += s.size();
        }
        return n;
    }

    // ───────── 追蹤 ─────────

    /** 物品上的 3D 外觀 id；沒有時回傳 null。 */
    private String skin3d(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        // 規則外觀只在封包裡：用給用戶端看的複本判斷
        ItemStack shown = plugin.rules().clientSide() ? plugin.rules().render(item) : null;
        String id = plugin.items().skinId((shown != null ? shown : item).getItemMeta());
        if (id == null) {
            return null;
        }
        Skin skin = plugin.packs().library().get(id);
        return skin != null && skin.type() == SkinType.THREE_D ? id : null;
    }

    private static ItemStack itemOf(Entity e) {
        if (e instanceof Item drop) {
            return drop.getItemStack();
        }
        if (e instanceof ItemFrame frame) {
            return frame.getItem();
        }
        return null;
    }

    /** 這個實體該有代理就建立（或換外觀），不該有就移除。 */
    private void track(Entity e) {
        if (!(e instanceof Item ? drops() : e instanceof ItemFrame && frames()) || !e.isValid()) {
            return;
        }
        ItemStack item = itemOf(e);
        String skinId = skin3d(item);
        Proxy cur = proxies.get(e.getUniqueId());
        if (cur != null && skinId != null && skinId.equals(cur.skinId)) {
            return;
        }
        if (cur != null) {
            untrack(cur);
        }
        if (skinId == null) {
            return;
        }
        Skin skin = plugin.packs().library().get(skinId);
        // 只帶原版材質與 item_model：基岩版用這兩個找自訂物品（頭顱的皮膚資料會讓 Geyser 改走自訂頭顱）
        Material type = item.getType();
        ItemStack shown = new ItemStack(type);
        ItemMeta meta = shown.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.setItemModel(plugin.items().modelKey(skin, type, false));
        shown.setItemMeta(meta);
        Proxy p = new Proxy(e.getUniqueId(), e instanceof ItemFrame, VirtualPackets.nextId(e.getWorld()));
        p.skinId = skinId;
        p.shown = shown;
        p.scale = e instanceof ItemFrame ? plugin.config().bedrock3dFrameScale() : plugin.config().bedrock3dDropScale();
        p.world = e.getWorld().getUID();
        place(p, e);
        proxies.put(e.getUniqueId(), p);
        for (Player pl : e.getWorld().getPlayers()) {
            if (BlockDisplayService.isBedrock(pl) && near(pl, p)) {
                show(pl, p, e);
            }
        }
    }

    private void untrack(Proxy p) {
        proxies.remove(p.target);
        Entity t = Bukkit.getEntity(p.target);
        for (UUID id : p.viewers.toArray(UUID[]::new)) {
            Player pl = Bukkit.getPlayer(id);
            Set<UUID> s = seen.get(id);
            if (s != null) {
                s.remove(p.target);
            }
            if (pl != null) {
                VirtualPackets.destroy(pl, p.standId);
                if (!p.frame && t != null && t.isValid()) {
                    pl.showEntity(plugin, t);
                }
            }
        }
        p.viewers.clear();
    }

    private boolean near(Player pl, Proxy p) {
        if (!pl.getWorld().getUID().equals(p.world)) {
            return false;
        }
        Location l = pl.getLocation();
        double r = plugin.config().blockDisplayDistance();
        double dx = l.getX() - p.x;
        double dy = l.getY() - p.y;
        double dz = l.getZ() - p.z;
        return dx * dx + dy * dy + dz * dz <= r * r;
    }

    private void show(Player pl, Proxy p, Entity target) {
        Set<UUID> s = seen.computeIfAbsent(pl.getUniqueId(), k -> ConcurrentHashMap.newKeySet());
        if (s.size() >= plugin.config().blockDisplayMaxPerPlayer() || !s.add(p.target)) {
            return;
        }
        p.viewers.add(pl.getUniqueId());
        VirtualPackets.spawnHeadStand(pl, p.standId, p.standUuid, p.x, p.y, p.z, p.yaw, p.shown, p.scale);
        if (!p.frame && target != null) {
            pl.hideEntity(plugin, target);
        }
    }

    private void hide(Player pl, Proxy p, Entity target) {
        Set<UUID> s = seen.get(pl.getUniqueId());
        if (s != null) {
            s.remove(p.target);
        }
        if (p.viewers.remove(pl.getUniqueId())) {
            VirtualPackets.destroy(pl, p.standId);
            if (!p.frame && target != null && target.isValid()) {
                pl.showEntity(plugin, target);
            }
        }
    }

    /**
     * 盔甲座的位置：模型的底部 = 盔甲座位置往下 scale 格。
     * 掉落物：模型放在掉落物上。展示框：模型中心在框的正前方，正面朝外。
     */
    private void place(Proxy p, Entity e) {
        Location l = e.getLocation();
        if (e instanceof ItemFrame frame) {
            BlockFace face = frame.getFacing();
            double half = p.scale / 2 + 0.04;
            p.x = l.getX() + face.getModX() * half;
            p.y = l.getY() + face.getModY() * half + p.scale / 2;
            p.z = l.getZ() + face.getModZ() * half;
            p.yaw = yawFacing(face);
            return;
        }
        p.x = l.getX();
        p.y = l.getY() + p.scale + 0.08;
        p.z = l.getZ();
        p.yaw = (e.getEntityId() * 37) % 360;
    }

    /** 讓模型正面（+X）朝向 face 的盔甲座轉向，和放好的方塊用同一套換算。 */
    private float yawFacing(BlockFace face) {
        double dx = face.getModX();
        double dz = face.getModZ();
        if (dx == 0 && dz == 0) {
            dz = 1;
        }
        double angle = Math.toDegrees(Math.atan2(-dz, dx));
        return (float) (-angle + plugin.config().blockDisplayBedrockYawOffset());
    }

    /**
     * 低頻率（follow-ticks）分批處理，每次有時間上限：目標不見或換了物品就移除或更新；掉落物移動了才送移動封包；
     * 基岩版玩家走近或走遠時補送或移除。
     */
    private void follow() {
        if (!running) {
            return;
        }
        long end = System.nanoTime() + (long) (plugin.config().blockDisplayCheckBudgetMs() * 1_000_000L);
        List<Player> bedrock = new ArrayList<>();
        for (Player pl : Bukkit.getOnlinePlayers()) {
            if (BlockDisplayService.isBedrock(pl)) {
                bedrock.add(pl);
            }
        }
        int n = proxies.size();
        while (n-- > 0 && System.nanoTime() < end) {
            if (!cursor.hasNext()) {
                cursor = new ArrayList<>(proxies.values()).iterator();
                if (!cursor.hasNext()) {
                    return;
                }
            }
            Proxy p = cursor.next();
            if (proxies.get(p.target) != p) {
                continue;
            }
            Entity t = Bukkit.getEntity(p.target);
            if (t == null || !t.isValid()) {
                untrack(p);
                continue;
            }
            if (!p.skinId.equals(skin3d(itemOf(t)))) {
                track(t);
                continue;
            }
            if (!p.frame) {
                double ox = p.x;
                double oy = p.y;
                double oz = p.z;
                place(p, t);
                p.world = t.getWorld().getUID();
                double dx = p.x - ox;
                double dy = p.y - oy;
                double dz = p.z - oz;
                if (dx * dx + dy * dy + dz * dz > 0.0025) {
                    for (UUID id : p.viewers) {
                        Player pl = Bukkit.getPlayer(id);
                        if (pl != null) {
                            VirtualPackets.move(pl, p.standId, p.x, p.y, p.z, p.yaw);
                        }
                    }
                }
            }
            for (Player pl : bedrock) {
                boolean in = near(pl, p);
                boolean has = p.viewers.contains(pl.getUniqueId());
                if (in && !has) {
                    show(pl, p, t);
                } else if (!in && has) {
                    hide(pl, p, t);
                }
            }
        }
    }

    // ───────── 玩家事件 ─────────

    private void forget(Player pl, boolean sendDestroy) {
        Set<UUID> s = seen.remove(pl.getUniqueId());
        if (s == null) {
            return;
        }
        for (UUID target : s) {
            Proxy p = proxies.get(target);
            if (p != null) {
                p.viewers.remove(pl.getUniqueId());
                if (sendDestroy) {
                    VirtualPackets.destroy(pl, p.standId);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        forget(event.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        forget(event.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        forget(event.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (running && BlockDisplayService.isBedrock(event.getPlayer())) {
            forget(event.getPlayer(), true);
        }
    }

    // ───────── 事件 ─────────

    /** 規則在同一個事件裡才套上外觀：下一 tick 再看。 */
    private void later(Entity e) {
        Bukkit.getScheduler().runTask(plugin, () -> track(e));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        if (drops()) {
            later(event.getEntity());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (!drops() && !frames()) {
            return;
        }
        for (Entity e : event.getEntities()) {
            if (e instanceof Item || e instanceof ItemFrame) {
                later(e);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        if (proxies.isEmpty()) {
            return;
        }
        for (Entity e : event.getEntities()) {
            Proxy p = proxies.get(e.getUniqueId());
            if (p != null) {
                untrack(p);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (proxies.isEmpty()) {
            return;
        }
        Proxy p = proxies.get(event.getEntity().getUniqueId());
        if (p != null) {
            untrack(p);
        }
    }

    /** 放進、拿出、轉動展示框的物品。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFrameInteract(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof ItemFrame frame && frames()) {
            later(frame);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFrameBreak(HangingBreakEvent event) {
        Proxy p = proxies.get(event.getEntity().getUniqueId());
        if (p != null) {
            untrack(p);
        }
    }
}
