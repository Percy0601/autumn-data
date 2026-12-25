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

## 构建

```bash
./mvnw -B clean install          # 或本机 Maven（需 JDK 25）
```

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
- GraalVM Native Image：common 自带资源 / 反射配置，APT 为生成的仓储实现类写 `reflect-config.json`，Spring AOT hints 补齐 `meta-data-custom` 下的 XML / JSON、仓储清单与 XML `resultType` 类型

## 文档

- [动态表 CRUD 完整设计与 API](docs/meta-dynamic-crud.md)
- [完整 JSON / XML 示例](docs/examples/meta-data-custom)
- [Spring Data 派生查询规范](docs/spring-data-derived-query.md)
- [依赖分层实证对照](docs/dependency-layering.md)
- [MySQL / PostgreSQL 方言真实矩阵](docs/dialect-matrix.md)
- [变更记录（历史进度清单）](docs/CHANGELOG.md)
