package com.treeyh.raindrop.config;

import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.utils.StrUtils;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description:
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
@Data
@ToString(exclude = "dbPassword")
@Builder
public class RaindropDbConfig {

    /**
     * 表名上限 51 字符，确保 PostgreSQL 自动创建的 idx_<tableName>_hb_time 索引名不超过 63 字节 NAMEDATALEN 上限
     */
    private static final Pattern VALID_TABLE_NAME_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]{0,50}$");

    private static final Pattern URL_SCHEME_PREFIX_PATTERN = Pattern.compile("^(?:jdbc:)?[a-zA-Z][a-zA-Z0-9+.-]*://");
    private static final Pattern DSN_PASSWORD_PATTERN = Pattern.compile("(?i)(\\b(?:ssl)?password\\s*=\\s*)([^\\s&#]+)");

    private String dbType;

    /**
     * 数据库驱动
     */
    private String jdbcDriver;

    /**
     * 数据库Url jdbc:mysql://{host}:{port}/{dbName}?{params} 或 jdbc:postgresql://{host}:{port}/{dbName}?{params}
     */
    private String dbUrl;

    /**
     * 数据库用户名
     */
    private String dbName;

    /**
     * 数据库密码
     */
    private String dbPassword;

    /**
     * 工作表名
     */
    private String tableName;

    /**
     * 校验自定义表名是否为合法 SQL 标识符（空值表示使用默认表名）
     */
    public static void validateTableName(String tableName) throws RaindropException {
        if (StrUtils.isEmpty(tableName)) {
            return;
        }
        if (!VALID_TABLE_NAME_PATTERN.matcher(tableName).matches()) {
            throw new RaindropException(ErrorConsts.CHECK_CONFIG_ERROR,
                    "invalid tableName: must match ^[a-zA-Z_][a-zA-Z0-9_]{0,50}$");
        }
    }

    /**
     * 脱敏数据库连接串中的密码（支持 JDBC/URL userinfo 与 password/sslpassword 查询参数）
     */
    public static String maskDbUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        String prefix = "";
        String rest = s;
        Matcher m = URL_SCHEME_PREFIX_PATTERN.matcher(s);
        if (m.find()) {
            prefix = s.substring(0, m.end());
            rest = s.substring(m.end());
        }
        int qIdx = rest.indexOf('?');
        String authority = qIdx >= 0 ? rest.substring(0, qIdx) : rest;
        int atIdx = authority.lastIndexOf('@');
        if (atIdx >= 0) {
            String userInfo = rest.substring(0, atIdx);
            int colonIdx = userInfo.indexOf(':');
            if (colonIdx >= 0) {
                rest = userInfo.substring(0, colonIdx + 1) + "******" + rest.substring(atIdx);
            }
        }
        return DSN_PASSWORD_PATTERN.matcher(prefix + rest).replaceAll("$1******");
    }
}
