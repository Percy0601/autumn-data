package xyz.wewin.autumn.data.using.demo.repository;

import xyz.wewin.autumn.data.jdbc.annotation.AutumnRepository;
import xyz.wewin.autumn.data.jdbc.repository.CrudRepository;
import xyz.wewin.autumn.data.using.demo.entity.DemoCustomer;

/**
 * 聚合仓储示例：只有聚合根有仓储，子实体（订单）没有自己的仓储。
 *
 * <p>{@code save} / {@code deleteById} / {@code deleteAll} 都按聚合语义生成：根行与子行在同一事务里写，
 * 保存已存在的聚合时子行整批删后重插，删根行前先删子行。</p>
 */
@AutumnRepository
public interface DemoCustomerRepository extends CrudRepository<DemoCustomer, Long> {
}
