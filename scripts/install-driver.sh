#!/usr/bin/env bash
# 下载 AWS Athena JDBC 3.x 客户端驱动（uber jar）并安装到本地 Maven 仓库。
# 该驱动不在 Maven Central 上（Central 上的 com.amazonaws:athena-jdbc 是 Federation 连接器，非本驱动）。
set -euo pipefail

DRIVER_VERSION="${DRIVER_VERSION:-3.8.0}"
DRIVER_JAR="athena-jdbc-${DRIVER_VERSION}-with-dependencies.jar"
DRIVER_URL="https://downloads.athena.us-east-1.amazonaws.com/drivers/JDBC/${DRIVER_VERSION}/${DRIVER_JAR}"

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LIB_DIR="${ROOT_DIR}/libs"
mkdir -p "${LIB_DIR}"

if [[ ! -f "${LIB_DIR}/${DRIVER_JAR}" ]]; then
  echo ">> 下载 Athena JDBC ${DRIVER_VERSION} 驱动 ..."
  curl -sSL -o "${LIB_DIR}/${DRIVER_JAR}" "${DRIVER_URL}"
else
  echo ">> 已存在驱动文件，跳过下载：${LIB_DIR}/${DRIVER_JAR}"
fi

echo ">> 安装驱动到本地 Maven 仓库 ..."
mvn install:install-file \
  -Dfile="${LIB_DIR}/${DRIVER_JAR}" \
  -DgroupId=com.amazon.athena.jdbc \
  -DartifactId=athena-jdbc \
  -Dversion="${DRIVER_VERSION}" \
  -Dpackaging=jar

echo ">> 完成。现在可以运行： mvn clean package"
