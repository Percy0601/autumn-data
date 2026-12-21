package xyz.wewin.autumn.data.using.demo.controller;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.spi.json.JsonProvider;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaUtil;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;

/**
 * 演示「Spring {@code @Transactional} + autumn-data 动态仓储」落在同一个事务边界上。
 *
 * <p>独立成 Bean 而不是写在控制器里：{@code @Transactional} 靠代理生效，同类内部自调用不会走代理。
 * 事务管理器来自 starter 自动配置（容器已有任意 {@code TransactionManager} 时退让，
 * 否则补一个 {@code JdbcTransactionManager}），动态层的连接由 {@code SpringConnectionSource}
 * 交给 {@code DataSourceUtils}，因此 {@link MetaMapper} 的写会直接加入这里开启的事务：</p>
 * <ul>
 *   <li>方法正常返回 → 所有写一起提交；</li>
 *   <li>方法抛异常 → 整批回滚，不会留下半截数据。</li>
 * </ul>
 */
@Service
public class MetaTransactionService {

	/** 单行保存：与控制器原来的逻辑一致，只是把事务边界放到代理 Bean 上。 */
	@Transactional(rollbackFor = Exception.class)
	public MetaClass save(String table, String json) {
		MetaClass entity = MetaMapper.defaultClient().newEntity(table);
		entity = MetaUtil.metaClass(entity, json);
		return MetaMapper.save(entity);
	}

	/**
	 * 批量保存：请求体是 JSON 数组，每项一行对象；任意一行失败整批回滚。
	 *
	 * @param table 目标表名
	 * @param json  非空 JSON 数组文本
	 * @return 落库后的行，顺序与请求数组一致，自增主键已回填
	 */
	@Transactional(rollbackFor = Exception.class)
	public List<MetaClass> saveAll(String table, String json) {
		JsonProvider jsonProvider = Configuration.defaultConfiguration().jsonProvider();
		Object document = jsonProvider.parse(json == null || json.isBlank() ? "[]" : json);
		if (!(document instanceof List<?> rows) || rows.isEmpty()) {
			throw new IllegalArgumentException("request body must be a non-empty JSON array of row objects");
		}
		List<MetaClass> saved = new ArrayList<>(rows.size());
		for (int i = 0; i < rows.size(); i++) {
			Object row = rows.get(i);
			if (!(row instanceof Map<?, ?>)) {
				throw new IllegalArgumentException("rows[" + i + "] must be a JSON object");
			}
			MetaClass entity = MetaMapper.defaultClient().newEntity(table);
			entity = MetaUtil.metaClass(entity, jsonProvider.toJson(row));
			saved.add(MetaMapper.save(entity));
		}
		return saved;
	}
}