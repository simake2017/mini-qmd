#!/bin/bash

# mini-qmd 停止脚本

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_DIR="$SCRIPT_DIR/logs"

# 颜色定义
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

log_info() {
    echo -e "${GREEN}[INFO]${NC} $1"
}

log_warn() {
    echo -e "${YELLOW}[WARN]${NC} $1"
}

# 停止服务
stop_service() {
    local name=$1
    local pid_file="$LOG_DIR/$2.pid"
    local process_name=$3

    if [ -f "$pid_file" ]; then
        local pid=$(cat "$pid_file")
        if ps -p "$pid" > /dev/null 2>&1; then
            log_info "停止 $name (PID: $pid)..."
            kill "$pid"
            sleep 2

            # 检查是否还在运行
            if ps -p "$pid" > /dev/null 2>&1; then
                log_warn "$name 未响应，强制终止..."
                kill -9 "$pid"
            fi

            log_info "$name 已停止"
        else
            log_warn "$name 未在运行"
        fi
        rm -f "$pid_file"
    else
        # 尝试通过进程名查找
        if pgrep -f "$process_name" > /dev/null; then
            log_info "停止 $name..."
            pkill -f "$process_name"
            sleep 2
            log_info "$name 已停止"
        else
            log_warn "$name 未在运行"
        fi
    fi
}

# 停止端口服务
stop_port_service() {
    local name=$1
    local port=$2

    if lsof -i :"$port" > /dev/null 2>&1; then
        local pid=$(lsof -t -i :"$port")
        log_info "停止 $name (端口: $port, PID: $pid)..."
        kill "$pid"
        sleep 2

        if lsof -i :"$port" > /dev/null 2>&1; then
            log_warn "$name 未响应，强制终止..."
            kill -9 "$pid"
        fi

        log_info "$name 已停止"
    else
        log_warn "$name (端口 $port) 未在运行"
    fi
}

# 主函数
main() {
    echo "=========================================="
    echo "  mini-qmd 停止脚本"
    echo "=========================================="
    echo ""

    # 解析参数
    STOP_ALL=true
    STOP_CPP=false
    STOP_JAVA=false
    STOP_FRONTEND=false

    while [[ "$#" -gt 0 ]]; do
        case $1 in
            --cpp) STOP_ALL=false; STOP_CPP=true ;;
            --java) STOP_ALL=false; STOP_JAVA=true ;;
            --frontend) STOP_ALL=false; STOP_FRONTEND=true ;;
            --help)
                echo "用法: $0 [选项]"
                echo ""
                echo "选项:"
                echo "  --cpp       只停止 C++ daemon"
                echo "  --java      只停止 Java 后端"
                echo "  --frontend  只停止前端"
                echo "  (无参数)    停止所有服务"
                echo "  --help      显示帮助信息"
                exit 0
                ;;
            *)
                echo "未知参数: $1"
                exit 1
                ;;
        esac
        shift
    done

    if [ "$STOP_ALL" = true ] || [ "$STOP_FRONTEND" = true ]; then
        stop_port_service "前端" 5173
    fi

    if [ "$STOP_ALL" = true ] || [ "$STOP_JAVA" = true ]; then
        stop_port_service "Java 后端" 8182
    fi

    if [ "$STOP_ALL" = true ] || [ "$STOP_CPP" = true ]; then
        stop_service "C++ daemon" "cpp-daemon" "qmd-engine-server"
    fi

    echo ""
    log_info "停止完成"
    echo ""
}

main "$@"
