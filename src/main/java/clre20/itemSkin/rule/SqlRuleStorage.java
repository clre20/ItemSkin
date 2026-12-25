package clre20.itemSkin.rule;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * SQLite / MySQL 存放。只用一條連線，只在背景執行緒使用；連線斷掉時下次操作自動重連。
 * 資料表：&lt;prefix&gt;rules（folder 欄位記錄分類）。
 */
final class SqlRuleStorage implements RuleStorage {

    enum Kind { SQLITE, MYSQL }

    private final Kind kind;
    private final String url;
    private final Properties props;
    private final String table;
    private Connection connection;

    private SqlRuleStorage(Kind kind, String url, Properties props, String table) {
        this.kind = kind;
        this.url = url;
        this.props = props;
        this.table = table;
    }

    static SqlRuleStorage sqlite(java.nio.file.Path file, String prefix) throws ClassNotFoundException {
        Class.forName("org.sqlite.JDBC");
        return new SqlRuleStorage(Kind.SQLITE, "jdbc:sqlite:" + file.toAbsolutePath(), new Properties(), prefix + "rules");
    }

    static SqlRuleStorage mysql(String host, int port, String database, String user, String password,
                                boolean ssl, String prefix) throws ClassNotFoundException {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            Class.forName("com.mysql.jdbc.Driver");
        }
        String url = "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useSSL=" + ssl + "&characterEncoding=utf8&connectTimeout=5000&socketTimeout=15000";
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        return new SqlRuleStorage(Kind.MYSQL, url, p, prefix + "rules");
    }

    private Connection conn() throws SQLException {
        if (connection != null) {
            try {
                if (connection.isValid(3)) {
                    return connection;
                }
            } catch (SQLException ignored) {
                // 重連
            }
            close();
        }
        DriverManager.setLoginTimeout(5);
        connection = DriverManager.getConnection(url, props);
        try (Statement st = connection.createStatement()) {
            String blob = kind == Kind.MYSQL ? "MEDIUMBLOB" : "BLOB";
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + table + " ("
                    + "name VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + "folder VARCHAR(600) NOT NULL,"
                    + "mode VARCHAR(16) NOT NULL,"
                    + "skin VARCHAR(200) NOT NULL,"
                    + "material VARCHAR(64) NOT NULL,"
                    + "template " + blob + ","
                    + "mythic_type VARCHAR(200)," // MythicMobs ID 或黏液科技 ID（依 mode）
                    + "removed_at BIGINT NOT NULL DEFAULT 0)");
        }
        return connection;
    }

    @Override
    public List<Rule> loadAll(Consumer<String> warn) throws SQLException {
        List<Rule> out = new ArrayList<>();
        try (Statement st = conn().createStatement();
             ResultSet rs = st.executeQuery("SELECT name, folder, mode, skin, material, template, mythic_type, removed_at FROM "
                     + table)) {
            while (rs.next()) {
                String name = rs.getString(1);
                String folder = rs.getString(2);
                RuleMode mode = RuleMode.of(rs.getString(3));
                if (!Rule.validName(name) || !Rule.validFolder(folder) || mode == null) {
                    warn.accept("資料庫規則 " + name + "：名稱、分類或比對方式不正確，略過");
                    continue;
                }
                byte[] template = rs.getBytes(6);
                String mythic = rs.getString(7);
                if ((mode == RuleMode.TEMPLATE && (template == null || template.length == 0))
                        || (mode != RuleMode.TEMPLATE && (mythic == null || mythic.isBlank()))) {
                    warn.accept("資料庫規則 " + name + "：缺少範本、MythicMobs ID 或黏液科技 ID，略過");
                    continue;
                }
                out.add(new Rule(name, folder, mode, rs.getString(4), rs.getString(5), template, mythic, rs.getLong(8)));
            }
        }
        return out;
    }

    @Override
    public void save(Rule r) throws SQLException {
        String sql = kind == Kind.MYSQL
                ? "INSERT INTO " + table + " (name, folder, mode, skin, material, template, mythic_type, removed_at) "
                + "VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE folder=VALUES(folder), mode=VALUES(mode), "
                + "skin=VALUES(skin), material=VALUES(material), template=VALUES(template), "
                + "mythic_type=VALUES(mythic_type), removed_at=VALUES(removed_at)"
                : "INSERT INTO " + table + " (name, folder, mode, skin, material, template, mythic_type, removed_at) "
                + "VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(name) DO UPDATE SET folder=excluded.folder, mode=excluded.mode, "
                + "skin=excluded.skin, material=excluded.material, template=excluded.template, "
                + "mythic_type=excluded.mythic_type, removed_at=excluded.removed_at";
        try (PreparedStatement ps = conn().prepareStatement(sql)) {
            ps.setString(1, r.name());
            ps.setString(2, r.folder());
            ps.setString(3, r.mode().id());
            ps.setString(4, r.skinId());
            ps.setString(5, r.material());
            ps.setBytes(6, r.template());
            ps.setString(7, r.externalId());
            ps.setLong(8, r.removedAt());
            ps.executeUpdate();
        }
    }

    @Override
    public void purge(String name) throws SQLException {
        try (PreparedStatement ps = conn().prepareStatement("DELETE FROM " + table + " WHERE name = ?")) {
            ps.setString(1, name);
            ps.executeUpdate();
        }
    }

    @Override
    public void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // 已關閉
            }
            connection = null;
        }
    }
}
