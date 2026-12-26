package xyz.wewin.autumn.data.using.demo.controller;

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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import xyz.wewin.autumn.data.using.demo.entity.DemoCustomer;
import xyz.wewin.autumn.data.using.demo.entity.DemoCustomerOrder;
import xyz.wewin.autumn.data.using.demo.repository.DemoCustomerRepository;

/**
 * 聚合保存 / 级联查询的 HTTP 验证入口（静态仓储线）。
 *
 * <p>请求体直接绑定 {@link DemoCustomer}（含 {@code orders}），响应体回填根与子行的自增主键以及子行外键；
 * 读走 {@code findById} 的第二条语句按 {@code customer_id} 装配子行，写走编译期生成的
 * {@code DemoCustomerRepositoryImpl}（根与子行在同一事务里）。</p>
 *
 * <p>端点一览（表 {@code demo_customer} / {@code demo_customer_order}）：</p>
 * <ul>
 *   <li>{@code GET /customers/wire} 编译期实现类名自检；</li>
 *   <li>{@code GET /customers} 全表；{@code GET /customers/{id}} 按主键级联查询；</li>
 *   <li>{@code POST /customers/save} 级联保存（id 为空新增、带 id 更新）；</li>
 *   <li>{@code POST /customers/update} 级联更新（请求体必须带 id，子行整批替换）；</li>
 *   <li>{@code POST /customers} 新聚合保存；{@code PUT /customers/{id}} 按路径主键更新；</li>
 *   <li>{@code DELETE /customers/{id}} 级联删除（先删子行再删根行）。</li>
 * </ul>
 *
 * <p>子行集合语义：{@code "orders": null} 表示本次不涉及子行；{@code "orders": []} 表示删光子行。
 * 注意 HTTP 与 Java API 的差异——{@link DemoCustomer#orders} 默认初始化为空列表，
 * 所以 JSON 里<b>省略</b> {@code orders} 会被 Jackson 填成空列表（删光子行），
 * 只想改根字段请显式传 {@code "orders": null}。</p>
 */
@RestController
@RequestMapping("/customers")
@RegisterReflectionForBinding({ DemoCustomer.class, DemoCustomerOrder.class })
public class DemoCustomerController {

	private final DemoCustomerRepository customers;

	public DemoCustomerController(DemoCustomerRepository customers) {
		this.customers = customers;
	}

	/** 接线自检：确认拿到的是编译期生成的 {@code DemoCustomerRepositoryImpl}，不是代理。 */
	@GetMapping("/wire")
	public Map<String, Object> wire() {
		Class<?> impl = this.customers.getClass();
		boolean generated = impl.getName().endsWith("Impl") && !impl.getName().contains("$Proxy");
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("repositoryInterface", DemoCustomerRepository.class.getName());
		out.put("implementation", impl.getName());
		out.put("compileTimeGenerated", generated);
		out.put("tables", List.of("demo_customer", "demo_customer_order"));
		return out;
	}

	/** 全表查询：每个聚合根的第二条语句一次装配全部子行，不是 N+1。 */
	@GetMapping
	public List<DemoCustomer> findAll() {
		return this.customers.findAll();
	}

	/** 按主键级联查询：根行一条 SELECT，子行一条按外键 IN 的 SELECT。 */
	@GetMapping("/{id}")
	public DemoCustomer findById(@PathVariable long id) {
		return this.customers.findById(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no customer with id " + id));
	}

	/** 新聚合保存：主键由库生成并回填，根和子行在同一事务里写入。 */
	@PostMapping
	public DemoCustomer save(@RequestBody DemoCustomer customer) {
		if (customer.getId() != null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id must be null for a new aggregate; use PUT to update");
		}
		if (customer.getName() == null || customer.getName().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'name' is required");
		}
		return this.customers.save(customer);
	}

	/**
	 * 动作式保存：id 为空时创建聚合，带 id 时更新聚合（对齐 {@code CrudRepository#save}）。
	 * 子行按外键删掉再整批重插；集合为 {@code null} 不动子行，空列表删光子行。
	 */
	@PostMapping("/save")
	public DemoCustomer saveAction(@RequestBody DemoCustomer customer) {
		if (customer.getName() == null || customer.getName().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'name' is required");
		}
		return this.customers.save(customer);
	}

	/** 动作式更新：以请求体 id 为准，子行按外键删掉再整批重插（保留行沿用集合里带回的 id）。 */
	@PostMapping("/update")
	public DemoCustomer updateAction(@RequestBody DemoCustomer customer) {
		if (customer.getId() == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'id' is required for update");
		}
		return this.customers.save(customer);
	}

	/** 更新聚合：路径主键为准，子行按外键删掉再整批重插（保留行沿用集合里带回的 id）。 */
	@PutMapping("/{id}")
	public DemoCustomer update(@PathVariable long id, @RequestBody DemoCustomer customer) {
		customer.setId(id);
		return this.customers.save(customer);
	}

	/** 级联删除：先按外键删子行再删根行，同一事务内。 */
	@DeleteMapping("/{id}")
	public Map<String, Object> delete(@PathVariable long id) {
		boolean exists = this.customers.existsById(id);
		this.customers.deleteById(id);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", id);
		out.put("existed", exists);
		out.put("remaining", this.customers.count());
		return out;
	}
}
