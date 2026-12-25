package xyz.wewin.autumn.data.meta.jdbc.dialect;

import java.sql.SQLException;
import java.util.Optional;

import javax.sql.DataSource;

import com.mysql.cj.jdbc.MysqlDataSource;

import xyz.wewin.autumn.data.common.dialect.Dialect;
import xyz.wewin.autumn.data.common.dialect.MySqlDialect;

/**
 * MySQL 真实库矩阵：连真实 MySQL（8.0 / 8.4 均可），不用 {@code MODE=MySQL} 的 H2。
 *
 * <p>启用方式见 {@link DialectMatrixConfig}：</p>
 *
 * <pre>
 * mvn -B test -pl autumn-data-meta-jdbc -am -Dtest=MySqlMatrixTest \
 *   -Dautumn.test.mysql.url="jdbc:mysql://127.0.0.1:3306/autumn?useSSL=false&amp;allowPublicKeyRetrieval=true" \
 *   -Dautumn.test.mysql.user=autumn -Dautumn.test.mysql.password=autumn
 * </pre>
 */
class MySqlMatrixTest extends AbstractDialectMatrixTest {

	@Override
	protected Optional<DialectMatrixConfig.Db> target() {
		return DialectMatrixConfig.mysql();
	}

	@Override
	protected Dialect dialect() {
		return new MySqlDialect();
	}

	@Override
	protected DataSource newDataSource(DialectMatrixConfig.Db db) throws SQLException {
		MysqlDataSource dataSource = new MysqlDataSource();
		dataSource.setURL(db.url());
		dataSource.setUser(db.user());
		dataSource.setPassword(db.password());
		return dataSource;
	}

	@Override
	protected String createTableDdl(String tableName) {
		// InnoDB + utf8mb4：默认引擎与字符集随实例配置变化，显式写死才可复现
		return "CREATE TABLE " + tableName + " ("
				+ "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, "
				+ "order_no VARCHAR(32) NOT NULL, "
				+ "amount DECIMAL(12,2), "
				+ "status INT, "
				+ "created_at DATETIME, "
				+ "deleted_flag INT NOT NULL DEFAULT 0"
				+ ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
	}

}
