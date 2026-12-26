package xyz.wewin.autumn.data.using;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.using.demo.entity.DemoCustomer;
import xyz.wewin.autumn.data.using.demo.entity.DemoCustomerOrder;
import xyz.wewin.autumn.data.using.demo.repository.DemoCustomerRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 聚合保存 / 级联删除的端到端验证（语义对齐 Spring Data JDBC）。
 *
 * <p>覆盖点：新聚合插入根 + 子行、更新聚合整批替换子行、{@code null} 集合不动子行、
 * 空集合删光子行、删根级联删子行、整表清空、子行插入失败时整条聚合回滚。</p>
 */
@SpringBootTest(classes = UsingApplication.class,
		properties = "spring.datasource.url=jdbc:h2:mem:autumn-using-aggregate;DB_CLOSE_DELAY=-1")
class AggregateCascadeTest {

	@Autowired
	private DemoCustomerRepository repository;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void cleanUp() {
		// deleteAll 自身就是级联删：子表随根表一起清空
		this.repository.deleteAll();
	}

	@Test
	void insertAggregateWritesRootAndEveryChildRow() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2).addOrder("显示器", 1);

		this.repository.save(customer);

		assertThat(customer.getId()).isNotNull();
		assertThat(customer.getOrders()).allSatisfy(order -> {
			assertThat(order.getId()).isNotNull();
			// 外键由框架按父主键回填，业务侧不用自己设置
			assertThat(order.getCustomerId()).isEqualTo(customer.getId());
		});
		assertThat(itemNamesOf(customer.getId())).containsExactly("键盘", "显示器");
		assertThat(childCount()).isEqualTo(2);
	}

	@Test
	void updateAggregateReplacesAllChildRowsButKeepsTheirIds() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2).addOrder("显示器", 1);
		this.repository.save(customer);
		Long keptOrderId = customer.getOrders().get(0).getId();

		DemoCustomer loaded = this.repository.findById(customer.getId()).orElseThrow();
		assertThat(loaded.getOrders()).hasSize(2);
		// 改第一条、删第二条、加一条新的
		loaded.getOrders().get(0).setQuantity(5);
		loaded.getOrders().remove(1);
		loaded.addOrder("鼠标", 3);
		loaded.setName("ACME-2");
		this.repository.save(loaded);

		List<DemoCustomerOrder> reloaded = this.repository.findById(customer.getId()).orElseThrow().getOrders();
		// 子行是「整批删掉重插」，不是逐行 UPDATE：数量、内容按集合走，保留行靠实体带回去的 id 不变
		assertThat(reloaded).extracting(DemoCustomerOrder::getItemName).containsExactly("键盘", "鼠标");
		assertThat(reloaded.get(0).getId()).isEqualTo(keptOrderId);
		assertThat(reloaded.get(0).getQuantity()).isEqualTo(5);
		assertThat(childCount()).isEqualTo(2);
	}

	@Test
	void nullCollectionLeavesChildRowsUntouched() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2);
		this.repository.save(customer);
		Long orderId = customer.getOrders().get(0).getId();

		// 只带根字段的「部分实体」：集合为 null 表示本次不涉及子行
		DemoCustomer partial = new DemoCustomer();
		partial.setId(customer.getId());
		partial.setName("ACME-renamed");
		partial.setOrders(null);
		this.repository.save(partial);

		assertThat(this.repository.findById(customer.getId()).orElseThrow().getName()).isEqualTo("ACME-renamed");
		assertThat(childCount()).isEqualTo(1);
		assertThat(this.repository.findById(customer.getId()).orElseThrow().getOrders().get(0).getId())
			.isEqualTo(orderId);
	}

	@Test
	void emptyCollectionDeletesEveryChildRow() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2).addOrder("显示器", 1);
		this.repository.save(customer);

		DemoCustomer loaded = this.repository.findById(customer.getId()).orElseThrow();
		loaded.getOrders().clear();
		this.repository.save(loaded);

		assertThat(childCount()).isZero();
		assertThat(this.repository.findById(customer.getId()).orElseThrow().getOrders()).isEmpty();
	}

	@Test
	void deleteByIdRemovesChildRowsFirst() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2).addOrder("显示器", 1);
		this.repository.save(customer);
		assertThat(childCount()).isEqualTo(2);

		this.repository.deleteById(customer.getId());

		assertThat(childCount()).isZero();
		assertThat(this.repository.findById(customer.getId())).isEmpty();
	}

	@Test
	void deleteAllClearsChildTableThroughSubquery() {
		DemoCustomer first = new DemoCustomer();
		first.setName("ACME");
		first.addOrder("键盘", 2);
		DemoCustomer second = new DemoCustomer();
		second.setName("UMBRELLA");
		second.addOrder("显示器", 1);
		this.repository.saveAll(List.of(first, second));
		assertThat(childCount()).isEqualTo(2);

		this.repository.deleteAll();

		assertThat(childCount()).isZero();
		assertThat(this.repository.count()).isZero();
	}

	@Test
	void failedChildInsertRollsBackRootAndChildren() {
		DemoCustomer customer = new DemoCustomer();
		customer.setName("ACME");
		customer.addOrder("键盘", 2);
		this.repository.save(customer);
		Long orderId = customer.getOrders().get(0).getId();

		DemoCustomer broken = this.repository.findById(customer.getId()).orElseThrow();
		broken.setName("ACME-broken");
		// item_name 在库里是 NOT NULL：子行插到一半失败，整条聚合必须回滚
		broken.getOrders().get(0).setItemName(null);

		assertThatThrownBy(() -> this.repository.save(broken)).isInstanceOf(AutumnJdbc.SqlException.class);

		DemoCustomer reloaded = this.repository.findById(customer.getId()).orElseThrow();
		assertThat(reloaded.getName()).isEqualTo("ACME");
		assertThat(reloaded.getOrders()).hasSize(1);
		assertThat(reloaded.getOrders().get(0).getId()).isEqualTo(orderId);
		assertThat(reloaded.getOrders().get(0).getItemName()).isEqualTo("键盘");
	}

	private long childCount() {
		Long count = this.jdbc.queryForObject("SELECT COUNT(*) FROM demo_customer_order", Long.class);
		return (count == null) ? 0L : count;
	}

	private List<String> itemNamesOf(Long customerId) {
		return this.jdbc.queryForList(
				"SELECT item_name FROM demo_customer_order WHERE customer_id = ? ORDER BY id", String.class, customerId);
	}
}
