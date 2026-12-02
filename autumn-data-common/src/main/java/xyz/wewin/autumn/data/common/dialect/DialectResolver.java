package xyz.wewin.autumn.data.common.dialect;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.sql.DataSource;

/**
 * 根据 {@link DataSource} 的数据库产品名自动识别并选择对应 {@link Dialect}。
 *
 * <p>识别规则（大小写不敏感，包含匹配）：</p>
 * <ul>
 *   <li>{@code mysql} / {@code mariadb} / {@code percona} / {@code tidb} / {@code oceanbase} → {@link MySqlDialect}</li>
 *   <li>{@code postgre} → {@link PostgreSqlDialect}</li>
 *   <li>{@code h2} → {@link H2Dialect}</li>
 *   <li>其它 / 获取失败 → {@link DefaultDialect}（记录警告，可由显式方言配置覆盖）</li>
 * </ul>
 *
 * <p>H2 的 {@code MODE=MySQL} / {@code MODE=PostgreSQL} 不会改变产品名，仍识别为 H2；
 * 需要按目标库语法验证时可显式配置 {@code autumn.data.jdbc.dialect}。</p>
 */
public final class DialectResolver {

	private static final Logger LOG = Logger.getLogger(DialectResolver.class.getName());

	private DialectResolver() {
	}

	public static Dialect resolve(DataSource dataSource) {
		try (Connection connection = dataSource.getConnection()) {
			DatabaseMetaData metaData = connection.getMetaData();
			String productName = metaData.getDatabaseProductName();
			if (productName == null) {
				return new DefaultDialect();
			}
			String p = productName.toLowerCase(Locale.ROOT);
			if (p.contains("mysql") || p.contains("mariadb") || p.contains("percona")
					|| p.contains("tidb") || p.contains("oceanbase")) {
				return new MySqlDialect();
			}
			if (p.contains("postgre")) {
				return new PostgreSqlDialect();
			}
			if (p.contains("h2")) {
				return new H2Dialect();
			}
			return new DefaultDialect();
		}
		catch (SQLException ex) {
			LOG.log(Level.WARNING, "Failed to resolve SQL dialect from DataSource metadata; "
					+ "falling back to DefaultDialect. Configure autumn.data.jdbc.dialect explicitly if needed.", ex);
			return new DefaultDialect();
		}
	}
}
