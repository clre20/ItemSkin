package clre20.itemSkin.display;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 只存在封包裡的顯示用實體（伺服器世界裡沒有這些實體）。透過 PacketEvents 送出。
 * <p>
 * 實體編號向伺服器的實體編號計數器取號，不會和真的實體重複。只有在 PacketEvents 已啟用時才可以用這個類別
 * （呼叫前先看 {@link #available()}，否則載入類別時會找不到 PacketEvents）。
 * <p>
 * 實體資料欄位編號（26.x）：Entity 0 旗標、4 靜音、5 無重力；Display 11 位移、12 縮放、13 左旋轉、16 亮度、17 顯示距離；
 * ItemDisplay 23 物品、24 顯示方式；ArmorStand 15 盔甲座旗標。
 */
final class VirtualPackets {

    private VirtualPackets() {
    }

    /** PacketEvents 有裝而且已啟用。 */
    static boolean available() {
        return Bukkit.getPluginManager().isPluginEnabled("packetevents");
    }

    /** 向伺服器取一個不會重複的實體編號。 */
    static int nextId(World world) {
        return Bukkit.getUnsafe().nextEntityId(world);
    }

    private static void send(Player p, PacketWrapper<?> packet) {
        PacketEvents.getAPI().getPlayerManager().sendPacketSilently(p, packet);
    }

    /** Bukkit 物品轉成封包用的物品（結果可重複使用；型別用 Object，呼叫端不必載入 PacketEvents 的類別）。 */
    static Object convert(ItemStack stack) {
        return SpigotConversionUtil.fromBukkitItemStack(stack);
    }

    private static com.github.retrooper.packetevents.protocol.item.ItemStack item(Object stack) {
        return stack instanceof ItemStack b ? SpigotConversionUtil.fromBukkitItemStack(b)
                : (com.github.retrooper.packetevents.protocol.item.ItemStack) stack;
    }

    /** 亮度（方塊光、天空光 0～15）換成實體資料用的格式；-1 = 不覆寫。 */
    static int packLight(int block, int sky) {
        return block << 4 | sky << 20;
    }

    /**
     * 物品顯示實體（Java 版）。
     *
     * @param angleDeg 繞 Y 軸的旋轉（度，逆時針為正）
     * @param light    {@link #packLight} 的結果，-1 = 不覆寫
     */
    static void spawnItemDisplay(Player p, int id, UUID uuid, double x, double y, double z, Object stack,
                                 float tx, float ty, float tz, float angleDeg, float scale, int light, float viewRange) {
        send(p, new WrapperPlayServerSpawnEntity(id, Optional.of(uuid), EntityTypes.ITEM_DISPLAY,
                new Vector3d(x, y, z), 0f, 0f, 0f, 0, Optional.empty()));
        double half = Math.toRadians(angleDeg) / 2;
        List<EntityData<?>> data = new ArrayList<>(7);
        data.add(new EntityData<>(11, EntityDataTypes.VECTOR3F, new Vector3f(tx, ty, tz)));
        data.add(new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)));
        data.add(new EntityData<>(13, EntityDataTypes.QUATERNION,
                new Quaternion4f(0f, (float) Math.sin(half), 0f, (float) Math.cos(half))));
        if (light >= 0) {
            data.add(new EntityData<>(16, EntityDataTypes.INT, light));
        }
        data.add(new EntityData<>(17, EntityDataTypes.FLOAT, viewRange));
        data.add(new EntityData<>(23, EntityDataTypes.ITEMSTACK, item(stack)));
        data.add(new EntityData<>(24, EntityDataTypes.BYTE, (byte) 0));
        send(p, new WrapperPlayServerEntityMetadata(id, data));
    }

    /** 改物品顯示實體的亮度。 */
    static void brightness(Player p, int id, int light) {
        send(p, new WrapperPlayServerEntityMetadata(id, List.of(new EntityData<>(16, EntityDataTypes.INT, light))));
    }

    /**
     * 隱形的標記盔甲座「戴著」外觀（基岩版：Geyser 把它轉成基岩版的實體，材質包的 head 動畫畫出模型）。
     *
     * @param scale 1 = 不改大小
     */
    static void spawnHeadStand(Player p, int id, UUID uuid, double x, double y, double z, float yaw, Object head,
                               double scale) {
        send(p, new WrapperPlayServerSpawnEntity(id, Optional.of(uuid), EntityTypes.ARMOR_STAND,
                new Vector3d(x, y, z), 0f, yaw, yaw, 0, Optional.empty()));
        send(p, new WrapperPlayServerEntityMetadata(id, List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),      // 隱形
                new EntityData<>(4, EntityDataTypes.BOOLEAN, true),          // 靜音
                new EntityData<>(5, EntityDataTypes.BOOLEAN, true),          // 無重力
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) (16 | 8))  // 標記、沒有底座
        )));
        if (scale != 1.0) {
            send(p, new WrapperPlayServerUpdateAttributes(id, List.of(
                    new WrapperPlayServerUpdateAttributes.Property(Attributes.SCALE, scale, List.of()))));
        }
        send(p, new WrapperPlayServerEntityEquipment(id, List.of(new Equipment(EquipmentSlot.HELMET, item(head)))));
    }

    /** 移動盔甲座（用戶端會補間）。 */
    static void move(Player p, int id, double x, double y, double z, float yaw) {
        send(p, new WrapperPlayServerEntityTeleport(id, new Vector3d(x, y, z), yaw, 0f, false));
    }

    static void destroy(Player p, int... ids) {
        if (ids.length > 0) {
            send(p, new WrapperPlayServerDestroyEntities(ids));
        }
    }
}
