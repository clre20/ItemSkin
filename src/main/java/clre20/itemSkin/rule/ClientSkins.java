package clre20.itemSkin.rule;

import clre20.itemSkin.ItemSkin;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.PatchableComponentMap;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.recipe.data.MerchantOffer;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMerchantOffers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCursorItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Material;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * 規則外觀只存在封包裡：伺服器送給玩家的物品（背包、容器、游標、交易結果、裝備、掉落物與展示框的實體資料）
 * 換成套好外觀的複本，伺服器上的物品維持原樣，所以機器做出來的物品、物流、蓬鬆桶、儲存單元、原版疊放都和沒裝 ItemSkin 時一樣。
 * <ul>
 *   <li>複本帶 itemskin:view 標記；創造模式的玩家把複本送回來時還原成原本的物品。</li>
 *   <li>先用材質過濾（規則沒有涵蓋的材質不轉換），只有真的換了外觀的物品才重新編碼封包。</li>
 *   <li>在封包執行緒執行：只讀不可變的規則快照與外觀清單。</li>
 * </ul>
 * 只有 PacketEvents 啟用時才會載入這個類別。
 */
public final class ClientSkins {

    private final ItemSkin plugin;
    private final Map<ItemType, Material> materials = new ConcurrentHashMap<>();
    private PacketListenerCommon listener;
    private final AtomicLong converted = new AtomicLong();
    private final AtomicLong nanos = new AtomicLong();
    private volatile boolean warned;

    public ClientSkins(ItemSkin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        if (listener != null) {
            return;
        }
        listener = PacketEvents.getAPI().getEventManager().registerListener(new Listener());
        plugin.rules().setClientSide(true);
        plugin.rules().refreshViews();
    }

    public void unregister() {
        plugin.rules().setClientSide(false);
        if (listener != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(listener);
            } catch (RuntimeException ignored) {
                // PacketEvents 已經先停用
            }
            listener = null;
        }
    }

    /** 實際轉換（沒有快取）的物品數與平均花費（微秒），給 /itemskin display 用。 */
    public long convertedCount() {
        return converted.get();
    }

    public double averageMicros() {
        long n = converted.get();
        return n == 0 ? 0 : nanos.get() / 1000.0 / n;
    }

    private Material material(ItemType type) {
        Material m = materials.get(type);
        if (m == null) {
            m = SpigotConversionUtil.toBukkitItemMaterial(type);
            if (m == null) {
                m = Material.AIR;
            }
            materials.put(type, m);
        }
        return m;
    }

    /** 快取的 key：物品種類＋元件（不含數量）。 */
    private record Key(ItemType type, PatchableComponentMap components) {
    }

    /** 快取的「不用換」。 */
    private static final ItemStack UNCHANGED = ItemStack.EMPTY;
    private static final int CACHE_LIMIT = 8192;
    /** 同樣的物品（種類＋元件）只轉換一次；規則或外觀改變時清空。 */
    private final Map<Key, ItemStack> cache = new ConcurrentHashMap<>();
    private final AtomicLong hits = new AtomicLong();

    /** 規則或外觀改變：清空快取。 */
    public void invalidate() {
        cache.clear();
    }

    public long cacheHits() {
        return hits.get();
    }

    /** 換成給用戶端看的複本；不用換時回傳 null。 */
    private ItemStack view(ItemStack item) {
        if (item == null || item.isEmpty() || !plugin.rules().watches(material(item.getType()))) {
            return null;
        }
        PatchableComponentMap comps = item.getComponents();
        Key key = comps == null ? null : new Key(item.getType(), comps);
        if (key != null) {
            ItemStack hit = cache.get(key);
            if (hit != null) {
                hits.incrementAndGet();
                if (hit == UNCHANGED) {
                    return null;
                }
                ItemStack out = hit.copy();
                out.setAmount(item.getAmount());
                return out;
            }
        }
        long t = System.nanoTime();
        try {
            org.bukkit.inventory.ItemStack shown = plugin.rules().render(SpigotConversionUtil.toBukkitItemStack(item));
            ItemStack out = shown == null ? null : SpigotConversionUtil.fromBukkitItemStack(shown);
            converted.incrementAndGet();
            nanos.addAndGet(System.nanoTime() - t);
            if (key != null) {
                if (cache.size() >= CACHE_LIMIT) {
                    cache.clear();
                }
                cache.put(new Key(item.getType(), comps.copy()), out == null ? UNCHANGED : out.copy());
            }
            return out;
        } catch (RuntimeException | LinkageError e) {
            if (!warned) {
                warned = true;
                plugin.getLogger().log(Level.WARNING, "client-side skin failed: " + e, e);
            }
            return null;
        }
    }

    private final class Listener extends PacketListenerAbstract {

        Listener() {
            // 晚一點處理：其他插件（例如翻譯）改完名稱說明後再換外觀
            super(PacketListenerPriority.HIGH);
        }

        @Override
        public void onPacketSend(PacketSendEvent event) {
            PacketTypeCommon type = event.getPacketType();
            boolean changed = false;
            if (type == PacketType.Play.Server.SET_SLOT) {
                WrapperPlayServerSetSlot w = new WrapperPlayServerSetSlot(event);
                ItemStack v = view(w.getItem());
                if (v != null) {
                    w.setItem(v);
                    changed = true;
                }
            } else if (type == PacketType.Play.Server.WINDOW_ITEMS) {
                WrapperPlayServerWindowItems w = new WrapperPlayServerWindowItems(event);
                List<ItemStack> items = w.getItems();
                for (int i = 0; i < items.size(); i++) {
                    ItemStack v = view(items.get(i));
                    if (v != null) {
                        items.set(i, v);
                        changed = true;
                    }
                }
                Optional<ItemStack> carried = w.getCarriedItem();
                if (carried.isPresent()) {
                    ItemStack v = view(carried.get());
                    if (v != null) {
                        w.setCarriedItem(v);
                        changed = true;
                    }
                }
                if (changed) {
                    w.setItems(items);
                }
            } else if (type == PacketType.Play.Server.SET_CURSOR_ITEM) {
                WrapperPlayServerSetCursorItem w = new WrapperPlayServerSetCursorItem(event);
                ItemStack v = view(w.getStack());
                if (v != null) {
                    w.setStack(v);
                    changed = true;
                }
            } else if (type == PacketType.Play.Server.SET_PLAYER_INVENTORY) {
                WrapperPlayServerSetPlayerInventory w = new WrapperPlayServerSetPlayerInventory(event);
                ItemStack v = view(w.getStack());
                if (v != null) {
                    w.setStack(v);
                    changed = true;
                }
            } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
                WrapperPlayServerEntityEquipment w = new WrapperPlayServerEntityEquipment(event);
                for (Equipment e : w.getEquipment()) {
                    ItemStack v = view(e.getItem());
                    if (v != null) {
                        e.setItem(v);
                        changed = true;
                    }
                }
            } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                WrapperPlayServerEntityMetadata w = new WrapperPlayServerEntityMetadata(event);
                for (EntityData<?> d : w.getEntityMetadata()) {
                    if (d.getValue() instanceof ItemStack is) {
                        ItemStack v = view(is);
                        if (v != null) {
                            @SuppressWarnings("unchecked")
                            EntityData<Object> od = (EntityData<Object>) d;
                            od.setValue(v);
                            changed = true;
                        }
                    }
                }
            } else if (type == PacketType.Play.Server.MERCHANT_OFFERS) {
                // 交易的成品換外觀；付款物品是比對條件，不是物品，維持原樣
                WrapperPlayServerMerchantOffers w = new WrapperPlayServerMerchantOffers(event);
                for (MerchantOffer o : w.getMerchantOffers()) {
                    ItemStack v = view(o.getOutputItem());
                    if (v != null) {
                        o.setOutputItem(v);
                        changed = true;
                    }
                }
            }
            if (changed) {
                event.markForReEncode(true);
            }
        }

        @Override
        public void onPacketReceive(PacketReceiveEvent event) {
            if (event.getPacketType() != PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
                return;
            }
            WrapperPlayClientCreativeInventoryAction w = new WrapperPlayClientCreativeInventoryAction(event);
            ItemStack item = w.getItemStack();
            if (item == null || item.isEmpty() || !plugin.rules().watches(material(item.getType()))) {
                return;
            }
            try {
                org.bukkit.inventory.ItemStack b = SpigotConversionUtil.toBukkitItemStack(item);
                if (plugin.items().unview(b)) {
                    w.setItemStack(SpigotConversionUtil.fromBukkitItemStack(b));
                    event.markForReEncode(true);
                }
            } catch (RuntimeException | LinkageError e) {
                if (!warned) {
                    warned = true;
                    plugin.getLogger().log(Level.WARNING, "client-side skin restore failed: " + e, e);
                }
            }
        }
    }
}
