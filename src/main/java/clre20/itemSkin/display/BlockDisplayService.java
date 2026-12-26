package clre20.itemSkin.display;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinType;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Rotatable;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 放好的黏液科技方塊也顯示外觀（只用 3D 外觀）。方塊本身不變，黏液科技照常運作；在方塊上疊一個顯示用的實體：
 * <ul>
 *   <li>Java 版：物品顯示實體（item_display），比方塊大一點點，把原本的方塊蓋住。</li>
 *   <li>基岩版：Geyser 不支援物品顯示實體，改用隱形的標記盔甲座「戴著」外觀，基岩版材質包的 head 動畫把模型移到方塊上。</li>
 *   <li>兩種實體互相隱藏：Java 玩家只看得到顯示實體，基岩版玩家只看得到盔甲座。</li>
 *   <li>實體不存檔：區塊載入時依黏液科技的方塊資料建立、卸載時移除，伺服器重開或插件移除後不會留下殘影。</li>
 *   <li>放置、破壞、爆炸時馬上更新；另外定時對一次帳（機器人移動、其他插件改動方塊）。</li>
 * </ul>
 * 只在主執行緒使用。
 */
public final class BlockDisplayService implements Listener {

    private record Shown(ItemDisplay java, ArmorStand bedrock, String skinId, String slimefunId) {
    }

    private final ItemSkin plugin;
    private final NamespacedKey tagKey;
    private final Map<Location, Shown> shown = new HashMap<>();
    /** 世界 → 區塊 → 黏液科技方塊位置（對帳時重建，區塊載入時查這裡）。 */
    private final Map<World, Map<Long, List<Location>>> index = new HashMap<>();
    private BukkitTask task;
    private BukkitTask sweepTask;

    public BlockDisplayService(ItemSkin plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "block_display");
    }

    private boolean enabled() {
        return plugin.config().blockDisplayEnabled() && plugin.rules().ready() && plugin.rules().slimefun().available();
    }

    /** 伺服器啟動完成（黏液科技的方塊資料讀完）後開始；設定變更後重新開始。 */
    public void start() {
        stop();
        if (!plugin.config().blockDisplayEnabled()) {
            return;
        }
        int seconds = Math.max(5, plugin.config().blockDisplayRefreshSeconds());
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::reconcile, 20L, seconds * 20L);
        sweepTask = Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 40L, 20L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (sweepTask != null) {
            sweepTask.cancel();
            sweepTask = null;
        }
        for (Shown s : shown.values()) {
            removeEntities(s);
        }
        shown.clear();
        vanished.clear();
        index.clear();
        // 舊版本或異常關閉留下的實體（理論上不存檔，保險起見）
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntitiesByClasses(ItemDisplay.class, ArmorStand.class)) {
                if (e.getPersistentDataContainer().has(tagKey)) {
                    e.remove();
                }
            }
        }
    }

    public int count() {
        return shown.size();
    }

    // ───────── 對帳 ─────────

    /** 依黏液科技的方塊資料，補上缺的、移除多的、更新換了外觀的。只處理已載入的區塊。 */
    public void reconcile() {
        if (!enabled()) {
            if (!shown.isEmpty()) {
                stop();
                start();
            }
            return;
        }
        Set<Location> seen = new HashSet<>();
        index.clear();
        for (World w : Bukkit.getWorlds()) {
            Map<Long, List<Location>> chunks = new HashMap<>();
            index.put(w, chunks);
            for (Location l : plugin.rules().slimefun().locations(w)) {
                Location key = key(l);
                if (key == null) {
                    continue;
                }
                chunks.computeIfAbsent(Chunk.getChunkKey(key.getBlockX() >> 4, key.getBlockZ() >> 4),
                        k -> new ArrayList<>()).add(key);
                if (!w.isChunkLoaded(key.getBlockX() >> 4, key.getBlockZ() >> 4)) {
                    continue;
                }
                seen.add(key);
                update(key);
            }
        }
        for (Location l : new ArrayList<>(shown.keySet())) {
            if (!seen.contains(l)) {
                remove(l);
            }
        }
    }

    /**
     * 每秒檢查已顯示的位置：方塊不見或換成別的黏液科技方塊（機器人移動、爆炸、工具連鎖挖掘等沒有逐格事件的情況）就馬上移除，
     * 不用等下一次對帳。原本的方塊如果是移到隔壁（機器人一次走一格），在隔壁補上外觀。
     */
    private void sweep() {
        if (!enabled() || (shown.isEmpty() && vanished.isEmpty())) {
            return;
        }
        for (Map.Entry<Location, Shown> e : new ArrayList<>(shown.entrySet())) {
            Location key = e.getKey();
            if (!key.getWorld().isChunkLoaded(key.getBlockX() >> 4, key.getBlockZ() >> 4)) {
                continue;
            }
            String id = e.getValue().slimefunId();
            if (!key.getBlock().isEmpty() && id.equals(plugin.rules().slimefun().idAt(key))) {
                continue;
            }
            remove(key);
            vanished.put(key, new Vanished(id, VANISHED_SECONDS));
        }
        // 黏液科技的方塊資料搬移是排隊處理的（下一輪 ticker 才搬），所以隔壁要連續看幾秒
        for (Map.Entry<Location, Vanished> e : new ArrayList<>(vanished.entrySet())) {
            Location key = e.getKey();
            Vanished v = e.getValue();
            boolean found = false;
            for (BlockFace face : NEIGHBOURS) {
                Location n = key.clone().add(face.getModX(), face.getModY(), face.getModZ());
                if (!shown.containsKey(n) && n.getWorld().isChunkLoaded(n.getBlockX() >> 4, n.getBlockZ() >> 4)
                        && v.slimefunId().equals(plugin.rules().slimefun().idAt(n))) {
                    update(n);
                    found = true;
                }
            }
            if (found || v.secondsLeft() <= 1) {
                vanished.remove(key);
            } else {
                vanished.put(key, new Vanished(v.slimefunId(), v.secondsLeft() - 1));
            }
        }
    }

    /** 剛不見的方塊：之後幾秒內在隔壁找同一個黏液科技方塊。 */
    private record Vanished(String slimefunId, int secondsLeft) {
    }

    private static final int VANISHED_SECONDS = 5;
    private final Map<Location, Vanished> vanished = new HashMap<>();

    private static final BlockFace[] NEIGHBOURS = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN};

    /** 這個位置該顯示什麼就顯示什麼（沒有 3D 外觀時移除）。 */
    private void update(Location key) {
        String skinId = skinAt(key);
        Shown cur = shown.get(key);
        if (skinId == null) {
            if (cur != null) {
                remove(key);
            }
            return;
        }
        if (cur != null && cur.skinId().equals(skinId) && cur.java().isValid()
                && (cur.bedrock() == null || cur.bedrock().isValid())) {
            refreshLight(key, cur);
            return;
        }
        if (cur != null) {
            remove(key);
        }
        spawn(key, skinId);
    }

    private String skinAt(Location key) {
        // 黏液科技刪除方塊資料可能晚一點才做：方塊已經不在就當作沒有
        if (key.getBlock().isEmpty()) {
            return null;
        }
        String id = plugin.rules().slimefun().idAt(key);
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

    private void spawn(Location key, String skinId) {
        Skin skin = plugin.packs().library().get(skinId);
        Block block = key.getBlock();
        Material type = block.getType();
        if (skin == null || type.isAir()) {
            return;
        }
        // 物品材質用黏液科技物品本身的材質：基岩版的自訂物品只對應這個材質（放好的方塊種類可能和物品不同）
        String sfId = plugin.rules().slimefun().idAt(key);
        if (sfId == null) {
            return;
        }
        Material itemType = plugin.rules().slimefun().materialOf(sfId);
        if (itemType == null) {
            itemType = itemMaterial(type);
        }
        ItemStack item = new ItemStack(itemType);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.setItemModel(plugin.items().modelKey(skin, itemType, false));
        item.setItemMeta(meta);
        float angle = frontAngle(block.getBlockData());
        // 頭顱不佔滿一格：地上的頭顱在下半格，壁掛頭顱貼著牆、在中間高度（外觀模型的頭顱是置中的）
        Vector3f shift = new Vector3f();
        if (type == Material.PLAYER_HEAD) {
            shift.set(0, -0.25f, 0);
        } else if (type == Material.PLAYER_WALL_HEAD && block.getBlockData() instanceof Directional d) {
            shift.set((float) -d.getFacing().getModX() * 0.25f, 0, (float) -d.getFacing().getModZ() * 0.25f);
        }

        // 頭顱的外層（帽子層）比頭大一圈（每邊 0.25 像素），有畫外層的頭顱會從模型裡透出來：頭顱用 1.07 倍蓋過外層
        boolean head = type == Material.PLAYER_HEAD || type == Material.PLAYER_WALL_HEAD;
        float scale = head ? 1.07f : 1.01f;
        if (!head) {
            // 放大是以方塊中心為準：比半格矮的模型（太陽能板、全息投影機）放大後頂面反而往下，會被原本的方塊蓋住。
            // 改成以方塊底部為準放大（底部往下 0.002 格），每個面都會比原本的方塊稍微大一點
            shift.add(0, (scale - 1) * 0.5f - 0.002f, 0);
        }
        Location center = key.clone().add(0.5, 0.5, 0.5);
        ItemDisplay java = key.getWorld().spawn(center, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.getPersistentDataContainer().set(tagKey, PersistentDataType.BYTE, (byte) 1);
            d.setItemStack(item);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(shift),
                    new AxisAngle4f((float) Math.toRadians(angle), 0, 1, 0),
                    new Vector3f(scale, scale, scale), new AxisAngle4f()));
            d.setViewRange(plugin.config().blockDisplayViewRange());
        });
        ArmorStand bedrock = null;
        if (plugin.config().blockDisplayBedrock()) {
            // 站在方塊上面一格：實體的亮度取自所在的方塊，站在方塊裡會全黑
            // 基岩版的 head 動畫把模型底部放在方塊底部；壁掛頭顱再往上、往牆邊移
            Location above = key.clone().add(0.5 + shift.x, 1.0 + (type == Material.PLAYER_WALL_HEAD ? 0.25 : 0), 0.5 + shift.z);
            above.setYaw(bedrockYaw(angle));
            bedrock = key.getWorld().spawn(above, ArmorStand.class, a -> {
                a.setPersistent(false);
                a.getPersistentDataContainer().set(tagKey, PersistentDataType.BYTE, (byte) 1);
                a.setVisibleByDefault(false);
                a.setInvisible(true);
                a.setMarker(true);
                a.setGravity(false);
                a.setInvulnerable(true);
                a.setSilent(true);
                a.setBasePlate(false);
                a.setItem(EquipmentSlot.HEAD, item);
                for (EquipmentSlot slot : EquipmentSlot.values()) {
                    try {
                        a.addEquipmentLock(slot, ArmorStand.LockType.REMOVING_OR_CHANGING);
                    } catch (IllegalArgumentException ignored) {
                        // 盔甲座沒有的欄位
                    }
                }
            });
        }
        Shown s = new Shown(java, bedrock, skinId, sfId);
        shown.put(key, s);
        refreshLight(key, s);
        for (Player p : Bukkit.getOnlinePlayers()) {
            applyVisibility(p, s);
        }
    }

    /** 方塊本身不透光，顯示實體在方塊裡會全黑：亮度改用上方那格的光。 */
    private void refreshLight(Location key, Shown s) {
        Block up = key.getBlock().getRelative(BlockFace.UP);
        s.java().setBrightness(new Display.Brightness(up.getLightFromBlocks(), up.getLightFromSky()));
    }

    private void remove(Location key) {
        Shown s = shown.remove(key);
        if (s != null) {
            removeEntities(s);
        }
    }

    private static void removeEntities(Shown s) {
        if (s.java() != null) {
            s.java().remove();
        }
        if (s.bedrock() != null) {
            s.bedrock().remove();
        }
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

    // ───────── 可見範圍 ─────────

    private boolean isBedrock(Player p) {
        UUID id = p.getUniqueId();
        // Floodgate 的玩家 UUID 前 64 位元是 0
        return id.getMostSignificantBits() == 0L;
    }

    private void applyVisibility(Player p, Shown s) {
        if (isBedrock(p)) {
            p.hideEntity(plugin, s.java());
            if (s.bedrock() != null) {
                p.showEntity(plugin, s.bedrock());
            }
        } else if (s.bedrock() != null) {
            p.hideEntity(plugin, s.bedrock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        for (Shown s : shown.values()) {
            applyVisibility(p, s);
        }
    }

    // ───────── 方塊事件 ─────────

    private static Location key(Location l) {
        return l == null || l.getWorld() == null ? null
                : new Location(l.getWorld(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    /** 幾 tick 後再檢查（黏液科技在同一個事件裡才寫入或刪除方塊資料）。 */
    private void later(List<Location> locs) {
        if (!enabled() || locs.isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Location l : locs) {
                Location k = key(l);
                if (k != null && k.getWorld().isChunkLoaded(k.getBlockX() >> 4, k.getBlockZ() >> 4)) {
                    update(k);
                }
            }
        }, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        later(List.of(event.getBlock().getLocation()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        // 先移除，避免方塊挖掉後外觀還留著；如果其實沒被挖掉，稍後的檢查會再補上
        remove(key(event.getBlock().getLocation()));
        later(List.of(event.getBlock().getLocation()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().forEach(b -> remove(key(b.getLocation())));
        later(event.blockList().stream().map(Block::getLocation).toList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().forEach(b -> remove(key(b.getLocation())));
        later(event.blockList().stream().map(Block::getLocation).toList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!enabled()) {
            return;
        }
        Chunk c = event.getChunk();
        World w = c.getWorld();
        int cx = c.getX();
        int cz = c.getZ();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!w.isChunkLoaded(cx, cz)) {
                return;
            }
            Map<Long, List<Location>> chunks = index.get(w);
            List<Location> locs = chunks == null ? null : chunks.get(Chunk.getChunkKey(cx, cz));
            if (locs != null) {
                for (Location l : locs) {
                    update(l);
                }
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        Chunk c = event.getChunk();
        World w = c.getWorld();
        for (Location l : new ArrayList<>(shown.keySet())) {
            if (l.getWorld() == w && l.getBlockX() >> 4 == c.getX() && l.getBlockZ() >> 4 == c.getZ()) {
                remove(l);
            }
        }
    }
}
