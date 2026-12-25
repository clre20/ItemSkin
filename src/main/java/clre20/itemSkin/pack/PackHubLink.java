package clre20.itemSkin.pack;

import org.bukkit.entity.Player;

import java.util.UUID;

/** 交給 MCPackHub 合併發送。用介面隔開，沒裝 MCPackHub 時不會載入它的類別。 */
interface PackHubLink {

    /** 開機時告訴 MCPackHub 要等這個插件的材質包。 */
    void expect();

    /** 提交材質包；沒有基岩版時 bedrock 給 null。 */
    void submit(byte[] java, byte[] bedrock);

    /** 移除提交的材質包。 */
    void withdraw();

    /** 請 MCPackHub 重新送合併包給這位玩家。 */
    void resend(Player player);

    /** 合併包在玩家端的材質包 ID。 */
    UUID packId();

    /** 最後提交的內容是否已經在目前的合併包裡。 */
    boolean upToDate();
}
