# Athena JDBC Java Demo (JDK 21)

通过 **Java 程序 + JDBC + AWS Athena 3.x 驱动**，查询 **AWS Glue** 中的表（数据以 **Parquet** 格式存储在 **S3**）的完整示例。项目使用 **Maven** 构建，已在 **us-west-2** 真实 AWS 环境中端到端验证，并对**冷启动性能**做了专门分析。

---

## 1. 架构与数据流

```
┌────────────────┐   JDBC (jdbc:athena://)   ┌──────────────┐
│  Java 21 程序   │ ────────────────────────▶ │  Amazon      │
│  Athena JDBC   │   SQL 查询                  │  Athena      │
│  3.8.0 驱动     │ ◀──────────────────────── │  (Presto/    │
└────────────────┘   结果经 S3 流式返回         │   Trino引擎)  │
                                              └──────┬───────┘
                                                     │ 读取元数据        │ 扫描数据
                                                     ▼                  ▼
                                            ┌──────────────┐   ┌──────────────────┐
                                            │  AWS Glue     │   │  S3 (Parquet)     │
                                            │  Data Catalog │   │  your-bucket/...  │
                                            │  库/表 元数据  │   │  transactions.pq  │
                                            └──────────────┘   └──────────────────┘
```

- **元数据**：Glue Data Catalog 中的库 `athena_java_demo` 与外部表 `transactions` 定义了表结构与 S3 数据位置。
- **数据**：一份合成的电商交易数据（10 万行）以 Parquet（SNAPPY 压缩，约 2.4 MB）存放在 S3。
- **查询**：Java 程序通过 Athena JDBC 3.x 驱动提交 SQL，Athena 读取 Glue 元数据、扫描 S3 上的 Parquet，并把结果集经 S3 以流式方式返回给驱动。

---

## 2. 环境要求

| 组件 | 版本 | 说明 |
|------|------|------|
| JDK | **21**（Amazon Corretto 21 已验证） | 驱动本身支持 Java 8+，本 Demo 按需求使用 JDK 21 |
| Maven | 3.8+ | 构建工具 |
| Python | 3.12（可选） | 仅用于生成合成 Parquet 数据 |
| AWS 凭证 | 默认凭证链 | EC2 实例角色 / 环境变量 / `~/.aws/credentials` 均可 |

**所需 IAM 权限**（关键）：
- `athena:StartQueryExecution` / `GetQueryExecution` / `GetQueryResults`
- **`athena:GetQueryResultsStream`**（JDBC/ODBC 流式返回结果专用，API 不直接暴露，务必授予）
- `glue:GetDatabase` / `GetTable` / `GetPartitions`
- 数据桶与结果桶的 `s3:GetObject` / `s3:PutObject` / `s3:ListBucket`
- **网络**：保持出站 **444 端口**开放（Athena 用于流式返回查询结果）

---

## 3. 关于 Athena JDBC 3.x 驱动（重要）

⚠️ **Maven Central 上的 `com.amazonaws:athena-jdbc` 是 Athena Federation（联邦查询）连接器，不是客户端 JDBC 驱动。** 本 Demo 需要的客户端驱动只能从 AWS 官方下载：

- 驱动类：`com.amazon.athena.jdbc.AthenaDriver`
- 连接 URL 前缀：`jdbc:athena://`
- Uber jar（含全部依赖，约 40MB）：
  `https://downloads.athena.us-east-1.amazonaws.com/drivers/JDBC/3.8.0/athena-jdbc-3.8.0-with-dependencies.jar`

本项目通过 `scripts/install-driver.sh` 下载该 jar 并 `mvn install:install-file` 安装到本地 Maven 仓库（GAV：`com.amazon.athena.jdbc:athena-jdbc:3.8.0`），再由 `pom.xml` 依赖。这样保证构建可复现，且不需要把 40MB 的二进制入 Git。

---

## 4. 快速开始

```bash
# 0) 使用 JDK 21
export JAVA_HOME=/usr/lib/jvm/java-21-amazon-corretto   # 按你的环境调整

# 1) 下载并安装 Athena JDBC 驱动到本地 Maven 仓库
bash scripts/install-driver.sh

# 2) （可选）在 AWS 侧准备数据 + Glue 库表（需先指定你自己的 S3 桶，us-west-2）
export DATA_BUCKET=your-data-bucket        # 换成你自己的桶名
bash scripts/setup-aws.sh

# 3) 构建
mvn clean package

# 4) 运行
java -jar target/athena-java-demo.jar
#   或： mvn exec:java
```

### 可配置参数（环境变量优先，其次 -D 系统属性，最后默认值）

| 变量 | 默认值 | 含义 |
|------|--------|------|
| `ATHENA_REGION` | `us-west-2` | AWS 区域 |
| `ATHENA_WORKGROUP` | `primary` | Athena 工作组 |
| `ATHENA_CATALOG` | `AwsDataCatalog` | 数据目录 |
| `ATHENA_DATABASE` | `athena_java_demo` | Glue 数据库 |
| `ATHENA_OUTPUT_LOCATION` | `s3://<your-athena-results-bucket>/athena-java-demo/`（**必填**） | 查询结果输出位置，需指向你自己的 S3 桶 |

例如查询其它库：`ATHENA_DATABASE=mydb java -jar target/athena-java-demo.jar`

---

## 5. 代码说明

核心类：[`AthenaJdbcDemo.java`](src/main/java/blog/chrisai/athena/AthenaJdbcDemo.java)

```java
Properties props = new Properties();
props.setProperty("Region", "us-west-2");
props.setProperty("Workgroup", "primary");
props.setProperty("Catalog", "AwsDataCatalog");
props.setProperty("Database", "athena_java_demo");
props.setProperty("OutputLocation", "s3://.../athena-java-demo/");
props.setProperty("CredentialsProvider", "DefaultChain"); // 默认凭证链

AthenaDriver driver = new AthenaDriver();
try (Connection conn = driver.connect("jdbc:athena://", props)) {
    try (Statement st = conn.createStatement();
         ResultSet rs = st.executeQuery("SELECT category, SUM(amount) ... ")) {
        while (rs.next()) { /* 读取结果 */ }
    }
}
```

程序执行三个阶段，并对每一步计时：
1. **建立连接**：`new AthenaDriver()` + `driver.connect(...)`，测量驱动初始化 + 建连耗时。
2. **逐条执行 4 个查询**：计数、按品类聚合营收、按国家会员占比、Top10 高额订单。第一条即“冷启动”查询。
3. **冷启动分析汇总**：对比首次（冷）查询与后续（热）查询的耗时。

设计要点：
- 用标准 `java.sql.*` 接口，仅在建立连接时引用 `AthenaDriver`，便于迁移。
- 所有参数支持环境变量/系统属性注入，便于换库换区域。
- 使用 `try-with-resources` 确保连接/语句/结果集正确释放。
- 通过 `System.nanoTime()` 分段计时，精确区分「驱动初始化开销」与「每查询开销」。

---

## 6. 端到端验证结果

**测试环境**：EC2（us-west-2）、Amazon Corretto 21、Athena JDBC 3.8.0、100k 行 Parquet（~2.4MB）。

真实运行输出（节选）：

```
=== Athena JDBC Java Demo (JDK 21) ===
Region=us-west-2  Workgroup=primary  Database=athena_java_demo

[连接] 驱动初始化 + 建立连接耗时: 1465 ms
[冷启动/首次] #1 总行数统计            -> 1 行, 耗时 894 ms   (total_rows=100000)
[热查询]     #2 按品类聚合营收         -> 6 行, 耗时 910 ms
[热查询]     #3 按国家会员占比         -> 7 行, 耗时 913 ms
[热查询]     #4 高额订单明细Top10      -> 10 行, 耗时 896 ms

=== 冷启动性能分析 ===
首次查询（冷）耗时      : 894 ms
后续查询（热）平均耗时  : 906 ms
冷/热耗时比              : 0.99x
```

`按品类聚合营收` 查询结果：

| category | orders | revenue |
|----------|--------|---------|
| Clothing | 16915 | 17,041,004 |
| Electronics | 16866 | 16,862,792 |
| Toys | 16659 | 16,732,323 |
| Grocery | 16673 | 16,674,447 |
| Books | 16560 | 16,511,914 |
| Home | 16327 | 16,365,746 |

---

## 7. 冷启动性能分析（重点）

多次运行（3 次）汇总：

| 指标 | Run 1 | Run 2 | Run 3 | 观察 |
|------|------:|------:|------:|------|
| **驱动初始化 + 建连** | 1877 ms | 1442 ms | 1460 ms | **主要冷启动开销（~1.4–1.9s）** |
| 首次查询（冷） | 896 ms | 888 ms | 907 ms | 稳定 ~900 ms |
| 热查询均值 | 893 ms | 956 ms | 1164 ms | ~900–1160 ms，有抖动 |
| 冷 / 热比 | 1.00x | 0.93x | 0.78x | 首查并不比后续慢 |
| JVM 进程总墙钟 | 8547 ms | 8288 ms | 8948 ms | 含 JVM 启动 + 4 次查询 |

### 关键结论

1. **真正的“冷启动”开销集中在 JDBC 驱动初始化 + 首次建立连接（约 1.5 秒），而不是第一条查询本身。**
   原因：uber jar 达 40MB，首次触发大量类加载、AWS SDK for Java v2 客户端构建、TLS 握手与凭证链初始化。

2. **每条 Athena 查询有一个较固定的 ~900ms 基础开销**，来自查询提交→排队→planning→执行→经 S3 流式返回结果的控制面往返，与本例的小数据量关系不大。**首查与后续查询耗时基本相同（冷/热比 ≈ 1），说明 Athena 引擎侧没有明显“预热”效应** —— 这与 Lambda 那种“首次慢、后续快”的冷启动模型不同。

3. 热查询偶发抖动（如 Run 3 的 1710ms）来自 Athena 服务端调度排队波动，非客户端问题。

### 优化建议

| 场景 | 建议 |
|------|------|
| 一次跑多条查询 | **复用同一个 `Connection`**，把一次性的 ~1.5s 驱动初始化成本摊薄到多条查询上 |
| 长驻服务 | 使用**连接池**（如 HikariCP），进程启动时预热连接 |
| 依赖冲突 / 想减小体积 | 改用官方 **lean jar**（分离依赖），按需裁剪，减少类加载量 |
| 极致启动延迟 | JVM 层面用 **AppCDS**（`-XX:+AutoCreateSharedArchive`）或 **GraalVM native-image** 压缩启动时间 |
| 降低每查询延迟 | 对固定小结果，考虑 Athena 查询结果重用（result reuse）/ 物化；大结果用列裁剪、分区裁剪减少扫描 |

---

## 8. 项目结构

```
athena-java-demo/
├── pom.xml                          # Maven 构建（Java 21 + shade fat jar）
├── README.md
├── src/main/java/blog/chrisai/athena/
│   └── AthenaJdbcDemo.java          # 主程序：连接 + 查询 + 冷启动计时
└── scripts/
    ├── install-driver.sh            # 下载并安装 Athena JDBC 3.x 驱动到本地 Maven 仓库
    ├── setup-aws.sh                 # 一键准备 S3 数据 + Glue 库表
    ├── gen_data.py                  # 生成合成 Parquet 数据（pyarrow）
    └── glue_table.json              # Glue 外部表定义
```

> 注：`libs/*.jar`（40MB 驱动）、`data/`（样本数据）、`target/` 不入库，通过脚本按需生成，见 `.gitignore`。

---

## 9. 数据集说明

合成电商交易表 `transactions`（10 万行）：

| 列 | 类型 | 说明 |
|----|------|------|
| order_id | string | 订单号 |
| user_id | bigint | 用户 ID |
| category | string | 品类（Electronics/Books/...） |
| country | string | 国家（US/CN/JP/...） |
| amount | double | 金额 |
| quantity | int | 数量 |
| is_member | boolean | 是否会员 |
| created_at | timestamp | 下单时间 |

由 `scripts/gen_data.py` 用固定随机种子生成（可复现），Parquet + SNAPPY 压缩后约 2.4MB。
