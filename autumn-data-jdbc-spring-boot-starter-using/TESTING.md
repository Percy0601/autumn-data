# 聚合保存 / 级联查询：运行与请求测试手册

本模块的静态仓储线提供了一套「聚合根 + 子实体」的完整示例，覆盖 **级联保存、级联查询、级联更新、级联删除**，语义对齐 Spring Data JDBC。

| 角色 | 文件 |
| --- | --- |
| 聚合根 | `src/main/java/.../demo/entity/DemoCustomer.java`（`@OneToMany @JoinColumn(name = "customer_id")`） |
| 子实体 | `src/main/java/.../demo/entity/DemoCustomerOrder.java` |
| 仓储 | `src/main/java/.../demo/repository/DemoCustomerRepository.java`（只有聚合根有仓储） |
| HTTP 入口 | `src/main/java/.../demo/controller/DemoCustomerController.java`（`/customers/*`） |
| 建表脚本 | `sql/demo-customer-schema.sql`；测试库 `src/test/resources/test-schema.sql` |
| 端到端测试 | `src/test/java/.../using/AggregateCascadeTest.java`、`DemoCustomerControllerTest.java` |

下面两种运行方式任选其一：**方式一**零外部依赖，一条命令跑完；**方式二**给出可直接复制的 `curl` 清单。

---

## 方式一：JUnit 端到端测试（推荐，无需启动 H2 服务）

测试用 H2 内存库，直接跑：

```bash
cd /Users/mac/work/project/autumn-data
./mvnw -B -pl autumn-data-jdbc-spring-boot-starter-using -Dtest=AggregateCascadeTest,DemoCustomerControllerTest test
```

只跑单个用例：

```bash
./mvnw -B -pl autumn-data-jdbc-spring-boot-starter-using \
  -Dtest=AggregateCascadeTest#insertAggregateWritesRootAndEveryChildRow test
```

| 测试类 | 用例 | 验证点 |
| --- | --- | --- |
| `AggregateCascadeTest` | `insertAggregateWritesRootAndEveryChildRow` | **级联保存**：`INSERT` 根 → 回填主键 → 逐条 `INSERT` 子行，回填子行外键和主键 |
| | `updateAggregateReplacesAllChildRowsButKeepsTheirIds` | **级联查询 + 更新**：`findById` 第二条语句按外键装配 `orders`；再 `save` 按外键删子行后整批重插，保留行主键不变 |
| | `nullCollectionLeavesChildRowsUntouched` | `orders == null` 不动子行 |
| | `emptyCollectionDeletesEveryChildRow` | `orders == []` 删光子行 |
| | `deleteByIdRemovesChildRowsFirst` | **级联删除**：先删子行再删根行 |
| | `deleteAllClearsChildTableThroughSubquery` | 整表清空：子表用 `WHERE customer_id IN (SELECT id FROM demo_customer)` 框定 |
| | `failedChildInsertRollsBackRootAndChildren` | 子行插入失败 → `inTransaction` 整条聚合回滚 |
| `DemoCustomerControllerTest` | `wireReportsCompiledImplementation` | 实现类是 `DemoCustomerRepositoryImpl`（编译期产物，不是代理） |
| | `postAggregateThenGetLoadsChildren` | **HTTP 级联保存 + 级联查询** |
| | `saveActionCreatesAndUpdatesAggregate` | `POST /customers/save` 新建与带 id 更新 |
| | `updateActionReplacesChildrenAndRequiresId` | `POST /customers/update` 更新与缺 id 返回 400 |
| | `putReplacesChildRowsAndKeepsTheirIds` | HTTP 更新时带回 `orders[].id` 保留主键 |
| | `putWithExplicitNullOrdersLeavesChildrenUntouched` | HTTP 显式 `"orders": null` 不动子行 |
| | `deleteByIdRemovesChildrenFirst` | HTTP 级联删除 + 404 + 子表为空 |

---

## 方式二：启动应用 + curl 请求

默认数据源是 `jdbc:h2:tcp://localhost:9092/autumn_data`，**先起 H2 TCP 服务**（工程根目录下）：

```bash
cd /Users/mac/work/project/autumn-data
./scripts/start-h2.sh
```

若脚本提示找不到 `$H2_HOME/bin/h2-*.jar`，可用本地 Maven 仓库里的 H2 jar 直接起：

```bash
java -cp "$HOME/.m2/repository/com/h2database/h2/2.5.252/h2-2.5.252.jar" \
  org.h2.tools.Server -tcp -tcpPort 9092 -ifNotExists -baseDir /tmp/autumn-h2
```

再启动示例应用（**工作目录必须是模块目录**，因为建表脚本配置为 `file:./sql/`）：

```bash
cd /Users/mac/work/project/autumn-data/autumn-data-jdbc-spring-boot-starter-using
/Users/mac/work/project/autumn-data/mvnw -B spring-boot:run
```

启动日志出现 `Started UsingApplication` 后执行下面的请求。

端点一览（按动作命名）：

| 请求 | 用途 |
| --- | --- |
| `GET /customers/wire` | 编译期实现类名自检 |
| `GET /customers`、`GET /customers/{id}` | 级联查询（含子行装配） |
| `POST /customers/save` | 级联保存：`id` 为空新增，带 `id` 更新（对齐 `CrudRepository#save`） |
| `POST /customers/update` | 级联更新：请求体必须带 `id` |
| `DELETE /customers/{id}` | 级联删除 |

同时保留 REST 风格端点 `POST /customers`（新聚合）、`PUT /customers/{id}`（按路径主键更新），与上面的动作端点等价。

### 0. 接线自检

```bash
curl -sS http://localhost:8080/customers/wire
```

应返回 `"implementation":"...DemoCustomerRepositoryImpl"`、`"compileTimeGenerated":true`。

### 1. 级联保存（新聚合）

```bash
curl -sS -X POST http://localhost:8080/customers/save \
  -H 'Content-Type: application/json' \
  -d '{"name":"ACME","orders":[{"itemName":"键盘","quantity":2},{"itemName":"显示器","quantity":1}]}'
```

预期（根与子行主键均由库生成并回填，子行外键自动回填）：

```json
{"id":1,"name":"ACME","orders":[{"itemName":"键盘","quantity":2,"customerId":1,"id":1},{"itemName":"显示器","quantity":1,"customerId":1,"id":2}]}
```

下面命令里的 `1` 请替换成这里实际返回的根 `id`。

### 2. 级联查询（按主键 / 全表）

```bash
curl -sS http://localhost:8080/customers/1
curl -sS http://localhost:8080/customers
```

根行一条 `SELECT`，子行一条 `SELECT ... WHERE customer_id IN (?)` 装配 `orders`，不是 N+1，也不需要 `JOIN`。

### 3. 更新聚合（子行整批替换，带回 id 则主键不变）

```bash
curl -sS -X POST http://localhost:8080/customers/update \
  -H 'Content-Type: application/json' \
  -d '{"id":1,"name":"ACME-2","orders":[{"id":1,"itemName":"键盘","quantity":5},{"itemName":"鼠标","quantity":3}]}'
```

`orders` 里不带 `id` 的子行按新行插入；带 `id` 的子行显式主键重插，主键保持 `1`。**子行永不下发 `UPDATE`**——先按外键 `DELETE` 再整批 `INSERT`。不传 `id` 请求 `/customers/update` 会返回 `400`；若只是保存一个带 `id` 的聚合，也可以用 `POST /customers/save`。

### 4. 只改根字段，不动子行

```bash
curl -sS -X POST http://localhost:8080/customers/update \
  -H 'Content-Type: application/json' \
  -d '{"id":1,"name":"ACME-renamed","orders":null}'
```

> ⚠️ HTTP 与 Java API 的差异：`DemoCustomer.orders` 默认初始化为空列表，JSON 里**省略** `orders` 会被 Jackson 填成 `[]`（等于删光子行）。只想改根字段，必须显式传 `"orders": null`。

### 5. 清空子行（保留根行）

```bash
curl -sS -X POST http://localhost:8080/customers/update \
  -H 'Content-Type: application/json' \
  -d '{"id":1,"name":"ACME-empty","orders":[]}'
```

### 6. 级联删除

```bash
curl -sS -X DELETE http://localhost:8080/customers/1
curl -sS -o /dev/null -w '%{http_code}\n' http://localhost:8080/customers/1
```

先 `DELETE FROM demo_customer_order WHERE customer_id = ?`，再 `DELETE FROM demo_customer WHERE id = ?`，同一事务；第二次请求返回 `404`。

### 7. 事务回滚（可选验证）

给子行传空商品名（库里 `item_name NOT NULL`），第二次插入失败时整条聚合回滚，第一条子行和根行的修改都不会留下：

```bash
curl -sS -X POST http://localhost:8080/customers/update \
  -H 'Content-Type: application/json' \
  -d '{"id":1,"name":"ACME-broken","orders":[{"itemName":"键盘","quantity":5},{"itemName":null,"quantity":1}]}'
curl -sS http://localhost:8080/customers/1
```

---

## 查看编译期生成的 SQL

`DemoCustomerRepositoryImpl.java` 由 APT 在编译期生成，SQL 全部是 `private static final String` 常量：

```bash
sed -n '1,120p' target/generated-sources/annotations/xyz/wewin/autumn/data/using/demo/repository/DemoCustomerRepositoryImpl.java
```

关键语句：`SQL_ORDERS_INSERT` / `SQL_ORDERS_INSERT_WITH_ID` / `SQL_ORDERS_DELETE_BY_PARENT` / `SQL_ORDERS_DELETE_BY_PARENT_IDS` / `SQL_ORDERS_DELETE_ALL`，以及 `associateOrders(entity, replace)`、`saveBody()`、`deleteByIdBody()`。

---

## 备注

- 聚合的写全部包在 `AutumnJdbc.inTransaction(...)` 里；已在 Spring `@Transactional` 中时只加入既有事务，由最外层决定提交/回滚。
- `@ManyToOne` 不级联写，派生删除与 `@Query` 删除也不级联（语义由显式 SQL 决定）。
- 全模块跑 `./mvnw -B -pl autumn-data-jdbc-spring-boot-starter-using test` 时，`MetaDataControllerTest` 有 2 个与聚合无关的既有失败（多 Spring 上下文启动会覆盖 `MetaMapper` 静态门面绑定）；本页给出的定向测试命令与全部 curl 请求均不受影响。
