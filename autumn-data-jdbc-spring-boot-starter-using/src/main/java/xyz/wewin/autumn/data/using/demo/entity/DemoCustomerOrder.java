package xyz.wewin.autumn.data.using.demo.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 聚合内子实体示例：订单。只在 {@link DemoCustomer} 的集合里存在，没有自己的仓储。
 *
 * <p>子行由框架整体托管：保存父聚合时按外键删掉再重插，因此这里不需要 {@code version}、
 * 也不会有单独的子行 {@code UPDATE}。</p>
 */
@Entity
@Table(name = "demo_customer_order")
public class DemoCustomerOrder {

	@Id
	@GeneratedValue
	private Long id;

	/** 指回父表主键的外键列，同时暴露成字段，便于业务侧按客户聚合前先做校验。 */
	@Column(name = "customer_id")
	private Long customerId;

	/** 商品名，库里 {@code NOT NULL}：留空会触发插入失败，用来验证级联写的事务回滚。 */
	@Column(name = "item_name")
	private String itemName;

	private Integer quantity;

	public DemoCustomerOrder() {
	}

	public DemoCustomerOrder(String itemName, Integer quantity) {
		this.itemName = itemName;
		this.quantity = quantity;
	}

	public Long getId() {
		return this.id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public Long getCustomerId() {
		return this.customerId;
	}

	public void setCustomerId(Long customerId) {
		this.customerId = customerId;
	}

	public String getItemName() {
		return this.itemName;
	}

	public void setItemName(String itemName) {
		this.itemName = itemName;
	}

	public Integer getQuantity() {
		return this.quantity;
	}

	public void setQuantity(Integer quantity) {
		this.quantity = quantity;
	}
}
