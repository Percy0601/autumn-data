# 方言真实矩阵（MySQL / PostgreSQL）

同一套动态层用例在**真实 MySQL** 与**真实 PostgreSQL** 上各跑一遍。

## 为什么单开一套

`MetaMapperDialectTest` 用 H2 的 `MODE=MySQL` / `MODE=PostgreSQL` 跑，只证明「方言产出的 SQL 在这两种语法环境里能被接受」。它证明不了下面这些**只有真库才成立**的东西，而这正是生产里最容易翻车的地方：

| 用例 | 真库才成立的原因 |
| --- | --- |
| `metadataSnapshotComesFromRealCatalog` | 自增、可空、`DECIMAL`/`TIMESTAMP` 的类型与精度来自 `DatabaseMetaData`，H2 的兼容模式报的是 H2 自己的元数据 |
| `saveBackfillsGeneratedKeyAndKeepsColumnTypes` | MySQL `AUTO_INCREMENT` 与 PostgreSQL `GENERATED ... AS IDENTITY` 拿回自增键的路径不同，`RETURN_GENERATED_KEYS` 行为也不同 |
| `updateWritesOnlyChangedColumns` | 变更集生成的 `UPDATE` 在真库上要过一次列类型校验 |
| `deleteFollowsLogicDeleteColumn` | 逻辑删除的过滤条件与 `deleted_flag` 落值要在真库上确认（行还在、只是读不到） |
| `criteriaCompilesToWhereThatRealDatabaseAccepts` | 条件树编译出的 `WHERE` 要过真库的解析器：`LIKE`、`IN`、`BETWEEN`、`IS NULL`、`and/or/not` 分组 |
| `pagingUsesDialectLimitSyntax` | MySQL 的 `LIMIT ?, ?`（offset 在前）与 PostgreSQL 的 `LIMIT ? OFFSET ?` 是两条不同语序 |
| `batchSaveWritesEveryRow` | 批量写入在真库上是真事务 + 真约束校验 |
| `generatedStatementsQuoteWithCurrentDialect` | 反引号与双引号的引用符号由真库方言决定 |

## 怎么跑

用例的连接参数**由外部给**，默认什么都不给时整套用例 skip（不是失败），所以常规 `mvn test` 完全不受影响。

### 参数

| 库 | 系统属性 | 环境变量 |
| --- | --- | --- |
| MySQL | `autumn.test.mysql.url` / `.user` / `.password` | `AUTUMN_TEST_MYSQL_URL` 等 |
| PostgreSQL | `autumn.test.postgres.url` / `.user` / `.password` | `AUTUMN_TEST_POSTGRES_URL` 等 |

### 本机用 Docker 起一个库

```bash
# MySQL 8.4
docker run -d --name autumn-mysql -p 3306:3306 \
  -e MYSQL_DATABASE=autumn -e MYSQL_USER=autumn -e MYSQL_PASSWORD=autumn -e MYSQL_ROOT_PASSWORD=root \
  mysql:8.4

# PostgreSQL 17
docker run -d --name autumn-postgres -p 5432:5432 \
  -e POSTGRES_DB=autumn -e POSTGRES_USER=autumn -e POSTGRES_PASSWORD=autumn \
  postgres:17
```

### 只跑某一个库的矩阵

```bash
mvn -B -pl autumn-data-meta-jdbc test -Dtest=MySqlMatrixTest \
  -Dautumn.test.mysql.url="jdbc:mysql://127.0.0.1:3306/autumn?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" \
  -Dautumn.test.mysql.user=autumn -Dautumn.test.mysql.password=autumn

mvn -B -pl autumn-data-meta-jdbc test -Dtest=PostgreSqlMatrixTest \
  -Dautumn.test.postgres.url=jdbc:postgresql://127.0.0.1:5432/autumn \
  -Dautumn.test.postgres.user=autumn -Dautumn.test.postgres.password=autumn
```

两个都给了参数时，`mvn test` 会把两套一起跑，跳过数为 0。

### CI

`.github/workflows/build.yml` 里 `mysql-matrix` / `postgres-matrix` 两个 job 各自起 service 容器（`mysql:8.4`、`postgres:17`），把同一个库的地址通过上面这组系统属性传给 Maven。参数缺失时用例 skip，所以**忘了配 service 的 job 会静默跳过而不是失败**——CI 里请确认日志中 `Tests run` 的 `Skipped` 为 0。

## 实测记录

Linux（Ubuntu，JDK 25 / Maven 3.9.12）连本机真库跑全模块，两套矩阵与其余用例同开：

| 环境 | MySQL | PostgreSQL | 结果 |
| --- | --- | --- | --- |
| Windows 11（本机开发） | 未连（只跑 H2） | 未连（只跑 H2） | 161 用例，0 失败，16 跳过（矩阵用例） |
| Linux + 真库 | 8.0.46 | 14.25 | 161 用例，0 失败，0 跳过 |

这一轮顺带暴露了一个既有缺陷：H2 / Oracle 的 `DatabaseMetaData` 回的表名是大写，而语句文件按
`{表名}.xml` 寻址，手写自定义 XML 在 Windows 上能读到、在 Linux 上读不到（文件系统大小写敏感）。
已改为「精确文件名取不到时按目录做一次不区分大小写的兜底」，详见 [CHANGELOG](CHANGELOG.md) 的未发布段。

## 约定

- 矩阵只用两个库都有的列类型（`BIGINT` / `VARCHAR` / `DECIMAL` / `INT` / 时间），不测单库独有类型；独有类型属于方言实现自己的单元测试。
- 表名带自增序号（`matrix_order_N`），用例之间不共享状态；`@AfterEach` 里 `DROP TABLE IF EXISTS`。
- 不引连接池：矩阵用驱动自带的 `MysqlDataSource` / `PGSimpleDataSource`，避免把池的行为混进方言结论。
- 表名与列名一律小写不带引号：PostgreSQL 会把未加引号的标识符折叠成小写，MySQL 在 Linux 上大小写敏感，小写是两边都能命中的写法。
