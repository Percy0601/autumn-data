package xyz.wewin.autumn.data.using.demo.controller;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.using.demo.dto.ProductSummary;
import xyz.wewin.autumn.data.using.demo.entity.Product;
import xyz.wewin.autumn.data.using.demo.repository.ProductRepository;

/**
 * 静态仓储线（有实体类、列在编译期定死）的 HTTP 验证入口，和动态表的
 * {@link MetaDataController} 相对：这里没有一条运行期拼出来的 SQL，全部来自
 * {@code ProductRepositoryImpl} 里的编译期常量。
 *
 * <p>怎么看出「真的是编译期产物」：{@code GET /products/wire} 回的是实现类名与
 * 它所在的 jar / 目录。类名恒为 {@code …ProductRepositoryImpl}，既不是 JDK 动态代理
 * （{@code $Proxy}），也不是运行期生成的子类；同样的代码在 GraalVM Native Image 里跑，
 * 不需要任何反射或代理配置。</p>
 *
 * <p>端点一览（表 {@code demo_product}，启动时由 {@code db/demo-product-schema.sql} 幂等建好并灌三条种子）：</p>
 * <ul>
 *   <li>{@code GET /products} 全表；{@code GET /products/page?page=0&size=2} 分页；</li>
 *   <li>{@code GET /products/{id}} 按主键；{@code GET /products/by-sku/{sku}} 按业务唯一键；</li>
 *   <li>{@code GET /products/status/{status}} 派生查询 + 排序；{@code …/status/{status}/page} 派生查询 + 分页；</li>
 *   <li>{@code GET /products/count?status=1} 计数；{@code GET /products/summaries?status=1}  VO 投影（只查三列）；</li>
 *   <li>{@code POST /products} 新增并回填自增主键；{@code PUT /products/{id}} 整行覆盖；</li>
 *   <li>{@code POST /products/{id}/stock?delta=-2} 一条 UPDATE 改库存（{@code @Query} 写操作）；</li>
 *   <li>{@code DELETE /products/{id}} 按主键删；{@code DELETE /products/by-sku/{sku}} 派生删除。</li>
 * </ul>
 *
 * <p>{@code @RegisterReflectionForBinding} 显式声明这两个类型要进 Jackson 的绑定反射表：
 * 不是给 JVM 用的（JVM 上反射随便跑），而是让 Native Image 构建期就把序列化所需的成员注册好，
 * 免掉运行期第一次序列化才炸的坑。</p>
 */
@RestController
@RequestMapping("/products")
@RegisterReflectionForBinding({ Product.class, ProductSummary.class, Page.class })
public class AutumnDataController {

	/** 演示表名，与 {@code db/demo-product-schema.sql} 一致。 */
	private static final String TABLE = "demo_product";

	private final ProductRepository products;

	public AutumnDataController(ProductRepository products) {
		this.products = products;
	}

	/**
	 * 静态线接线自检：实现类从哪来、是不是编译期生成的。
	 *
	 * @return 仓储实现类名、所在位置、是否编译期产物、方法与表名
	 */
	@GetMapping("/wire")
	public Map<String, Object> wire() {
		Class<?> impl = this.products.getClass();
		boolean generated = impl.getName().endsWith("Impl") && !impl.getName().contains("$Proxy");
		return linked("repositoryInterface", ProductRepository.class.getName(),
				"implementation", impl.getName(),
				"location", String.valueOf(impl.getProtectionDomain().getCodeSource() == null ? "n/a"
						: impl.getProtectionDomain().getCodeSource().getLocation()),
				"compileTimeGenerated", generated,
				"table", TABLE,
				"tip", "实现类由 autumn-data-jdbc-compiler 在编译期生成，运行期零反射、零代理；"
						+ "GET /products/summaries 与 GET /metadata/schema 分别代表静态线与动态线");
	}

	/** 全表查询：{@code CrudRepository#findAll}，按主键顺序。 */
	@GetMapping
	public List<Product> findAll() {
		return this.products.findAll();
	}

	/**
	 * 分页查询：{@code PagingRepository#findAll(Pageable)}，先 {@code COUNT(*)} 再取本页。
	 *
	 * @param page 页码，从 0 起
	 * @param size 每页行数
	 * @return 内容 + 页码 + 页大小 + 总行数
	 */
	@GetMapping("/page")
	public Page<Product> page(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
		return this.products.findAll(Pageable.of(page, size));
	}

	/** 按主键取一行；不存在返回 404 而不是空对象。 */
	@GetMapping("/{id}")
	public Product findById(@PathVariable long id) {
		return this.products.findById(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no product with id " + id));
	}

	/** 按业务唯一键取一行（派生查询 {@code findBySku}）。 */
	@GetMapping("/by-sku/{sku}")
	public Product findBySku(@PathVariable String sku) {
		return this.products.findBySku(sku)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no product with sku " + sku));
	}

	/** 派生查询 + 排序：{@code findByStatusOrderByPriceDesc}，价格高的在前。 */
	@GetMapping("/status/{status}")
	public List<Product> findByStatus(@PathVariable int status) {
		return this.products.findByStatusOrderByPriceDesc(status);
	}

	/** 派生查询 + 排序 + 分页：{@code findAllByStatusOrderByPriceDesc}。 */
	@GetMapping("/status/{status}/page")
	public Page<Product> pageByStatus(@PathVariable int status, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		return this.products.findAllByStatusOrderByPriceDesc(status, Pageable.of(page, size));
	}

	/** 计数：{@code countByStatus}。 */
	@GetMapping("/count")
	public Map<String, Object> count(@RequestParam int status) {
		return linked("table", TABLE, "status", status, "count", this.products.countByStatus(status));
	}

	/**
	 * VO 投影：{@code @Query} 只选 {@code sku/name/price} 三列，行映射走 record 构造器。
	 *
	 * <p>返回体里没有 {@code stock} / {@code created_at}，这就是「只查要用的列」的证据。</p>
	 */
	@GetMapping("/summaries")
	public List<ProductSummary> summaries(@RequestParam(defaultValue = "1") int status) {
		return this.products.findSummaries(status);
	}

	/**
	 * 新增：自增主键由库生成并回填到返回值上；{@code createdAt} 不传时补当前时间，{@code status} 缺省 1。
	 *
	 * <p>{@code sku} 撞唯一键会直接抛库的约束异常（示例不吞异常，失败要看得见）。</p>
	 */
	@PostMapping
	public Product save(@RequestBody Product product) {
		if (product.getSku() == null || product.getSku().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'sku' is required");
		}
		if (product.getPrice() == null) {
			product.setPrice(BigDecimal.ZERO);
		}
		if (product.getStock() == null) {
			product.setStock(0);
		}
		if (product.getStatus() == null) {
			product.setStatus(1);
		}
		if (product.getCreatedAt() == null) {
			product.setCreatedAt(LocalDateTime.now());
		}
		return this.products.save(product);
	}

	/**
	 * 整行覆盖：路径上的主键为准，请求体没给的列写成 NULL。
	 *
	 * <p>只想改一列时用 {@code POST /products/{id}/stock}，或按 {@code MetaMapper} 那条线做变更集更新
	 * （动态层才能表达「这列没动」）。</p>
	 */
	@PutMapping("/{id}")
	public Product update(@PathVariable long id, @RequestBody Product product) {
		product.setId(id);
		if (product.getCreatedAt() == null) {
			product.setCreatedAt(LocalDateTime.now());
		}
		return this.products.save(product);
	}

	/** 一条 UPDATE 算库存：{@code @Query} 写操作走 {@code update} 拿受影响行数，不做读改写。 */
	@PostMapping("/{id}/stock")
	public Map<String, Object> addStock(@PathVariable long id, @RequestParam int delta) {
		int updated = this.products.addStock(delta, id);
		Product row = this.products.findById(id).orElse(null);
		return linked("table", TABLE, "id", id, "delta", delta, "updated", updated, "row", row);
	}

	/** 按主键删（物理删，表上没有逻辑删除列）。 */
	@DeleteMapping("/{id}")
	public Map<String, Object> delete(@PathVariable long id) {
		boolean exists = this.products.existsById(id);
		this.products.deleteById(id);
		return linked("table", TABLE, "id", id, "existed", exists, "remaining", this.products.count());
	}

	/** 派生删除：{@code deleteBySku} 直接 DELETE，返回受影响行数。 */
	@DeleteMapping("/by-sku/{sku}")
	public Map<String, Object> deleteBySku(@PathVariable String sku) {
		long deleted = this.products.deleteBySku(sku);
		return linked("table", TABLE, "sku", sku, "deleted", deleted, "remaining", this.products.count());
	}

	/** 有序、允许 null 值的返回容器（JSON 字段顺序与代码里的书写顺序一致）。 */
	private static Map<String, Object> linked(Object... nameValues) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < nameValues.length; i += 2) {
			out.put((String) nameValues[i], nameValues[i + 1]);
		}
		return out;
	}
}
