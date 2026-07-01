#!/usr/bin/env python3.12
"""生成合成的电商交易 Parquet 数据集，用于 Athena JDBC Demo。

数据模拟一批订单交易记录，包含数值、字符串、时间戳、布尔等多种列类型，
便于在 Athena 中演示聚合、过滤、排序等常见查询。
"""
import os
import random
import datetime as dt

import pyarrow as pa
import pyarrow.parquet as pq

# 固定随机种子，保证数据可复现（对齐 planning-with-files 的可复现原则）
random.seed(42)

OUT_DIR = os.path.join(os.path.dirname(__file__), "..", "data", "transactions")
os.makedirs(OUT_DIR, exist_ok=True)

CATEGORIES = ["Electronics", "Books", "Clothing", "Home", "Toys", "Grocery"]
COUNTRIES = ["US", "CN", "JP", "DE", "GB", "SG", "KR"]
N_ROWS = 100_000

base_date = dt.datetime(2026, 1, 1, 0, 0, 0)

order_ids, user_ids, categories, countries = [], [], [], []
amounts, quantities, is_members, created_ats = [], [], [], []

for i in range(N_ROWS):
    order_ids.append(f"ORD-{i:08d}")
    user_ids.append(random.randint(1, 20_000))
    categories.append(random.choice(CATEGORIES))
    countries.append(random.choice(COUNTRIES))
    amounts.append(round(random.uniform(5.0, 2000.0), 2))
    quantities.append(random.randint(1, 10))
    is_members.append(random.random() < 0.4)
    # 在 180 天内随机分布的下单时间
    created_ats.append(base_date + dt.timedelta(seconds=random.randint(0, 180 * 86400)))

table = pa.table({
    "order_id": pa.array(order_ids, pa.string()),
    "user_id": pa.array(user_ids, pa.int64()),
    "category": pa.array(categories, pa.string()),
    "country": pa.array(countries, pa.string()),
    "amount": pa.array(amounts, pa.float64()),
    "quantity": pa.array(quantities, pa.int32()),
    "is_member": pa.array(is_members, pa.bool_()),
    "created_at": pa.array(created_ats, pa.timestamp("ms")),
})

# 写成单个 Parquet 文件（SNAPPY 压缩），简单直观，便于 Glue 表直接映射
out_file = os.path.join(OUT_DIR, "transactions.parquet")
pq.write_table(table, out_file, compression="snappy")

size_mb = os.path.getsize(out_file) / 1024 / 1024
print(f"已生成 {N_ROWS} 行 -> {out_file} ({size_mb:.2f} MB)")
print("Schema:")
print(table.schema)
