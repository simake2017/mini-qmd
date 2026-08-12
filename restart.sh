#!/bin/bash

# mini-qmd 重启脚本

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "=========================================="
echo "  mini-qmd 重启脚本"
echo "=========================================="
echo ""

# 停止所有服务
echo "步骤 1/2: 停止所有服务..."
"$SCRIPT_DIR/stop.sh"

sleep 2

# 启动所有服务
echo ""
echo "步骤 2/2: 启动所有服务..."
"$SCRIPT_DIR/start.sh" "$@"
