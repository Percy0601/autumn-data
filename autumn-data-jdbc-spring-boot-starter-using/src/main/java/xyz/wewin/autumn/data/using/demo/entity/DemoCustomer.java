package xyz.wewin.autumn.data.using.demo.entity;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

/**
 * 聚合根示例：客户 + 其订单是一个聚合，客户是根，订单是聚合内的子实体。
 *
 * <p>写侧语义与 Spring Data JDBC 对齐（由 {@code autumn-data-jdbc-compiler} 生成）：</p>
 * <ul>
 *   <li>新聚合：先 {@code INSERT demo_customer}，回填主键，再逐条 {@code INSERT demo_customer_order}；</li>
 *   <li>已存在的聚合：{@code UPDATE demo_customer} → 按 {@code customer_id} 删掉全部子行 → 整批重插；</li>
 *   <li>子行永不下发 {@code UPDATE}；集合为 {@code null} 表示本次不涉及子行（一行都不动），
 *       空集合才表示删光；</li>
 *   <li>删根行前先按外键删子行，与 Spring Data JDBC 的整聚合删除一致。</li>
 * </ul>
 *
 * <p>整条聚合的写在一个事务里（{@code AutumnJdbc#inTransaction}）：根与子行要么全成、要么全回滚。</p>
 */
@Entity
@Table(name = "demo_customer")
public class DemoCustomer {

	@Id
	@GeneratedValue
	private Long id;

	private String name;

	/** 一对多：子表外键列 {@code customer_id} 同时在子实体上以字段形式暴露。 */
	@OneToMany
	@JoinColumn(name = "customer_id")
	private List<DemoCustomerOrder> orders = new ArrayList<>();

	public Long getId() {
		return this.id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public String getName() {
		return this.name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public List<DemoCustomerOrder> getOrders() {
		return this.orders;
	}

	public void setOrders(List<DemoCustomerOrder> orders) {
		this.orders = orders;
	}

	/** 示例用：加一条订单，子行的 {@code customer_id} 由框架在保存时回填。 */
	public DemoCustomer addOrder(String itemName, int quantity) {
		this.orders.add(new DemoCustomerOrder(itemName, quantity));
		return this;
	}
}
