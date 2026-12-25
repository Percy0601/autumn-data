package xyz.wewin.autumn.data.meta.jdbc.dialect;

import java.util.Locale;
import java.util.Optional;

/**
 * 真实数据库矩阵的连接参数：<b>系统属性优先，环境变量兜底</b>。
 *
 * <p>矩阵连的是真库，不是 H2 的兼容模式，所以参数只能由运行环境给：</p>
 *
 * <pre>
 * -Dautumn.test.mysql.url=jdbc:mysql://127.0.0.1:3306/autumn?useSSL=false&amp;allowPublicKeyRetrieval=true
 * -Dautumn.test.mysql.user=autumn -Dautumn.test.mysql.password=autumn
 * -Dautumn.test.postgres.url=jdbc:postgresql://127.0.0.1:5432/autumn
 * -Dautumn.test.postgres.user=autumn -Dautumn.test.postgres.password=autumn
 * </pre>
 *
 * <p>没给某个库的参数，对应那套用例整体 skip（不是失败）：本地只装了 MySQL 就只跑 MySQL，
 * CI 里两个 service 都起就两套都跑。也支持同名环境变量
 * {@code AUTUMN_TEST_MYSQL_URL} / {@code AUTUMN_TEST_POSTGRES_URL} 等，方便写进容器编排。</p>
 */
final class DialectMatrixConfig {

	private DialectMatrixConfig() {
	}

	/** MySQL 连接参数；未配置返回空。 */
	static Optional<Db> mysql() {
		return read("mysql");
	}

	/** PostgreSQL 连接参数；未配置返回空。 */
	static Optional<Db> postgres() {
		return read("postgres");
	}

	private static Optional<Db> read(String db) {
		String url = value(db, "url");
		if (url == null) {
			return Optional.empty();
		}
		String user = value(db, "user");
		String password = value(db, "password");
		return Optional.of(new Db(url, user == null ? "" : user, password == null ? "" : password));
	}

	private static String value(String db, String key) {
		String property = System.getProperty("autumn.test." + db + "." + key);
		if (property != null && !property.isBlank()) {
			return property.trim();
		}
		String env = System.getenv("AUTUMN_TEST_" + db.toUpperCase(Locale.ROOT) + "_" + key.toUpperCase(Locale.ROOT));
		return env == null || env.isBlank() ? null : env.trim();
	}

	/** 一个真实库的连接参数。 */
	record Db(String url, String user, String password) {
	}

}
