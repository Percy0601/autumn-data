# autumn-data

Autumn 数据访问层：**编译期静态仓储**（`autumn-data-jdbc`）+ **运行期动态表 CRUD**（`autumn-data-meta-jdbc`），共用 `autumn-data-common` 的方言与 MyBatis 式 XML AST。核心不依赖 Spring 运行期，Spring 只在 starter。

## 模块规划

| 模块 | 定位 |
| --- | --- |
| `autumn-data-common` | 方言抽象、多池注册表 `MetaDataSource`、XML AST、`MetaClass` 元模型；纯 JDK。 |
| `autumn-data-jdbc` | 零反射 JDBC 仓储核心：Spring Data 注解风格，运行期零 Spring 依赖。 |
| `autumn-data-jdbc-compiler` | JSR-269 处理器：SQL 编译期内联为生成类常量，解析不了的方法在声明处报错。 |
| `autumn-data-jdbc-spring-boot-starter` | 唯一使用方入口：自动配置仓储与连接源，融入 `@Transactional`。 |
| `autumn-data-jdbc-spring-boot-starter-using` | 使用方示例（不发布）：动态表 HTTP 端点 + Spring Boot 集成用例。 |
| `autumn-data-meta-jdbc` | 运行期动态表 CRUD：统一 `MetaClass` + 有界 LRU 缓存，低代码平台基座。 |
| `autumn-data-benchmark` | 映射性能对照（[README](autumn-data-benchmark/README.md)）。 |

**两条线职责分明**：静态线在编译期生成实现、运行期零反射；动态线的表是运行期设计出来的，一切「首次访问才解析 + 有界弹性缓存」。只共用 common 的方言 / XML AST / `SqlBuild`。

## 快速开始

**1.0.0-RELEASE 已发布至 Maven Central**（`xyz.we-win.autumn`），要求 JDK 25+。

使用方只引 starter，配 `spring.datasource.*` 即可。推荐先 import 一次 BOM，各模块都不用再写版本号：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>xyz.we-win.autumn</groupId>
            <artifactId>autumn-data-bom</artifactId>
            <version>1.0.0-RELEASE</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>xyz.we-win.autumn</groupId>
        <artifactId>autumn-data-jdbc-spring-boot-starter</artifactId>
    </dependency>
</dependencies>
```

```xml
<!-- 0.1.0 起 starter 自带 JSR-269 处理器（autumn-data-jdbc-compiler），不用配 annotationProcessorPaths；
     JDK 23+ 默认关闭注解处理，这一行负责打开它，否则 @AutumnRepository 的代码生成不会发生。 -->
<properties>
    <maven.compiler.proc>full</maven.compiler.proc>
</properties>
```

实体沿用 JPA 注解（`@Entity` / `@Table` / `@Column` / `@Id`、`@OneToMany` 等），`jakarta.persistence-api` 已由 starter 传递引入，不用单独声明。

静态仓储：

```java
@AutumnRepository
public interface OrderRepository extends CrudRepository<Order, Long> {
    List<Order> findByStatus(int status);
}
```

接口不写实现：处理器在编译期生成 `OrderRepositoryImpl`（SQL 全部内联成 `private static final String` 常量、行映射是直接 `rs.getXxx` + setter 调用），并在 `META-INF/autumn-data/repositories` 登记，starter 的 `RepositoryRegistrar` 启动时把它注册成 Bean，构造器直接注入即可。方法名写错列、参数个数对不上都是编译期报错。完整可跑示例见 [AutumnDataController](autumn-data-jdbc-spring-boot-starter-using/src/main/java/xyz/wewin/autumn/data/using/demo/controller/AutumnDataController.java)（CRUD、派生查询、派生排序 + 分页、`@Query` 的 VO 投影与写操作），`GET /products/wire` 直接回实现类名，用来确认拿到的不是代理。

## 聚合保存与级联删除

聚合边界由 `@OneToMany` 决定：一个聚合根加上它的子实体，一次 `save` 整条写、一次 `delete` 整条删，语义与 Spring Data JDBC 一致（子行不派发 `UPDATE`，改动靠「整批删掉再重插」生效）。

| 操作 | 生成的 SQL 序列 |
| --- | --- |
| `save` 新聚合 | `INSERT` 根 → 回填主键 → 每个子行一条 `INSERT` |
| `save` 已存在聚合 | `UPDATE` 根 → `DELETE FROM 子表 WHERE fk = ?` → 子行全部重新 `INSERT` |
| `deleteById` / `delete` | `DELETE FROM 子表 WHERE fk = ?` → `DELETE FROM 根表 WHERE id = ?` |
| `deleteAllById` / `deleteAll(实体列表)` | 子表、根表各一条 `IN` |
| `deleteAll()` | `DELETE FROM 子表 WHERE fk IN (SELECT 主键 FROM 根表)` → `DELETE FROM 根表` |

几条硬约定：

- **子行永不下发 `UPDATE`**：子表上的触发器、`DEFAULT`、审计列会在重插时重走一遍，业务侧要知道这个代价；子行主键沿用集合里带回的值（显式主键插入），不会因为重插而漂移。
- **集合为 `null` ≠ 空集合**：`null` 表示本次保存不涉及子行（一行都不动），空集合才是「删光」。半装配的实体不会误删数据，与「改过的列才进 UPDATE」的变更集语义一致。
- **`fetch = LAZY` 的集合既不装配、也不参与写**：读不到的东西不会被写回去，避免「读—改—存」把子行整批删空。只有一对多、且 eager 的集合才是写侧级联的范围。
- **整条聚合在一个事务里**：`AutumnJdbc.inTransaction` 自己 `begin/commit/rollback`；已在 Spring `@Transactional` 或外层 `Autumn.begin()` 里时只是加入既有事务，不会提前提交。
- **`@ManyToOne` 不级联写**：父表上的外键列照常写，对方聚合要自己 `save`（跨聚合就是跨聚合）。
- **派生删除与 `@Query` 删除不级联**：那两条是显式 SQL，语义由语句本身决定——与 Spring Data JDBC 对自定义查询的处理一致。
- 子表最好**不要**再挂 `ON DELETE CASCADE` 之外的第二套级联（触发器、外键级联都可留作兜底），级联删子行由框架发 `DELETE`，换库行为一致。

可跑验证见 [AggregateCascadeTest](autumn-data-jdbc-spring-boot-starter-using/src/test/java/xyz/wewin/autumn/data/using/AggregateCascadeTest.java)（新聚合插入、更新整批替换、`null` 集合不动子行、空集合删光、删根级联、整表清空、子行插入失败整条聚合回滚）。

动态表 CRUD（表可以运行期才建，建完不重启直接读写）：

```java
MetaClass order = MetaMapper.defaultClient().newEntity("form_order");
order.set("order_no", "A001");
order.set("amount", "12.50");
MetaMapper.save(order);                                   // 赋过值的列才进 INSERT，自增主键回填

MetaClass row = MetaMapper.findById("form_order", 1L).orElseThrow();
BigDecimal amount = row.getBigDecimal("amount");           // 类型化读取，不是 Map.get 再猜
String javaType = row.property("amount").getType();        // 属性上带字段类型描述

MetaClass params = new MetaClass();
params.set("status", 1);
Page<MetaClass> page = MetaMapper.findPage("form_order", params, Pageable.of(0, 20));

MetaMapper.of("read-pool", "erp").findList("form_order", params);  // 池决定连接，命名空间决定语句文件

// 条件构造器（MyBatis-Plus Wrapper 风格）：比较 / 模糊 / IN / 区间 / 判空 / and-or-not 分组 / 排序
MetaCriteria criteria = new MetaCriteria()
        .ge("qty", 2)
        .and(w -> w.like("name", "张").or().gt("amount", 10))
        .not(w -> w.isNull("created_at"))
        .orderByDesc("qty");
Page<MetaClass> found = MetaMapper.findPage("meta_student", criteria, Pageable.of(0, 20));
```

完整 API 与语义见 [docs/meta-dynamic-crud.md](docs/meta-dynamic-crud.md)、[docs/spring-data-derived-query.md](docs/spring-data-derived-query.md)。

## 动态表 CRUD 要点

- **实体默认统一是 common 的 `MetaClass`**：每行一份属性列表，属性上带 Java / JDBC 类型、主键、自增；普通动态表不跑运行期 javac、不生成子类、不做反射代理，Native Image / JRE 都能跑。`entityType(table)` 恒为 `MetaClass.class`；只有 XML 显式声明 Java 类 `resultType` 时才走反射映射。
- **一份 JSON 就是一个类定义，按包路径寻址**：框架运行时生成的类定义落在 `meta-data/class/{包路径}/{表名}.json`，使用方手写定义在 `meta-data-custom/class/{包路径}/{表名}.json`（手写优先，兼容同目录下扁平的 `{表名}.json`）；全称 = `namespace.name`（如 `PUBLIC.DEMO_ORDER`），文件路径按标准 Java 包约定把点换成目录。定义优先，缺列由数据库补齐，读行时按 `properties[].type` 收口值。完整示例：[DEMO_ORDER.json](docs/examples/meta-data-custom/class/example-default/DEMO_ORDER.json)。
- **`resultType` 只接受全称，且 MetaClass 优先**：`resultType="PUBLIC.DEMO_ORDER"` 按定义返回 `MetaClass`，`resultType="com.acme.Order"` 反射映射成 Java 实例；同名同路径两者都存在时以 MetaClass 定义为准。简单名、`map`、`metaclass` 一律报错。普通 `selectList` 只接收 MetaClass 行，Java 类要用 `selectList(..., Order.class)` / `selectOne` / `selectPage` 的类型化重载。
- **SQL 只有一套语法、两张文件**：`meta-data/xml/{表名}.xml` 是框架运行时生成的七条默认语句（结构指纹变化整份重写），`meta-data-custom/xml/{表名}.xml` 是手写资产（框架只读），同 id 时自定义覆盖生成文件。**路径里没有数据源**：数据源只是连接（读写池 / 主从池连同一套库），目录只按命名空间分层——两个根结构同构，根下都是 `xml/` 与 `class/`，业务命名空间套在类型目录下（`xml/{命名空间}-default/`、`class/{命名空间}-default/`，默认命名空间扁平）。语法与静态线同一套 XML 方言：`#{}` 绑定、`${}` 标识符白名单、`<if>/<where>/<trim>/<foreach>/<choose>/<sql>/<include>/<resultMap>`，另有 `changed('col')`。完整示例：[DEMO_ORDER.xml](docs/examples/meta-data-custom/xml/example-default/DEMO_ORDER.xml)。
- **查询有两条路**：等值条件用参数实体 + XML `<if>`（赋了值的列才进 WHERE）；比较、模糊、IN、区间、判空、`and/or/not` 分组与排序用条件构造器 `MetaCriteria`（`eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull`、`and()/or()`、`and(w->…)/or(w->…)/not(w->…)`、`orderByAsc/orderByDesc`），编译成只含标识符与 `?` 的参数化 SELECT，列名按表结构校验（大小写不敏感，写错直接报错）并按方言加引号，表有逻辑删除列时自动追加过滤并把用户条件整体加括号；联表 / 函数 / 子查询仍写 `meta-data-custom/xml` 自定义语句。**写入 = 实体变更集**（显式置 NULL 与「这列没动」是两件事）；**删除语义由 XML 的 `delete` 语句决定**（有逻辑删除列默认逻辑删，否则物理删，可覆盖）。
- **缓存全部有界 LRU**：表快照 / 实体模型 / JSON 定义 / 语句 AST / 执行计划 / 池客户端各有上限；自研 `MetaCache` + `MetaLruCache` + `MetaCaches`，不引缓存库、不引 Spring 运行期。
- **单数据源是主路径**：无 Spring 时一行 `MetaMapper.install(dataSource)` 即可（不必给池起名），或 `MetaMapperEngine.of(dataSource)` 拿引擎；多池是退路，用 `MetaMapper.of(池, 命名空间)` 绑定句柄，不塞 ThreadLocal；连接池与事务沿用使用方的 Spring `DataSource`。

配置项：`autumn.data.meta.mapper.meta-directory`（系统生成根，默认 `meta-data`）、`autumn.data.meta.mapper.custom-directory`（用户自定义根，默认 `meta-data-custom`；两个根结构同构，都是 `xml/` + `class/`，框架只读自定义根且读优先级在前）、`generate-files`、`table-cache-size`、`statement-cache-size`、`default-list-limit`、`logic-delete-columns`。两条根链各自支持逗号分隔多个根与 `classpath:` 前缀、空串表示该链为空。读链遵循**约定优于配置**：不配置（值为各自默认名）时生成链走 `/opt/meta-data > 工程内 meta-data > classpath`、自定义链走 `/opt/meta-data-custom > 工程内 meta-data-custom > classpath`；显式配置多根就完全按声明顺序、不再追加约定项，自定义优先且不会被 `/opt` 压过；写文件只落生成链第一个可写目录根（`/opt` 可写时同样可写）。`MetaDirectories.of(...)` 与 `resolve(...)` 等价。多数据源接管开关 `autumn.data.meta.enabled=true`，额外池 `autumn.data.meta.pools.<名称>.*` 懒建 + 空闲回收，Spring 事务只绑默认池。详见 [docs/meta-dynamic-crud.md](docs/meta-dynamic-crud.md)。

## 事务与连接

- `AutumnJdbc` 的每个公开方法声明一次数据访问边界：嵌套调用只在最外层归还连接，分页的两条语句、批量各分块共用同一条连接。
- 复合写用 `AutumnJdbc.inTransaction(...)` 把多条语句收在一个事务里（聚合保存、级联删除都是它）；已在事务中时直接执行，由最外层提交/回滚。
- Spring 下 `SpringConnectionSource` 复用 `DataSourceUtils` 绑定的连接；事务边界由业务层 `@Transactional` / `TransactionTemplate` 提供。starter 在 Boot 的事务自动配置被排除时补一个 `JdbcTransactionManager` 兜底；已有任意 `TransactionManager` 时完全退让。
- 静态仓储与动态 `MetaMapper` 共用容器里的同一个 `Dialect` Bean，`autumn.data.jdbc.dialect` 对两条线同时生效；接管多池模式下默认池名以 `autumn.data.meta.default-pool-name` 为准。
- 无 Spring 时用 `Autumn.begin()/commit()/rollback()/close()`；同一个 `Autumn` 实例的多个仓储共享当前线程的连接源，显式事务不会被单次操作边界提前归还。
- 演示模块 `starter-using` 的 `MetaTransactionService`（独立 Bean，`@Transactional` 走代理）封装了单行 `save` 与批量 `saveAll`，控制器暴露 `POST /metadata/rows/batch`：请求体是行对象数组，整批写在一个事务里，任意一行失败整批回滚。`MetaDataControllerTest` 覆盖了直调与 HTTP 的提交/回滚；动态层 `MetaMapper` 与 `JdbcTemplate` 共用同一连接，同一事务内互相可见。

## 依赖策略

| 模块 | 运行时依赖 | 测试依赖 |
| --- | --- | --- |
| `autumn-data-common` | 纯 JDK + `HikariCP`（optional，不传递）+ `json-path` | H2、JUnit 5、Mockito |
| `autumn-data-jdbc` | `autumn-data-common`；只用 `java.sql` / `javax.sql`，零 Spring、零连接池实现、零 JPA 注解 | H2、JUnit 5 |
| `autumn-data-jdbc-spring-boot-starter` | 上面三个核心模块 + `spring-boot-starter-jdbc`（含 spring-jdbc / spring-tx / Hikari）+ `spring-boot-autoconfigure` | H2、spring-boot-test |
| `autumn-data-meta-jdbc` | `autumn-data-common`、`autumn-data-jdbc`；无 Hikari、无 javac、无模板引擎、无缓存库 | H2、JUnit 5 |
| `autumn-data-jdbc-compiler` | `autumn-data-common`、javac（编译期） | H2 |

对照实证（MyBatis / Spring Data / starter-jdbc）见 [docs/dependency-layering.md](docs/dependency-layering.md)。根 POM 的 `spring-boot-starter-parent` 仅作 BOM 与构建约定，不进发布产物依赖树。

## 运行示例

`autumn-data-jdbc-spring-boot-starter-using` 是可直接跑的使用方示例，保留的是动态表元数据端点：

```bash
./mvnw -B install -DskipTests    # 处理器按 GAV 从本地仓库解析，新环境必做
./mvnw spring-boot:run -pl autumn-data-jdbc-spring-boot-starter-using
curl http://localhost:8080/metadata/schema
curl 'http://localhost:8080/metadata/rows?qty=3&page=0&size=20'      # 等值条件查询：参数即等值条件
curl -X POST http://localhost:8080/metadata/rows/search \
     -H 'Content-Type: application/json' \
     -d '{"where":{"and":[{"field":"qty","op":"ge","value":2},{"or":[{"field":"name","op":"like","value":"张"},{"field":"amount","op":"gt","value":91}]}]},"orderBy":[{"field":"qty","desc":true}],"page":0,"size":10}'
curl -X POST http://localhost:8080/metadata/rows \
     -H 'Content-Type: application/json' -d '{"name":"王五","amount":12.30,"qty":1}'
curl -X POST http://localhost:8080/metadata/rows/batch \
     -H 'Content-Type: application/json' \
     -d '[{"name":"甲","amount":1.00,"qty":1},{"name":"乙","amount":2.00,"qty":2}]'  # 一个事务，任意一行失败整批回滚
curl -X PUT http://localhost:8080/metadata/rows/101 \
     -H 'Content-Type: application/json' -d '{"qty":9}'
curl http://localhost:8080/metadata/rows/1
```

`GET /metadata/rows?列=值` 只支持等值条件（每个查询参数一列，`table`/`page`/`size` 是控制键）。

`POST /metadata/rows/search` 接收 JSON 条件树，完整请求体格式（字段都可省略，空体等价于无条件分页）：

```json
{
  "table": "meta_student",
  "where": {
    "and": [
      { "field": "qty", "op": "ge", "value": 2 },
      { "or": [
          { "field": "name", "op": "like", "value": "张" },
          { "field": "amount", "op": "gt", "value": 91 }
      ]},
      { "not": { "field": "id", "op": "in", "value": [1, 2, 3] } }
    ]
  },
  "orderBy": [
    { "field": "qty", "desc": true }
  ],
  "page": 0,
  "size": 10
}
```

- `where`：条件节点。叶子是 `{"field","op","value"}`，`op` 缺省为 `eq`，支持 `eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull`；`in/notIn/between/notBetween` 的 `value` 传数组，`isNull/isNotNull` 不需要 `value`；分组为 `{"and":[…]}` / `{"or":[…]}` / `{"not":节点或数组}`，可任意嵌套；一个节点里 `field` 与分组键只能二选一，`and/or` 数组不能为空。
- `orderBy`：`[{"field":"qty","desc":true}]`，不传时按主键升序。
- `page` / `size`：页码（从 0 起）与每页行数，默认 0 / 20；`table` 默认 `meta_student`。

响应除分页字段外回显编译后的 `sql`（只含标识符与 `?`）与实参 `args`。新增按请求体里出现的列 INSERT，
更新按请求体里出现的列 UPDATE，没提的列保持库里原值；更复杂的联表 / 函数条件写在 `meta-data-custom/xml` 自定义语句里。

静态仓储线（有实体类、列在编译期定死）的入口是 `/products`，表 `demo_product` 由应用启动时幂等建好并灌三条种子
（模块下 `sql/demo-product-schema.sql` + `spring.sql.init`，按 `file:` 读，不进 jar / native 镜像），不需要先跑学生选课那套脚本：

```bash
curl http://localhost:8080/products/wire                          # 实现类名 + 是否编译期产物（不是 $Proxy）
curl http://localhost:8080/products                               # findAll，按主键顺序
curl 'http://localhost:8080/products/page?page=0&size=2'           # 分页 + 总数
curl http://localhost:8080/products/1                             # findById（无行回 404）
curl http://localhost:8080/products/by-sku/SKU-1002                # 派生查询 findBySku
curl http://localhost:8080/products/status/1                       # 派生查询 findByStatusOrderByPriceDesc
curl 'http://localhost:8080/products/status/1/page?page=0&size=1'  # 派生条件 + 排序 + 分页
curl 'http://localhost:8080/products/summaries?status=1'           # @Query + record VO，只查 sku/name/price
curl -X POST http://localhost:8080/products \
     -H 'Content-Type: application/json' -d '{"sku":"SKU-2001","name":"新品","price":88.80,"stock":3}'
curl -X PUT http://localhost:8080/products/3 \
     -H 'Content-Type: application/json' \
     -d '{"sku":"SKU-1003","name":"显示器支架 Pro","price":159.00,"stock":5,"status":1}'   # 整行覆盖
curl -X POST 'http://localhost:8080/products/1/stock?delta=-2'      # 一条 UPDATE 改库存
curl -X DELETE http://localhost:8080/products/by-sku/SKU-2001       # 派生删除，返回受影响行数
```

同一条表结构上，静态线与动态线可以并排验证：`/products/*` 走编译期 SQL，`/metadata/*` 走运行期解释的
XML 语句 / 条件构造器，两者共用容器里同一个 `Dialect`。

## 自定义资产模板

想加自己的 XML 语句或手写 MetaClass 定义时，不用从空白开始猜格式——示例模块把两份能直接复制的模板
随 classpath 发出来（同时被 `CustomTemplateAssetsTest` 守着，语法写坏会先在这里失败）：

| 资产 | 位置 | 说明 |
| --- | --- | --- |
| 手写语句 XML | [meta-data-custom/xml/example-default/DEMO_ORDER.xml](autumn-data-jdbc-spring-boot-starter-using/src/main/resources/meta-data-custom/xml/example-default/DEMO_ORDER.xml) | `#{}` / `${}`、`<if>/<where>/<trim>/<foreach>/<choose>/<sql>/<include>/<resultMap>`、`changed('col')`、覆盖同 id 默认语句的写法全在里面 |
| MetaClass 定义 JSON | [meta-data-custom/class/example-default/DEMO_ORDER.json](autumn-data-jdbc-spring-boot-starter-using/src/main/resources/meta-data-custom/class/example-default/DEMO_ORDER.json) | 一份 JSON = 一个类定义：`name`/`namespace`/`properties[].type|jdbcType|primaryKey|autoIncrement`，只写想改的键，其余以数据库为准 |

用法：

1. 复制到自己的自定义根（默认 `meta-data-custom`，classpath 下的 `meta-data-custom` 也行），把文件名改成目标表名；
2. 默认命名空间放 `xml/{表名}.xml`、`class/{包路径}/{表名}.json`；业务命名空间放到对应的 `{命名空间}-default/` 子目录；
3. 自定义文件框架只读不写，读优先级在生成的 `meta-data/` 之前；同 id 时自定义语句覆盖生成的默认七条；
4. 这两份模板本身是「语法示例」：`example-default` 命名空间 + `demo_order` 表只存在于测试脚本里，示例主应用不会调用它们。

### native 下脚本与自定义目录走文件系统，不进镜像

建表 / 种子脚本、手写语句 XML、MetaClass 定义都属于「会改的运行时资产」，没必要打进 jar 或 native 镜像：

- `spring.sql.init.schema-locations=file:./sql/demo-product-schema.sql` —— 脚本在模块的 `sql/` 目录，
  改 DDL 不用重编译，也不用给 native-image 登记资源；工作目录看不到 `sql/` 也不会挂：
  构建会把 `sql/` 复制一份到 `target/sql`（`mvn spring-boot:run`、`java -jar`、`./target/*.exe` 都能直接找到），
  万一还是缺，`SchemaScriptProvisioner` 会在容器 refresh 之前从模块目录（工作目录的上一级）补一份过去。
- 动态层的自定义根本来就走文件系统优先：`custom-directory` 约定链是
  `/opt/meta-data-custom` → 工程内 `meta-data-custom` → `classpath:meta-data-custom`，
  只有最后一档才依赖打包；native 下把目录放在工作目录旁（或 `/opt`）就能被读到。

这也把 native 的构建产物和运行期资产分开了：镜像是纯代码，脚本/语句定义随部署改。
实测框架侧 hint 已覆盖 `meta-data-custom/**`，所以 classpath 里那两份模板在 native 下也能被
`/metadata/custom/statements` 读到——把建表脚本外置不是「不登记就读不到」，而是为了让「改 DDL 不重编译」成立。
（Spring Framework 7 已移除 `@ImportRuntimeHints`；真要把自己的资源打进镜像，得在
`META-INF/spring/aot.factories` 里声明 `RuntimeHintsRegistrar` —— 本项目不需要。）

## 构建

```bash
./mvnw -B clean install          # 或本机 Maven（需 JDK 25）
```

Native Image（Windows 下需 VS C++ 生成工具；`-Pnative` 只影响显式加 profile 的构建）：

```bash
mvnw -Pnative package -pl autumn-data-jdbc-spring-boot-starter-using -am -DskipTests
cd autumn-data-jdbc-spring-boot-starter-using && ./target/autumn-data-using.exe   # target/sql 已由构建复制好
```

两条脚本命令更省事，顺手把 native-image 的堆与并行线程管住（macOS / Linux 默认 `-Xmx24g`、`--parallelism=2`；
Windows 按物理内存 75% 定堆、上限 32g，并行取逻辑核数一半；都能用 `NATIVE_IMAGE_XMX` /
`NATIVE_IMAGE_PARALLELISM` 覆盖，详见 [scripts/README.md](scripts/README.md)）：

```bash
./scripts/build-native.sh          # macOS / Linux
scripts\build-native.bat           # Windows（先跑 vcvars64.bat）
```

实测（Windows 11 + GraalVM 25.0.4.1.1，native-image 本体约 10 分钟）：镜像 101.8 MiB，
**冷启动 0.248 秒**；`/products/wire` 回的是编译期生成的 `ProductRepositoryImpl`（不是 `$Proxy`），
`/products` 派生查询与分页、`POST /products` 自增键回填、`@Query` 的 VO 投影与 UPDATE、
`/metadata/schema`、`/metadata/rows/{id}`、`/metadata/custom/statements` 全部 200。
即静态线零反射零代理、动态线运行期解释，两条线在同一个 native 进程里并存。

方言矩阵默认跳过，给了库地址才会连真库跑（不给参数时那 16 个用例计入 `Skipped`，构建照常成功）：

```bash
# MySQL
./mvnw -B -pl autumn-data-meta-jdbc test -Dtest=MySqlMatrixTest \
  -Dautumn.test.mysql.url="jdbc:mysql://127.0.0.1:3306/autumn?useSSL=false&allowPublicKeyRetrieval=true" \
  -Dautumn.test.mysql.user=autumn -Dautumn.test.mysql.password=autumn

# PostgreSQL
./mvnw -B -pl autumn-data-meta-jdbc test -Dtest=PostgreSqlMatrixTest \
  -Dautumn.test.postgres.url=jdbc:postgresql://127.0.0.1:5432/autumn \
  -Dautumn.test.postgres.user=autumn -Dautumn.test.postgres.password=autumn
```

## 技术栈

- Java 25，Spring Boot 4.2.1 父 POM（仅 BOM / 构建约定）；所有依赖版本统一在最外层 `pom.xml` 的 `<properties>` 维护，子模块不写依赖版本
- HikariCP 由 starter / 使用方提供，核心 JDBC 模块只依赖 `javax.sql.DataSource`
- MyBatis 式 XML 方言由 `autumn-data-common` 解析成同一棵 AST：静态实体编译期生成 Java，动态表运行期解释
- MySQL / MariaDB / TiDB / OceanBase、PostgreSQL、H2 / Default 方言：标识符引号、参数化分页、逻辑删除字面量按方言生成；**MySQL 与 PostgreSQL 另有连真库的方言矩阵**（自增键回填、驱动元数据、条件树、分页语序、逻辑删除、批量写入），见 [docs/dialect-matrix.md](docs/dialect-matrix.md)
- GraalVM Native Image：common 自带资源 / 反射配置，APT 为生成的仓储实现类写 `reflect-config.json`，Spring AOT hints 补齐 `meta-data-custom` 下的 XML / JSON、仓储清单与 XML `resultType` 类型；`-Pnative` 走 `process-aot` + `--no-fallback`，示例模块的静态线与动态线在 native 下都跑同一套端点（`/products/*` 与 `/metadata/*`）

## 文档

- [动态表 CRUD 完整设计与 API](docs/meta-dynamic-crud.md)
- [完整 JSON / XML 示例](docs/examples/meta-data-custom)
- [可复制的自定义资产模板](autumn-data-jdbc-spring-boot-starter-using/src/main/resources/meta-data-custom)
- [Spring Data 派生查询规范](docs/spring-data-derived-query.md)
- [依赖分层实证对照](docs/dependency-layering.md)
- [MySQL / PostgreSQL 方言真实矩阵](docs/dialect-matrix.md)
- [变更记录（历史进度清单）](docs/CHANGELOG.md)
