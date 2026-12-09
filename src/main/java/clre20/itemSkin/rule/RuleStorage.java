package clre20.itemSkin.rule;

import java.util.List;
import java.util.function.Consumer;

/** 規則的存放位置。所有方法只在 ItemSkin-Rules 背景執行緒呼叫。 */
interface RuleStorage {

    /** 讀取全部規則（含已刪除、尚未清除的）。格式錯誤的項目略過並透過 warn 回報。 */
    List<Rule> loadAll(Consumer<String> warn) throws Exception;

    /** 新增或覆寫一條規則。 */
    void save(Rule rule) throws Exception;

    /** 永久刪除（清除過期的已刪除規則）。 */
    void purge(String name) throws Exception;

    void close();
}
