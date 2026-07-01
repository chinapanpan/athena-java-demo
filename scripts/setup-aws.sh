#!/usr/bin/env bash
# 一键在 us-west-2 准备 Demo 所需的 AWS 资源：
#   1) 生成合成 Parquet 数据并上传 S3
#   2) 创建 Glue 数据库
#   3) 创建指向 S3 Parquet 的 Glue 外部表
# 依赖：aws cli、python3.12（含 pyarrow）
set -euo pipefail

REGION="${ATHENA_REGION:-us-west-2}"
DB="${ATHENA_DATABASE:-athena_java_demo}"
# 请通过环境变量 DATA_BUCKET 指定你自己的 S3 桶（us-west-2）
DATA_BUCKET="${DATA_BUCKET:-your-data-bucket}"
DATA_PREFIX="${DATA_PREFIX:-athena-java-demo/transactions}"
DATA_S3="s3://${DATA_BUCKET}/${DATA_PREFIX}/"

if [[ "${DATA_BUCKET}" == "your-data-bucket" ]]; then
  echo "错误：请先设置 DATA_BUCKET 环境变量为你自己的 S3 桶名，例如 export DATA_BUCKET=my-bucket" >&2
  exit 2
fi

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "${ROOT_DIR}"

echo ">> [1/3] 生成并上传 Parquet 数据到 ${DATA_S3}"
python3.12 -m venv .venv 2>/dev/null || true
# shellcheck disable=SC1091
source .venv/bin/activate
pip install -q --upgrade pip pyarrow
python scripts/gen_data.py
aws s3 cp data/transactions/transactions.parquet "${DATA_S3}" --region "${REGION}"

echo ">> [2/3] 创建 Glue 数据库 ${DB}"
aws glue create-database --region "${REGION}" \
  --database-input "{\"Name\":\"${DB}\",\"Description\":\"Athena JDBC Java demo database\"}" \
  2>/dev/null || echo "   数据库已存在，跳过"

echo ">> [3/3] 创建 Glue 外部表 transactions（指向 ${DATA_S3}）"
# 用当前的数据位置动态生成表定义
TABLE_JSON="$(mktemp)"
sed "s#s3://your-data-bucket/athena-java-demo/transactions/#${DATA_S3}#" scripts/glue_table.json > "${TABLE_JSON}"
aws glue create-table --region "${REGION}" --database-name "${DB}" \
  --table-input "file://${TABLE_JSON}" \
  2>/dev/null || echo "   表已存在，跳过"
rm -f "${TABLE_JSON}"

echo ">> 完成。可用如下命令验证："
echo "   aws glue get-table --region ${REGION} --database-name ${DB} --name transactions"
