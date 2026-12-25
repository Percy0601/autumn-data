package xyz.wewin.autumn.data.using.demo.repository;

import java.util.List;
import java.util.Optional;

import xyz.wewin.autumn.data.jdbc.annotation.AutumnRepository;
import xyz.wewin.autumn.data.jdbc.annotation.Query;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.jdbc.repository.CrudRepository;
import xyz.wewin.autumn.data.jdbc.repository.PagingRepository;
import xyz.wewin.autumn.data.using.demo.dto.ProductSummary;
import xyz.wewin.autumn.data.using.demo.entity.Product;

/**
 * 静态仓储线示例：一个接口，零实现类手写、零运行期反射。
 *
 * <p>实现由 {@code autumn-data-jdbc-compiler} 在编译期生成为 {@code ProductRepositoryImpl}，
 * 并在 {@code META-INF/autumn-data/repositories} 里登记；starter 的 {@code RepositoryRegistrar}
 * 启动时把它注册成 Bean，构造器注入 {@code AutumnJdbc}，因此可直接 {@code @Autowired}。
 * 方法名不合约定（列名写错、参数个数对不上）会在编译期报错，而不是等到上线跑到某条分支。</p>
 *
 * <p>覆盖到的写法：</p>
 * <ul>
 *   <li>标准 CRUD：{@link CrudRepository}（save / findById / findAll / count / delete…）；</li>
 *   <li>分页：{@link PagingRepository#findAll(Pageable)} 与「派生条件 + 排序 + 分页」；</li>
 *   <li>派生查询：{@code findByXxxOrderByYyyDesc} / {@code countBy} / {@code deleteBy}；</li>
 *   <li>VO 投影：{@code @Query} 只选三列，返回 {@link ProductSummary} record。</li>
 * </ul>
 */
@AutumnRepository
public interface ProductRepository extends CrudRepository<Product, Long>, PagingRepository<Product, Long> {

	/** 按状态取全部，价格高的在前（{@code status} 是 {@code Integer} 列，参数用 int 自动装箱绑定）。 */
	List<Product> findByStatusOrderByPriceDesc(int status);

	/** 按业务唯一键取一行。 */
	Optional<Product> findBySku(String sku);

	/** 派生条件 + 排序 + 分页：主语句与 {@code COUNT(*)} 都在编译期定下来。 */
	Page<Product> findAllByStatusOrderByPriceDesc(int status, Pageable pageable);

	/** 计数。 */
	long countByStatus(int status);

	/** 派生删除：返回受影响行数，不先查再删。 */
	long deleteBySku(String sku);

	/** {@code @Query} + VO：只查需要的列，行映射直接走 record 构造器。 */
	@Query("SELECT sku, name, price FROM demo_product WHERE status = ? ORDER BY price DESC")
	List<ProductSummary> findSummaries(int status);

	/** {@code @Query} 写操作：返回受影响行数（库存增减，避免读改写丢更新）。 */
	@Query("UPDATE demo_product SET stock = stock + ? WHERE id = ?")
	int addStock(int delta, long id);
}
