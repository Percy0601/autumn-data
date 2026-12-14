package xyz.wewin.autumn.data.using.demo.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;

/**
 * 演示「Spring 事务管理器 + autumn-data 动态仓储」落在同一个事务边界上。
 *
 * <p>独立成 Bean 而不是写在控制器里：{@code @Transactional} 靠代理生效，同类内部自调用不会走代理。
 * 这里混用两种数据访问方式——动态层 {@link MetaMapper} 与 Spring 原生 {@link JdbcOperations}——
 * 两者都通过同一个 DataSource 加入外层事务，因此：
 * <ul>
 *   <li>JdbcTemplate 改过的行，事务内的 MetaMapper 立刻能读出来（同一连接，未提交可见）；</li>
 *   <li>抛异常时两边的写一起回滚，不会留下半截数据。</li>
 * </ul>
 *
 * <p>事务管理器来自 starter 自动配置（容器已有任意 {@code TransactionManager} 时退让，
 * 否则补一个 {@code JdbcTransactionManager}），所以使用方只引 starter + 配数据源即可。</p>
 */
@Service
public class MetaTransactionService {

	private final JdbcOperations jdbc;

	private final PlatformTransactionManager transactionManager;

	public MetaTransactionService(JdbcOperations jdbc, PlatformTransactionManager transactionManager) {
		this.jdbc = jdbc;
		this.transactionManager = transactionManager;
	}

	private static Map<String, Object> linked(Object... nameValues) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < nameValues.length; i += 2) {
			out.put((String) nameValues[i], nameValues[i + 1]);
		}
		return out;
	}
}
