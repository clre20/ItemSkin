package clre20.itemSkin.display;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基岩版的掉落物與展示框也顯示 3D 模型。
 * <p>
 * 基岩版的 attachable（3D 模型）只用在拿在手上、戴在頭上的物品；掉落物和展示框一律畫成平面圖示。
 * 所以有 3D 外觀的掉落物／展示框物品，另外放一個隱形的標記盔甲座「戴著」同一個外觀，只給基岩版玩家看，
 * 基岩版材質包的 head 動畫把模型畫出來；掉落物本身對基岩版玩家隱藏（伺服器照常處理撿取、合併、消失）。
 * 展示框不隱藏（隱藏會連框一起不見），模型放在框的正前方把平面圖示蓋住。
 * <p>
 * Java 玩家看不到這些盔甲座；盔甲座不存檔，跟著目標實體移動，目標不見或換了物品就移除。只在主執行緒使用。
 */
public final class EntityDisplayService implements Listener {

    /** head 動畫把模型底部放在盔甲座下方一格（乘上縮放）。 */
    private record Proxy(Entity target, ArmorStand stand, String skinId) {
    }

    private final ItemSkin plugin;
    private final NamespacedKey tagKey;
    private final Map<UUID, Proxy> proxies = new HashMap<>();
    private BukkitTask task;
    private int tick;

    public EntityDisplayService(ItemSkin plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "entity_display");
    }

    private boolean geyser() {
        return Bukkit.getPluginManager().getPlugin("Geyser-Spigot") != null
                || Bukkit.getPluginManager().getPlugin("floodgate") != null;
    }

    private boolean drops() {
        return plugin.config().bedrock3dDrops() && geyser();
    }

    private boolean frames() {
        return plugin.config().bedrock3dItemFrames() && geyser();
    }

    public void start() {
        stop();
        if (!drops() && !frames()) {
            return;
        }
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntitiesByClasses(Item.class, ItemFrame.class)) {
                track(e);
            }
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::follow, 2L, 2L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (Proxy p : new ArrayList<>(proxies.values())) {
            untrack(p);
        }
        proxies.clear();
        for (World w : Bukkit.getWorlds()) {
            for (ArmorStand a : w.getEntitiesByClass(ArmorStand.class)) {
                if (a.getPersistentDataContainer().has(tagKey)) {
                    a.remove();
                }
            }
        }
    }

    public int count() {
        return proxies.size();
    }

    // ───────── 追蹤 ─────────

    /** 物品上的 3D 外觀 id；沒有時回傳 null。 */
    private String skin3d(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        String id = plugin.items().skinId(item.getItemMeta());
        if (id == null) {
            return null;
        }
        Skin skin = plugin.packs().library().get(id);
        return skin != null && skin.type() == SkinType.THREE_D ? id : null;
    }

    private ItemStack itemOf(Entity e) {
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
        if (cur != null && cur.skinId().equals(skinId) && cur.stand().isValid()) {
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
        double scale = scaleOf(e);
        ArmorStand stand = e.getWorld().spawn(standLocation(e, scale), ArmorStand.class, a -> {
            a.setPersistent(false);
            a.getPersistentDataContainer().set(tagKey, PersistentDataType.BYTE, (byte) 1);
            a.setVisibleByDefault(false);
            a.setInvisible(true);
            a.setMarker(true);
            a.setGravity(false);
            a.setInvulnerable(true);
            a.setSilent(true);
            a.setBasePlate(false);
            AttributeInstance attr = a.getAttribute(Attribute.SCALE);
            if (attr != null) {
                attr.setBaseValue(scale);
            }
            a.setItem(EquipmentSlot.HEAD, shown);
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                try {
                    a.addEquipmentLock(slot, ArmorStand.LockType.REMOVING_OR_CHANGING);
                } catch (IllegalArgumentException ignored) {
                    // 盔甲座沒有的欄位
                }
            }
        });
        Proxy p = new Proxy(e, stand, skinId);
        proxies.put(e.getUniqueId(), p);
        for (Player pl : Bukkit.getOnlinePlayers()) {
            applyVisibility(pl, p);
        }
    }

    private void untrack(Proxy p) {
        proxies.remove(p.target().getUniqueId());
        p.stand().remove();
        if (p.target() instanceof Item && p.target().isValid()) {
            for (Player pl : Bukkit.getOnlinePlayers()) {
                pl.showEntity(plugin, p.target());
            }
        }
    }

    private double scaleOf(Entity e) {
        return e instanceof ItemFrame ? plugin.config().bedrock3dFrameScale() : plugin.config().bedrock3dDropScale();
    }

    /**
     * 盔甲座的位置：模型的底部 = 盔甲座位置往下 scale 格。
     * 掉落物：模型放在掉落物上，慢慢旋轉、上下浮動（和原版掉落物一樣）。
     * 展示框：模型中心在框的正前方，正面朝外。
     */
    private Location standLocation(Entity e, double scale) {
        Location l = e.getLocation();
        if (e instanceof ItemFrame frame) {
            BlockFace face = frame.getFacing();
            double half = scale / 2 + 0.04;
            Location c = l.clone().add(face.getModX() * half, face.getModY() * half, face.getModZ() * half);
            c.add(0, scale / 2, 0);
            c.setYaw(yawFacing(face));
            c.setPitch(0);
            return c;
        }
        double bob = Math.sin((tick + e.getEntityId() * 7) / 10.0) * 0.05 + 0.08;
        Location c = l.clone().add(0, scale + bob, 0);
        c.setYaw((tick * 4 + e.getEntityId() * 37) % 360);
        c.setPitch(0);
        return c;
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

    /** 每 2 tick：跟著掉落物移動、旋轉；目標不見或換了物品就移除或更新。 */
    private void follow() {
        tick += 2;
        for (Proxy p : new ArrayList<>(proxies.values())) {
            Entity t = p.target();
            if (!t.isValid() || !p.stand().isValid()) {
                untrack(p);
                continue;
            }
            if (!p.skinId().equals(skin3d(itemOf(t)))) {
                track(t);
                continue;
            }
            if (t instanceof Item) {
                p.stand().teleport(standLocation(t, scaleOf(t)));
            }
        }
    }

    // ───────── 可見範圍 ─────────

    private static boolean isBedrock(Player p) {
        // Floodgate 的玩家 UUID 前 64 位元是 0
        return p.getUniqueId().getMostSignificantBits() == 0L;
    }

    private void applyVisibility(Player pl, Proxy p) {
        if (isBedrock(pl)) {
            pl.showEntity(plugin, p.stand());
            if (p.target() instanceof Item) {
                pl.hideEntity(plugin, p.target());
            }
        } else {
            pl.hideEntity(plugin, p.stand());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player pl = event.getPlayer();
        for (Proxy p : proxies.values()) {
            applyVisibility(pl, p);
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
