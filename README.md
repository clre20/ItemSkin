# ItemSkin

ItemSkin 是 Paper 26.1 以上的物品外觀插件。把物品放進箱子介面、挑一個 2D 或 3D 外觀、按下儲存，物品就會換成自訂外觀；材質包由插件自動產生並發送給玩家（可交給 [MCPackHub](https://github.com/clre20/MCPackHub) 合併、經 [HttpHub](https://github.com/clre20/HttpHub) 或插件自己提供下載），不需要自己架網站或上傳材質包。

## 功能特性

- **箱子介面操作**：
  * `/itemskin` 開啟編輯介面，左鍵把物品放進中間的空格
  * 外觀清單可分頁、篩選全部 / 2D / 3D，圖示直接顯示外觀預覽
  * 全部左鍵操作；關閉介面、離線、關服時物品自動歸還
- **2D 與 3D 外觀**：
  * 2D：一張 PNG，支援動畫貼圖（`.png.mcmeta`）
  * 3D：Blockbench 匯出的 Java 物品模型，貼圖路徑自動對應
  * 2D 外觀套在劍、斧、鎬等工具上時自動改用手持工具的拿法
- **隱藏標籤（可選）**：
  * 儲存時可選擇是否加上看不到的 ItemSkin 標籤
  * 不影響 [Item-lock](https://modrinth.com/plugin/item-lock-clre20) 的物品比對（需 Item-lock 2.4.1 以上）
- **規則自動套用（已發出的物品一起換）**：
  * 手拿物品輸入 `/itemskin rule add <名稱> <外觀>`，這個物品就成為範本
  * 外觀只存在封包裡（`rules.client-side`，需要 PacketEvents）：玩家看到的背包、容器、游標、交易成品、別人手上與身上的裝備、掉落物、展示框都換成規則外觀，伺服器上的物品維持原樣
    - 所以機器做出來的物品、黏液科技物流、FluffyMachines 蓬鬆桶、InfinityExpansion 儲存單元、箱子裡的疊放都和沒裝 ItemSkin 時一樣，不會出現「有外觀和沒外觀不算同一種物品」
    - 創造模式拿取、放下物品時，用戶端送回來的複本會還原成原本的物品
    - 舊版寫進物品的規則外觀會被清掉：玩家背包與終界箱（登入、撿起、切換手持、關閉介面）、打開的容器、掉落物、展示框、黏液科技機器的格子（伺服器啟動完成時一次掃完）、原版容器（區塊載入時分批）；手動套的外觀不受影響
    - 沒有 PacketEvents 或 `client-side: false` 時照舊把外觀寫進物品：和範本相同的物品（不比耐久、修復成本、數量）在玩家登入、打開容器、撿起、切換手持、關閉介面時換上外觀，黏液科技的機器介面開著時每秒更新
  * 支援 [CustomDisc](https://github.com/clre20/CustomDisc)：唱片與號角在 CustomDisc 裡選的外觀（`cd.` 開頭的外觀）由 ItemSkin 套用，Java 版與基岩版都看得到；基岩版的 `cd.` 外觀只對應唱片與山羊角，換了外觀的號角在基岩版也會顯示山羊角的冷卻
  * 放好的黏液科技方塊也顯示 3D 外觀（`block-display.enabled`）：Java 版看到物品顯示實體、基岩版看到隱形盔甲座，方塊本身不變
    - 外觀只存在封包裡（需要 PacketEvents）：伺服器世界裡不產生實體，每位玩家只收到自己那一版、附近 48 格內最近的 500 個（可調），5,000 個方塊的空島 MSPT 幾乎不變
    - 會自己變色的方塊（彩虹羊毛、玻璃、陶土等，含節日版）不蓋外觀，保留變色；六面都被不透明方塊包住的不顯示
    - 放置、破壞、爆炸後馬上更新；機器人移動後 3 秒內跟過去（分批檢查，每 tick 有時間上限）
  * 基岩版的掉落物、展示框也顯示 3D 模型（`bedrock-3d`）：基岩版本身只會畫平面圖示，改給附近的基岩版玩家看隱形盔甲座戴著的模型（一樣只存在封包裡）；Java 版不受影響
  * 頭顱類物品（`player_head` 等可堆疊又可戴的物品）在基岩版拿在手上也是 3D：Geyser 對應檔會拿掉 `equippable`（基岩版不支援可堆疊的可穿戴物品，否則只畫平面圖示）
  * 盔甲穿戴外觀：在 `skins/armor/` 放一張和外觀同名的盔甲貼圖（格式同原版盔甲貼圖，64×32 或等比例放大），套上這個外觀的盔甲穿在身上就顯示這張貼圖，Java 版與基岩版都看得到；拿掉外觀就恢復原版
  * 鞘翅穿戴外觀：在 `skins/wings/` 放一張和外觀同名的鞘翅貼圖（格式同原版鞘翅貼圖，64×32），套上這個外觀的鞘翅穿在身上就顯示這對翅膀（只有 Java 版；基岩版的 Geyser 會把能滑翔的物品強制換成原版鞘翅，物品圖示仍是自訂的）
  * 基岩版第一人稱拿 3D 外觀的大小與角度和 Java 版一致
  * 也能用 MythicMobs 物品 ID 比對（`mythic` 模式），或黏液科技物品 ID 比對（`slimefun` 模式）
  * 黏液科技自動規則：外觀檔名用 `sf.<物品ID>`（例如 `skins/2d/sf.copper_dust.png`），就自動套到那個黏液科技物品，幾百個物品不用一條條建規則
  * 規則優先：符合規則的物品一律使用規則的外觀；改規則的外觀，已套用的物品跟著換；刪除規則，規則套上的外觀會被移除
  * 規則可用 yaml（資料夾分類）、SQLite 或 MySQL 存放
- **材質包自動發送**：
  * 啟動與重新載入時在背景產生材質包
  * 發送方式依序選第一個可用的：MCPackHub（和其他插件合併成一份）→ HttpHub → 內建 HTTP 伺服器
  * 玩家登入自動接收；外觀有變動時自動重新發送給線上玩家
  * 是否強制接受預設照 server.properties 的 `require-resource-pack`
  * 內容沒變時雜湊不變，玩家不會重複下載
- **套用狀態查詢**：
  * 介面內的「材質包狀態」顯示你是否已載入最新材質包，以及放入物品的外觀是否在材質包中
  * 手持物品輸入 `/itemskin check` 查詢外觀、標籤與材質包狀態
  * 看不到外觀時 `/itemskin pack` 重新接收
- **安全與效能**：
  * 讀檔、產生材質包都在背景單一執行緒進行，只在啟動與重新載入時讀取磁碟
  * 檔名、檔案大小、圖片尺寸、外觀數量、材質包大小都有上限
  * 預設不覆蓋其他插件設定的物品外觀，可設定禁止套用的物品
- **基岩版（Geyser）**：
  * 自動產生基岩版材質包（交給 MCPackHub 合併）與 Geyser 自訂物品對應檔 `custom_mappings/itemskin.json`
  * 2D 外觀用同一張圖當圖示；3D 外觀背包顯示 `icon.png`，手持時把 Java 模型轉成基岩版 3D 模型
  * Geyser 只在啟動時讀對應檔：新增或修改外觀後，基岩版要下次重開伺服器才會更新
- **設定與訊息**：
  * 所有文字都在 `messages.yml`，支援 & 顏色碼與 `&#RRGGBB`
  * `config.yml`、`messages.yml` 啟動與重載時自動補齊缺少的項目

## 需求

- Paper 26.1 以上（Java 25）
- 選用：[MCPackHub](https://github.com/clre20/MCPackHub) 或 [HttpHub](https://github.com/clre20/HttpHub)（沒有時插件自己開 HTTP 伺服器，預設端口 52013）
- 選用：MythicMobs（使用 `mythic` 比對模式時）、Slimefun（使用 `slimefun` 比對模式或自動規則時）
- 選用：[PacketEvents](https://modrinth.com/plugin/packetevents)（放好的黏液科技方塊外觀、基岩版掉落物／展示框 3D 模型需要）
- 玩家用戶端 1.21.4 以上才看得到外觀；透過 ViaVersion 連線的舊版用戶端會看到原版物品
- 基岩版：支援 custom item API v2 的 Geyser（已用 2.12 的格式撰寫），config 要開 `enable-custom-content: true`

## 指令與權限

主指令為 `/itemskin`，別名 `/items`。

| 指令 | 說明 | 執行者 | 權限節點 | 預設 |
| :--- | :--- | :--- | :--- | :--- |
| `/itemskin` | 玩家開啟編輯介面，後台顯示說明 | 遊戲內／後台 | `itemskin.use` | OP |
| `/itemskin help` | 列出有權限的指令 | 遊戲內／後台 | `itemskin.help` | 所有人 |
| `/itemskin open` | 開啟外觀編輯介面 | 玩家 | `itemskin.use` | OP |
| `/itemskin check` | 查詢手上物品的外觀與材質包狀態 | 玩家 | `itemskin.check` | 所有人 |
| `/itemskin pack` | 重新接收材質包（冷卻 5 秒） | 玩家 | `itemskin.pack` | 所有人 |
| `/itemskin rule add <[分類/]名稱> <外觀> [template\|mythic\|slimefun\|slimefun:<ID>]` | 以手上的物品建立或覆寫規則；`slimefun:<ID>` 不用拿物品（後台也能用） | 玩家／後台 | `itemskin.rule` | OP |
| `/itemskin rule skin <名稱> <外觀>` | 只改規則的外觀 | 遊戲內／後台 | `itemskin.rule` | OP |
| `/itemskin rule remove <名稱>` | 刪除規則（規則套上的外觀會被移除） | 遊戲內／後台 | `itemskin.rule` | OP |
| `/itemskin rule list [頁]` | 列出規則 | 遊戲內／後台 | `itemskin.rule` | OP |
| `/itemskin rule scan` | 立即更新所有線上玩家的背包與終界箱 | 遊戲內／後台 | `itemskin.rule` | OP |
| `/itemskin rule sfexport` | 把所有黏液科技物品（ID、附加插件、材質、能不能放置、目前的外觀）匯出到 `slimefun-items.csv`，用來檢查哪些物品還沒有外觀 | 遊戲內／後台 | `itemskin.rule` | OP |
| `/itemskin reload` | 重新載入設定、訊息、外觀與規則，重建材質包 | 遊戲內／後台 | `itemskin.reload` | OP |
| `/itemskin version` | 檢查 GitHub 新版本 | 遊戲內／後台 | `itemskin.version` | OP |
| `/itemskin display [reset]` | 方塊外觀顯示的數量、每 tick 花費、重算可見範圍的花費；`reset` 重設最高值 | 遊戲內／後台 | `itemskin.display` | OP |

> - `itemskin.*` 包含以上全部權限
> - `apply.per-skin-permission` 開啟時，每個外觀需要 `itemskin.skin.<2d|3d>.<名稱>`（或 `itemskin.skin.*`）
> - 有 `itemskin.version` 的玩家登入 3 秒後，若有新版本會收到提醒

## 使用範例

### 1. 新增 2D 外觀
1. 把 `dragon_sword.png` 放到 `plugins/ItemSkin/skins/2d/`
2. 輸入：
```bash
/itemskin reload
```
3. 線上玩家會自動收到新的材質包。

### 2. 新增 3D 外觀
1. 在 Blockbench 以「Java 物品模型」匯出，得到 `.json` 與貼圖 `.png`
2. 建立資料夾 `plugins/ItemSkin/skins/3d/magic_staff/`，把 `.json` 與 `.png` 放進去（`.json` 建議命名為 `model.json`）
3. 輸入 `/itemskin reload`

### 基岩版注意事項
- 3D 外觀資料夾可以放一張 `icon.png` 當基岩版背包圖示；沒有時用模型的 particle 貼圖或第一張貼圖。
- 只能轉 `elements` 組成的模型；只寫 `parent`（引用原版模型）或用到資料夾外貼圖（例如原版貼圖）的模型，基岩版手持時只顯示圖示。
- Geyser 的對應以原版物品為單位：`bedrock.base-items` 列出的物品、規則的範本物品、套用過外觀的物品（記在 `bedrock-items.yml`）都會對應。
- 弓、弩、盾牌、三叉戟、釣竿這類有特殊動作的物品，基岩版的自訂物品可能失去原本的動作，預設不對應。

### 3. 替物品換外觀
1. 輸入 `/itemskin` 開啟介面
2. 左鍵把物品放進中間空格，選擇是否加上隱藏標籤
3. 點「選擇外觀」挑一個外觀，再點「儲存」
4. 關閉介面，物品會回到背包

### 4. 讓已發出去的物品一起換外觀
1. 手拿一個原本的物品（例如之前發出去的活動武器）
2. 輸入：
```bash
/itemskin rule add event/dragon_blade 2d/dragon_sword
```
3. 線上玩家身上相同的物品立即換上外觀；其他玩家登入、打開箱子時跟著換
4. 之後想換外觀：`/itemskin rule skin dragon_blade 3d/new_blade`

> 由規則管理的物品不能在編輯介面裡修改外觀，請改規則。

### 5. 黏液科技物品換外觀
- 單一物品：`/itemskin rule add sf/copper_dust 2d/my_dust slimefun:COPPER_DUST`（或手拿黏液科技物品用 `slimefun`）
- 大量物品：`config.yml` 設 `slimefun.auto-rules: true`，把外觀命名成 `sf.<物品ID小寫>`，例如 `skins/2d/sf.copper_dust.png`、`skins/3d/sf.electric_motor/`，`/itemskin reload` 後自動套用；同一個 ID 同時有 2D 與 3D 時用 3D
  * 同一個物品有手動規則時以手動規則為準；伺服器啟動完成後會再檢查一次，附加插件較晚註冊的物品也會對到
  * 比對看物品的黏液科技 ID（PDC `slimefun:slimefun_item`），黏液科技自己判斷物品、配方也是看這個 ID，所以換了外觀照樣能合成、放進機器
  * 基岩版：`sf.` 開頭的外觀只對應那個黏液科技物品實際的原版物品，不和 `bedrock.base-items` 交叉組合，幾百個外觀也不會讓對應爆量
  * 外觀數量上限是 `skins.max-skins`（預設 500），黏液科技物品很多時記得調高

## 設定檔

`config.yml` 主要項目：

| 項目 | 說明 |
| :--- | :--- |
| `skins.*` | 貼圖與模型大小、尺寸、數量上限，工具是否用手持拿法 |
| `pack.max-size-mb` | 材質包大小上限 |
| `pack.min-format`、`pack.max-format` | 材質包支援的格式範圍 |
| `pack.send-on-join`、`pack.join-delay-ticks` | 登入時自動發送與延遲 |
| `pack.required` | 是否強制接受材質包；`auto` 照 server.properties |
| `pack.resend-on-update` | 外觀變動後自動重新發送 |
| `pack.use-mcpackhub`、`pack.use-httphub` | 有裝 MCPackHub／HttpHub 時是否交給它們 |
| `pack.self-host.*` | 內建 HTTP 伺服器的位址、端口與公開網址 |
| `apply.per-skin-permission` | 每個外觀是否需要個別權限 |
| `apply.allow-override-other-models` | 是否允許覆蓋其他插件設定的外觀 |
| `apply.blocked-materials` | 不能套用外觀的物品 |
| `apply.tag-default` | 隱藏標籤預設是否開啟 |
| `rules.enabled`、`rules.apply-on.*` | 規則開關與觸發時機（登入、開容器、撿起、切換手持、關閉介面、掉落物、區塊載入、指定插件的介面與更新間隔） |
| `rules.max-rules`、`rules.max-template-kb` | 規則數量與範本大小上限 |
| `rules.removed-keep-days` | 刪除的規則保留幾天（期間內移除規則套上的外觀） |
| `rules.storage.*` | 規則存放方式：yaml、sqlite、mysql |
| `bedrock.enabled`、`bedrock.generate-3d` | 基岩版開關；3D 外觀是否轉成基岩版 3D 模型 |
| `bedrock.geyser-folder`、`bedrock.mappings-file` | Geyser 資料夾（auto 自動找）與對應檔檔名 |
| `bedrock.geyser-pack-without-mcpackhub` | 沒有 MCPackHub 時把基岩版材質包寫進 Geyser 的 packs |
| `bedrock.base-items`、`bedrock.auto-collect-items` | 要對應的原版物品；自動記錄套用過外觀的物品 |
| `bedrock.max-definitions` | 對應數量上限（外觀數 × 物品數） |
| `slimefun.auto-rules`、`slimefun.skin-prefix` | 黏液科技自動規則開關（預設關閉）與外觀檔名前綴（預設 `sf.`） |
| `block-display.enabled`、`block-display.bedrock` | 放好的黏液科技方塊顯示外觀；基岩版也顯示 |
| `block-display.view-distance`、`block-display.max-per-player` | 只送給幾格內的玩家（預設 48）；每位玩家最多幾個（預設 500，超過顯示最近的） |
| `block-display.spawn-per-tick` | 每位玩家每 tick 最多送出幾個（預設 100） |
| `block-display.check-budget-ms`、`block-display.check-interval-seconds` | 檢查沒有事件的變動（機器人移動）：每 tick 最多幾毫秒（預設 0.5）、每個方塊幾秒檢查一次（預設 3） |
| `block-display.rescan-minutes`、`block-display.hide-enclosed` | 每幾分鐘重讀黏液科技方塊資料（預設 10，0 = 不重讀）；被包住的不顯示 |
| `bedrock-3d.drops`、`bedrock-3d.item-frames`、`bedrock-3d.follow-ticks` | 基岩版掉落物／展示框 3D 模型；掉落物移動時每幾 tick 跟過去（預設 10） |
| `update-checker.check-on-startup`、`update-checker.notify-on-join` | 版本檢查 |

所有訊息都在 `messages.yml`，變數格式為 `{名稱}`。

## 給其他插件

- 外觀：物品的 `item_model` 組件，命名空間 `itemskin`（例如 `itemskin:2d/dragon_sword`、`itemskin:3d/magic_staff`）
- 隱藏標籤：PDC `itemskin:skin`，值為外觀 id（例如 `2d/dragon_sword`）
- 規則標記：PDC `itemskin:rule`，值為 `規則名稱:版本`，代表外觀由規則套用
- 介面識別：所有箱子介面的 InventoryHolder 為 `clre20.itemSkin.gui.ItemSkinHolder`，按鈕帶有 PDC `itemskin:gui`

---

# ItemSkin

ItemSkin is an item skin plugin for Paper 26.1+. Put an item into the chest GUI, pick a 2D or 3D skin and click save, and the item gets a custom look. The resource pack is generated and sent to players automatically (merged by [MCPackHub](https://github.com/clre20/MCPackHub), served by [HttpHub](https://github.com/clre20/HttpHub), or served by the plugin itself), so you don't need a website or manual uploads.

## Features

- **Chest GUI**:
  * `/itemskin` opens the editor; left-click an item into the center slot
  * The skin list has pages and an All / 2D / 3D filter, and icons show a preview of each skin
  * Left-click only; items are returned when the GUI closes, the player quits or the server stops
- **2D & 3D skins**:
  * 2D: one PNG, animated textures supported (`.png.mcmeta`)
  * 3D: Java item models exported from Blockbench, texture paths remapped automatically
  * 2D skins on swords, axes, pickaxes and other tools use the handheld pose
- **Hidden tag (optional)**:
  * When saving you can choose to add an invisible ItemSkin tag
  * Does not affect [Item-lock](https://modrinth.com/plugin/item-lock-clre20) item matching (Item-lock 2.4.1+)
- **Rules (update items already handed out)**:
  * Hold an item and run `/itemskin rule add <name> <skin>`; the item becomes the template
  * Items identical to the template (ignoring durability, repair cost and amount) get the skin when players join, open a container, pick items up, switch hotbar slots or close a menu; items put straight into the inventory by commands, shops or kits are skinned as soon as they arrive
  * Dropped items, item frames, and Slimefun machine menus and the guide (refreshed every second while open, so machine output is skinned right away) are covered too
  * [CustomDisc](https://github.com/clre20/CustomDisc) support: the look chosen for a disc or horn in CustomDisc (skins starting with `cd.`) is applied by ItemSkin on Java and Bedrock; on Bedrock, `cd.` skins are mapped only to music discs and goat horns, and skinned horns show the goat horn cooldown
  * Placed Slimefun blocks can show their 3D skin too (`block-display.enabled`): Java players see an item display and Bedrock players a hidden armor stand; the block itself is unchanged
    - The displays exist only in packets (needs PacketEvents): no entities are added to the world, and each player only receives their own edition for the nearest 500 blocks within 48 blocks (configurable), so an island with 5,000 blocks barely changes MSPT
    - Color-cycling blocks (rainbow wool, glass, clay and their seasonal versions) keep their vanilla look so the colors still change; blocks enclosed by opaque blocks on all six sides are not shown
    - Updates right after placing, breaking and explosions; follows moving androids within 3 seconds (checked in small batches with a per-tick time limit)
  * Dropped items and item frames show the 3D model on Bedrock too (`bedrock-3d`): Bedrock only draws a flat icon there, so nearby Bedrock players see a hidden armor stand wearing the model instead (packet-only as well); Java is unaffected
  * Head-type items (`player_head` and other stackable wearables) are 3D in the hand on Bedrock: the Geyser mapping removes `equippable` (Bedrock does not support stackable wearables and falls back to a flat icon)
  * Worn armor looks: put an armor texture with the same name as the skin in `skins/armor/` (vanilla armor layout, 64×32 or scaled up) and armor with that skin shows it when worn, on Java and Bedrock; removing the skin restores the vanilla look
  * Worn elytra looks: put an elytra texture with the same name as the skin in `skins/wings/` (vanilla elytra layout, 64×32) and an elytra with that skin shows those wings when worn (Java only; Geyser forces any glider to the vanilla elytra on Bedrock, the item icon is still custom)
  * On Bedrock, 3D skins held in first person match the Java size and angle
  * MythicMobs item ID matching (`mythic` mode) and Slimefun item ID matching (`slimefun` mode) are also available
  * Slimefun auto rules: name a skin `sf.<item id>` (for example `skins/2d/sf.copper_dust.png`) and it is applied to that Slimefun item automatically, no rule needed per item
  * Rules win: matching items always use the rule's skin; changing a rule's skin updates items already skinned; removing a rule removes the skins it applied
  * Rules are stored in yaml (with folders), SQLite or MySQL
- **Automatic pack delivery**:
  * The pack is built in the background on start and reload
  * Delivery uses the first available option: MCPackHub (merged with other plugins' packs) → HttpHub → built-in HTTP server
  * Players receive it on join; when skins change it is re-sent to online players
  * Whether the pack is required follows `require-resource-pack` in server.properties by default
  * Unchanged content keeps the same hash, so players don't download it again
- **Status check**:
  * The "pack status" button in the GUI shows whether you have the latest pack and whether the inserted item's skin is in it
  * Hold an item and run `/itemskin check` to see its skin, tag and pack status
  * Run `/itemskin pack` to re-download the pack if you can't see skins
- **Safe & light**:
  * Reading files and building the pack run on one background thread; the disk is only read on start and reload
  * Limits on file names, file sizes, image sizes, skin count and pack size
  * Item models set by other plugins are not overwritten by default; blocked items can be configured
- **Bedrock (Geyser)**:
  * Builds a Bedrock pack (handed to MCPackHub) and a Geyser custom item mappings file `custom_mappings/itemskin.json`
  * 2D skins use the same image as the icon; 3D skins show `icon.png` in the inventory and a converted 3D model when held
  * Geyser reads mappings only at startup: after adding or changing skins, Bedrock players see them after the next server restart
- **Config & messages**:
  * All text is in `messages.yml`, with `&` color codes and `&#RRGGBB`
  * `config.yml` and `messages.yml` fill in missing keys on start and reload

## Requirements

- Paper 26.1+ (Java 25)
- Optional: [MCPackHub](https://github.com/clre20/MCPackHub) or [HttpHub](https://github.com/clre20/HttpHub) (otherwise the plugin runs its own HTTP server, default port 52013)
- Optional: MythicMobs (for the `mythic` match mode), Slimefun (for the `slimefun` match mode or auto rules)
- Optional: [PacketEvents](https://modrinth.com/plugin/packetevents) (needed for placed Slimefun block skins and Bedrock 3D drops / item frames)
- Clients need 1.21.4+ to see skins; older clients via ViaVersion see the vanilla item
- Bedrock: a Geyser build with custom item API v2 (written against 2.12), with `enable-custom-content: true` in its config

## Commands & Permissions

Main command: `/itemskin`, alias `/items`.

| Command | Description | Executor | Permission Node | Default |
| :--- | :--- | :--- | :--- | :--- |
| `/itemskin` | Opens the editor for players, shows help in the console | Player / Console | `itemskin.use` | OP |
| `/itemskin help` | List the commands you can use | Player / Console | `itemskin.help` | Everyone |
| `/itemskin open` | Open the skin editor | Player | `itemskin.use` | OP |
| `/itemskin check` | Show the held item's skin and your pack status | Player | `itemskin.check` | Everyone |
| `/itemskin pack` | Re-download the resource pack (5 s cooldown) | Player | `itemskin.pack` | Everyone |
| `/itemskin rule add <[folder/]name> <skin> [template\|mythic\|slimefun\|slimefun:<ID>]` | Create or overwrite a rule from the held item; `slimefun:<ID>` needs no held item (works from the console) | Player / Console | `itemskin.rule` | OP |
| `/itemskin rule skin <name> <skin>` | Change only the rule's skin | Player / Console | `itemskin.rule` | OP |
| `/itemskin rule remove <name>` | Remove a rule (skins it applied are removed) | Player / Console | `itemskin.rule` | OP |
| `/itemskin rule list [page]` | List rules | Player / Console | `itemskin.rule` | OP |
| `/itemskin rule scan` | Update all online players' inventories and ender chests now | Player / Console | `itemskin.rule` | OP |
| `/itemskin rule sfexport` | Export every Slimefun item (ID, addon, material, placeable, current skin) to `slimefun-items.csv` to find items without a skin | Player / Console | `itemskin.rule` | OP |
| `/itemskin reload` | Reload config, messages, skins and rules, and rebuild the pack | Player / Console | `itemskin.reload` | OP |
| `/itemskin version` | Check GitHub for a new version | Player / Console | `itemskin.version` | OP |
| `/itemskin display [reset]` | Block display counts, cost per tick and view-recompute cost; `reset` clears the maximums | Player / Console | `itemskin.display` | OP |

> - `itemskin.*` grants all of the above
> - With `apply.per-skin-permission` on, each skin needs `itemskin.skin.<2d|3d>.<name>` (or `itemskin.skin.*`)
> - Players with `itemskin.version` get a notice 3 seconds after joining when a new version is out

## Usage Examples

### 1. Add a 2D skin
1. Put `dragon_sword.png` into `plugins/ItemSkin/skins/2d/`
2. Run:
```bash
/itemskin reload
```
3. Online players receive the new pack automatically.

### 2. Add a 3D skin
1. Export a "Java item model" from Blockbench to get the `.json` and `.png` textures
2. Create `plugins/ItemSkin/skins/3d/magic_staff/` and put the `.json` and `.png` files inside (naming the `.json` `model.json` is recommended)
3. Run `/itemskin reload`

### Bedrock notes
- A 3D skin folder can contain an `icon.png` used as the Bedrock inventory icon; otherwise the model's particle texture or first texture is used.
- Only models built from `elements` are converted; models that only set a `parent` (a vanilla model) or use textures outside the skin folder show just the icon when held on Bedrock.
- Geyser maps per vanilla item: items in `bedrock.base-items`, rule template items and items that ever got a skin (stored in `bedrock-items.yml`) are mapped.
- Bows, crossbows, shields, tridents and fishing rods may lose their special actions as Bedrock custom items, so they are not mapped by default.

### 3. Skin an item
1. Run `/itemskin` to open the GUI
2. Left-click the item into the center slot and choose whether to add the hidden tag
3. Click "Choose skin", pick one, then click "Save"
4. Close the GUI; the item returns to your inventory

### 4. Update items already handed out
1. Hold one of the original items (for example an event weapon given out earlier)
2. Run:
```bash
/itemskin rule add event/dragon_blade 2d/dragon_sword
```
3. Matching items on online players change right away; others change when players join or open containers
4. To change the skin later: `/itemskin rule skin dragon_blade 3d/new_blade`

> Items managed by a rule can't be changed in the editor GUI; change the rule instead.

### 5. Skin Slimefun items
- One item: `/itemskin rule add sf/copper_dust 2d/my_dust slimefun:COPPER_DUST` (or hold a Slimefun item and use `slimefun`)
- Many items: set `slimefun.auto-rules: true` in `config.yml` and name skins `sf.<lowercase item id>`, for example `skins/2d/sf.copper_dust.png` or `skins/3d/sf.electric_motor/`, then `/itemskin reload`; when an ID has both a 2D and a 3D skin, the 3D one is used
  * A manual rule for the same item wins; the server checks again after startup so items registered late by addons are matched too
  * Matching uses the item's Slimefun ID (PDC `slimefun:slimefun_item`), which is also what Slimefun uses for items and recipes, so skinned items still craft and go into machines
  * Bedrock: `sf.` skins are only mapped to the Slimefun item's actual vanilla item instead of every `bedrock.base-items` entry, so hundreds of skins don't blow up the mappings
  * The skin limit is `skins.max-skins` (500 by default); raise it for large Slimefun sets

## Configuration

Main `config.yml` options:

| Option | Description |
| :--- | :--- |
| `skins.*` | Texture and model size limits, image size, skin count, handheld pose for tools |
| `pack.max-size-mb` | Pack size limit |
| `pack.min-format`, `pack.max-format` | Supported pack format range |
| `pack.send-on-join`, `pack.join-delay-ticks` | Send on join and the delay |
| `pack.required` | Force players to accept the pack; `auto` follows server.properties |
| `pack.resend-on-update` | Re-send the pack after skins change |
| `pack.use-mcpackhub`, `pack.use-httphub` | Hand the pack to MCPackHub / HttpHub when installed |
| `pack.self-host.*` | Address, port and public URL of the built-in HTTP server |
| `apply.per-skin-permission` | Require a permission for each skin |
| `apply.allow-override-other-models` | Allow overwriting item models set by other plugins |
| `apply.blocked-materials` | Items that can't get a skin |
| `apply.tag-default` | Whether the hidden tag is on by default |
| `rules.enabled`, `rules.apply-on.*` | Rule switch and triggers (join, open container, pickup, held slot, menu close, dropped items, chunk load, plugin menus and their refresh interval) |
| `rules.max-rules`, `rules.max-template-kb` | Rule count and template size limits |
| `rules.removed-keep-days` | Days a removed rule is kept (skins it applied are removed during this time) |
| `rules.storage.*` | Rule storage: yaml, sqlite, mysql |
| `bedrock.enabled`, `bedrock.generate-3d` | Bedrock switch; convert 3D skins into Bedrock 3D models |
| `bedrock.geyser-folder`, `bedrock.mappings-file` | Geyser folder (auto-detected) and mappings file name |
| `bedrock.geyser-pack-without-mcpackhub` | Without MCPackHub, write the Bedrock pack into Geyser's packs folder |
| `bedrock.base-items`, `bedrock.auto-collect-items` | Vanilla items to map; record items that got a skin |
| `bedrock.max-definitions` | Mapping limit (skins × items) |
| `slimefun.auto-rules`, `slimefun.skin-prefix` | Slimefun auto rules (off by default) and the skin file prefix (`sf.` by default) |
| `block-display.enabled`, `block-display.bedrock` | Show skins on placed Slimefun blocks; also for Bedrock |
| `block-display.view-distance`, `block-display.max-per-player` | Only send to players within this many blocks (48); at most this many per player (500, nearest first) |
| `block-display.spawn-per-tick` | At most this many new displays per player per tick (100) |
| `block-display.check-budget-ms`, `block-display.check-interval-seconds` | Checking changes without events (moving androids): time limit per tick (0.5 ms) and how often each block is checked (3 s) |
| `block-display.rescan-minutes`, `block-display.hide-enclosed` | Re-read Slimefun block data every N minutes (10, 0 = never); hide enclosed blocks |
| `bedrock-3d.drops`, `bedrock-3d.item-frames`, `bedrock-3d.follow-ticks` | Bedrock 3D drops / item frames; how often the model follows a moving drop (10 ticks) |
| `update-checker.check-on-startup`, `update-checker.notify-on-join` | Update checks |

All messages are in `messages.yml`; variables use `{name}`.

## For Other Plugins

- Skin: the item's `item_model` component in the `itemskin` namespace (e.g. `itemskin:2d/dragon_sword`, `itemskin:3d/magic_staff`)
- Hidden tag: PDC `itemskin:skin`, the value is the skin id (e.g. `2d/dragon_sword`)
- Rule marker: PDC `itemskin:rule`, value `rule-name:revision`, meaning the skin was applied by a rule
- GUI identification: every chest GUI uses the InventoryHolder `clre20.itemSkin.gui.ItemSkinHolder`, and buttons carry the PDC `itemskin:gui`
