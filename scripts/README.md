# 本地脚本

| 脚本 | 用途 |
| --- | --- |
| `start-h2.bat` / `start-h2.sh` | 本地 H2 服务启动（TCP + MySQL 兼容模式） |
| `stop-h2.bat` / `stop-h2.sh` | 本地 H2 服务停止 |
| `build-native.sh` | 构建 `autumn-data-using` 的 GraalVM native 镜像，顺带把 native-image 的 CPU 与内存管住（macOS / Linux） |
| `build-native.bat` | 同上，Windows 版：按物理内存算堆、按逻辑核数一半定并行（`cl.exe` 缺失会提示先跑 `vcvars64.bat`） |

## H2 服务

本地联调用的 H2 服务端启停脚本，Windows 与 Linux 各一套，逻辑一致：

| 平台 | 启动 | 停止 |
| --- | --- | --- |
| Windows | `start-h2.bat` | `stop-h2.bat` |
| Linux / macOS | `start-h2.sh` | `stop-h2.sh` |

## 脚本做了什么

1. 后台起一个 **H2 TCP 服务**（默认端口 9092），数据库文件落在 `$H2_HOME/data`，带 `-ifNotExists`，第一次连接不存在的库会自动建；
2. 起完之后按 `H2_DATABASES` 逐个**预置为 MySQL 兼容模式**：用带 `;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE` 的连接串打开一次，让标识符大小写行为一次性定下来；
3. 打印可直接粘贴的 JDBC URL；
4. 停止时先走 H2 自带的优雅关停（`-tcpShutdown`），失败再兜底杀进程。

## 「支持 MySQL」是指兼容模式，不是 MySQL 协议

H2 只提供 **TCP** 与 **PG** 两种服务端协议，没有 MySQL 线协议；它的 MySQL 兼容是**连接级参数** `MODE=MySQL`
（`SET MODE` 只对当次会话生效，不会写进库文件）。所以：

- 服务端只有一份，端口 9092；
- 客户端 URL 必须自己带 `MODE=MySQL`，脚本打印的 URL 与 `application.properties` 里的写法一致。

## 环境变量（都可选）

| 变量 | 说明 | 默认 |
| --- | --- | --- |
| `H2_HOME` | 安装目录（含 `bin/h2-*.jar`） | Windows `D:\opt\h2`；Linux `/opt/h2`；脚本自身所在目录若含 jar 则优先用它 |
| `H2_PORT` | TCP 端口 | `9092` |
| `H2_BASE_DIR` | 数据库文件目录 | `$H2_HOME/data` |
| `H2_ALLOW_OTHERS` | `1` = 允许其它主机连接 | `0`（仅本机） |
| `H2_PASSWORD` | 自动建库时用的 `sa` 口令 | 空 |
| `H2_TCP_PASSWORD` | `-tcpShutdown` 用的关停口令 | 自动生成，存 `$H2_HOME/h2.tcp-password` |
| `H2_DATABASES` | 需要预置成 MySQL 模式的库，逗号/空格分隔 | `autumn_data` |
| `JAVA_HOME` | JDK 11+（H2 2.x 要求） | 取 `PATH` 上的 `java` |

## 用法

Windows（脚本已随安装目录加入用户 `PATH`，可直接按名调用）：

```bat
start-h2.bat
start-h2.bat --status
start-h2.bat --foreground
stop-h2.bat
```

Linux：

```bash
./start-h2.sh
./start-h2.sh --status
./start-h2.sh --foreground
./stop-h2.sh
```

## 关于口令

- **关停口令**：H2 2.x 的 `-tcpShutdown` 要求与服务端管理库口令一致，没设 `-tcpPassword` 时服务端会用随机口令，
  远程关停必然失败（只能杀进程）。所以 `start-h2.sh/bat` 未显式给 `H2_TCP_PASSWORD` 时会生成一份写进
  `$H2_HOME/h2.tcp-password`，`stop-h2.sh/bat` 读同一份。
- **数据口令**：`H2_PASSWORD` 只在**建库那一次**生效（H2 把用户口令写进库文件），之后连接必须用同一口令。
  想按示例配置用 `sa/123456`，就带口令启动一次：`H2_PASSWORD=123456 H2_DATABASES=autumn_security start-h2.bat`。

## 与示例配置对应

`autumn-data-jdbc-spring-boot-starter-using` 的 `application.properties` 用的是：

```properties
spring.datasource.url=jdbc:h2:tcp://localhost:9092/autumn_security;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE
spring.datasource.username=sa
spring.datasource.password=123456
```

对应做法：先 `H2_PASSWORD=123456 H2_DATABASES="autumn_security autumn_report" start-h2.bat`（或 `.sh`）把库按
MySQL 模式建出来，再 `mvn spring-boot:run -Dspring-boot.run.profiles=demo`。
建库 SQL 见 [../db/README.md](../db/README.md)。

## GraalVM Native Image 构建（build-native.sh / build-native.bat）

`build-native.sh` 就是 README 里那条 `mvn -Pnative package -pl ... -am -DskipTests`，额外把 native-image
的两个资源开关提出来，避免笔记本被它吃满：

| 环境变量 | 默认 | 说明 |
| --- | --- | --- |
| `NATIVE_IMAGE_XMX` | `24g` | native-image 宿主 JVM 堆上限（`-J-Xmx`），大内存机器多给能少一轮 GC |
| `NATIVE_IMAGE_PARALLELISM` | `2` | native-image 并行线程数（`--parallelism`），不是 Maven 的 `-T` |
| `MODULE` | `autumn-data-jdbc-spring-boot-starter-using` | 要构建的模块 |
| `CHECK_ONLY` | `0` | `1` = 只探测 GraalVM / Maven / Xcode，不构建 |
| `FORCE_UPDATE` | `0` | `1` = Maven 加 `-U` |
| `RUN_AFTER` | `0` | `1` = 构建成功后前台运行镜像 |
| `GRAALVM_HOME` / `JAVA_HOME` | 自动探测 | 指向含 `bin/native-image` 的 JDK（macOS 上 bundle 根目录也行） |

```bash
./scripts/build-native.sh                                   # 24g 堆 + 2 线程
NATIVE_IMAGE_PARALLELISM=1 ./scripts/build-native.sh         # 更凉，更慢
NATIVE_IMAGE_XMX=12g ./scripts/build-native.sh               # 小内存机器
CHECK_ONLY=1 ./scripts/build-native.sh                       # 只查工具链
```

实测（macOS + GraalVM 25.0.1，2 线程 24g 堆）：native-image 本体 3 分 40 秒，峰值 RSS 约 4.8GB，
CPU 平均负载约 3.2（对比默认按 16 核铺满、全核 100% 的 90℃）；产物
`autumn-data-jdbc-spring-boot-starter-using/target/autumn-data-using` 约 105MB。

两个默认值写在 `autumn-data-jdbc-spring-boot-starter-using/pom.xml` 的
`native.image.xmx` / `native.image.parallelism`（16g / 4），脚本用 `-D` 覆盖；直接敲 mvn 也生效。
注意该模块自己写了 `buildArgs`，会整体覆盖 `pluginManagement` 里的同名配置，所以并行度必须写在该模块里。

### Windows（build-native.bat）

`build-native.bat` 做同一件事，但堆与并行度是**按机器算出来的**，不用改脚本：

| 机器 | 堆（`-Xmx`） | 并行（`--parallelism`） |
| --- | --- | --- |
| 16 GB 内存 | 12g | 逻辑核数的一半（16 线程 → 8），最少 2 |
| 48 GB 内存 | 32g（36g 被 32g 上限截住） | 同上 |
| 8 GB 内存 | 6g | 同上 |

规则：堆 = 物理内存的 75%（PowerShell 读 `Win32_ComputerSystem`，读不到再退回 `wmic` 近似），
上限 32g、下限 4g；并行度 = `NUMBER_OF_PROCESSORS` 的一半，最少 2。两个值都能用
`NATIVE_IMAGE_XMX` / `NATIVE_IMAGE_PARALLELISM` 覆盖，嫌热就 `set NATIVE_IMAGE_PARALLELISM=2`。

```bat
scripts\build-native.bat                     :: 按机器自动算 12g / 32g 和并行度
scripts\build-native.bat --check-only        :: 只查 GraalVM / Maven / cl.exe
scripts\build-native.bat --run-after         :: 构建完直接跑起来
set NATIVE_IMAGE_PARALLELISM=2 & scripts\build-native.bat
```

Windows 侧额外注意：`native-image` 要 MSVC 工具链，脚本查不到 `cl.exe` 会提示先跑
`vcvars64.bat`（否则报 *Failed to automatically set up Windows build environment*）；
在非交互 shell 里自动探测只给 `cl.exe` 路径、不注入 `INCLUDE` / `LIB`，会卡在 `stdio.h: No such file or directory`。
产物是 `autumn-data-jdbc-spring-boot-starter-using\target\autumn-data-using.exe`。

运行镜像前先起 H2（`./scripts/start-h2.sh`），工作目录要在模块下，`target/sql` 由构建复制好：

```bash
cd autumn-data-jdbc-spring-boot-starter-using && ./target/autumn-data-using
```
