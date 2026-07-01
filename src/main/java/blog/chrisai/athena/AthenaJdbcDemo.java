package blog.chrisai.athena;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import com.amazon.athena.jdbc.AthenaDriver;

/**
 * Athena JDBC 3.x 示例主程序（JDK 21）。
 *
 * <p>演示如何通过 JDBC + AWS Athena 驱动查询 AWS Glue 中的表
 * （数据以 Parquet 格式存储在 S3 上），并重点测量“冷启动”性能：
 * <ul>
 *   <li>驱动 / 连接建立耗时</li>
 *   <li>首次查询（冷）耗时 —— 包含 Athena 引擎排队 + 计划 + 首次结果流拉取</li>
 *   <li>后续查询（热）耗时 —— 用于对比冷启动开销</li>
 * </ul>
 *
 * <p>所有可变参数通过环境变量或系统属性传入，默认值对应本 Demo 在 us-west-2 的实测环境。
 */
public class AthenaJdbcDemo {

    // ---- 可配置参数（环境变量优先，其次系统属性，最后默认值）----
    private static final String REGION =
            cfg("ATHENA_REGION", "us-west-2");
    private static final String WORKGROUP =
            cfg("ATHENA_WORKGROUP", "primary");
    private static final String CATALOG =
            cfg("ATHENA_CATALOG", "AwsDataCatalog");
    private static final String DATABASE =
            cfg("ATHENA_DATABASE", "athena_java_demo");
    // 查询结果输出位置：请通过环境变量 ATHENA_OUTPUT_LOCATION 传入你自己的 S3 桶，
    // 例如 export ATHENA_OUTPUT_LOCATION=s3://<your-athena-results-bucket>/athena-java-demo/
    private static final String OUTPUT_LOCATION =
            cfg("ATHENA_OUTPUT_LOCATION",
                "s3://<your-athena-results-bucket>/athena-java-demo/");

    public static void main(String[] args) throws SQLException {
        System.out.println("=== Athena JDBC Java Demo (JDK " + Runtime.version().feature() + ") ===");
        System.out.printf("Region=%s  Workgroup=%s  Database=%s%n", REGION, WORKGROUP, DATABASE);
        System.out.println("OutputLocation=" + OUTPUT_LOCATION);
        System.out.println();

        if (OUTPUT_LOCATION.contains("<your-")) {
            System.err.println("[错误] 请先设置环境变量 ATHENA_OUTPUT_LOCATION 指向你自己的 S3 结果桶，例如：");
            System.err.println("  export ATHENA_OUTPUT_LOCATION=s3://your-athena-results-bucket/athena-java-demo/");
            System.exit(2);
        }

        Properties props = new Properties();
        props.setProperty("Region", REGION);
        props.setProperty("Workgroup", WORKGROUP);
        props.setProperty("Catalog", CATALOG);
        props.setProperty("Database", DATABASE);
        props.setProperty("OutputLocation", OUTPUT_LOCATION);
        // 使用默认凭证链（EC2 实例角色 / 环境变量 / ~/.aws/credentials 等）
        props.setProperty("CredentialsProvider", "DefaultChain");
        props.setProperty("LogLevel", "WARN");

        // 待执行的示例查询：覆盖计数、聚合、过滤、排序等常见场景
        List<NamedQuery> queries = buildQueries();

        // 阶段 1：建立连接（测量驱动初始化 + 连接建立耗时）
        long tConnStart = System.nanoTime();
        AthenaDriver driver = new AthenaDriver();
        try (Connection conn = driver.connect("jdbc:athena://", props)) {
            long connMs = elapsedMs(tConnStart);
            System.out.printf("[连接] 驱动初始化 + 建立连接耗时: %d ms%n%n", connMs);

            List<Long> latencies = new ArrayList<>();

            // 阶段 2：逐条执行查询并计时。第一条即“冷启动”查询。
            for (int i = 0; i < queries.size(); i++) {
                NamedQuery q = queries.get(i);
                String tag = (i == 0) ? "冷启动/首次" : "热查询";
                long t0 = System.nanoTime();
                int rowCount = runQuery(conn, q, i == 0 || i == queries.size() - 1);
                long ms = elapsedMs(t0);
                latencies.add(ms);
                System.out.printf("[%s] #%d %-22s -> %d 行, 耗时 %d ms%n",
                        tag, i + 1, q.name(), rowCount, ms);
            }

            // 阶段 3：冷启动分析汇总
            printColdStartSummary(latencies);
        }
        System.out.println("\n=== Demo 完成 ===");
    }

    /** 执行单条查询；verbose=true 时打印结果集内容。返回行数。 */
    private static int runQuery(Connection conn, NamedQuery q, boolean verbose) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(q.sql())) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();

            if (verbose) {
                System.out.println("    --- " + q.name() + " 结果 ---");
                StringBuilder header = new StringBuilder("    ");
                for (int c = 1; c <= cols; c++) {
                    header.append(String.format("%-20s", meta.getColumnLabel(c)));
                }
                System.out.println(header);
            }

            int rows = 0;
            while (rs.next()) {
                rows++;
                if (verbose && rows <= 10) {
                    StringBuilder line = new StringBuilder("    ");
                    for (int c = 1; c <= cols; c++) {
                        line.append(String.format("%-20s", String.valueOf(rs.getString(c))));
                    }
                    System.out.println(line);
                }
            }
            if (verbose && rows > 10) {
                System.out.println("    ... (共 " + rows + " 行，仅显示前 10 行)");
            }
            return rows;
        }
    }

    private static void printColdStartSummary(List<Long> latencies) {
        if (latencies.isEmpty()) return;
        long cold = latencies.get(0);
        long warmSum = 0;
        int warmN = 0;
        long warmMin = Long.MAX_VALUE;
        for (int i = 1; i < latencies.size(); i++) {
            long v = latencies.get(i);
            warmSum += v;
            warmN++;
            warmMin = Math.min(warmMin, v);
        }
        System.out.println("\n=== 冷启动性能分析 ===");
        System.out.printf("首次查询（冷）耗时      : %d ms%n", cold);
        if (warmN > 0) {
            long warmAvg = warmSum / warmN;
            System.out.printf("后续查询（热）平均耗时  : %d ms (最快 %d ms, 样本 %d 条)%n",
                    warmAvg, warmMin, warmN);
            System.out.printf("冷启动额外开销（冷-热均）: %d ms%n", cold - warmAvg);
            if (warmAvg > 0) {
                System.out.printf("冷/热耗时比              : %.2fx%n", (double) cold / warmAvg);
            }
        }
    }

    private static List<NamedQuery> buildQueries() {
        List<NamedQuery> qs = new ArrayList<>();
        qs.add(new NamedQuery("总行数统计",
                "SELECT COUNT(*) AS total_rows FROM transactions"));
        qs.add(new NamedQuery("按品类聚合营收",
                "SELECT category, COUNT(*) AS orders, ROUND(SUM(amount), 2) AS revenue "
                        + "FROM transactions GROUP BY category ORDER BY revenue DESC"));
        qs.add(new NamedQuery("按国家会员占比",
                "SELECT country, COUNT(*) AS orders, "
                        + "ROUND(100.0 * SUM(CASE WHEN is_member THEN 1 ELSE 0 END) / COUNT(*), 2) AS member_pct "
                        + "FROM transactions GROUP BY country ORDER BY orders DESC"));
        qs.add(new NamedQuery("高额订单明细Top10",
                "SELECT order_id, category, country, amount, created_at "
                        + "FROM transactions ORDER BY amount DESC LIMIT 10"));
        return qs;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    /** 读取配置：环境变量 > 系统属性 > 默认值。 */
    private static String cfg(String key, String def) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) {
            v = System.getProperty(key);
        }
        return (v == null || v.isBlank()) ? def : v;
    }

    /** 命名查询：便于日志输出与结构化管理。 */
    private record NamedQuery(String name, String sql) {}
}
