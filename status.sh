#!/bin/bash

# mini-qmd 状态检查脚本

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_DIR="$SCRIPT_DIR/logs"

# 颜色定义
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m'

log_info() {
    echo -e "${GREEN}[✓]${NC} $1"
}

log_warn() {
    echo -e "${YELLOW}[!]${NC} $1"
}

log_error() {
    echo -e "${RED}[✗]${NC} $1"
}

log_section() {
    echo -e "\n${BLUE}=== $1 ===${NC}"
}

# 检查服务状态
check_service() {
    local name=$1
    local pid_file="$LOG_DIR/$2.pid"
    local process_name=$3

    if [ -f "$pid_file" ]; then
        local pid=$(cat "$pid_file")
        if ps -p "$pid" > /dev/null 2>&1; then
            log_info "$name 运行中 (PID: $pid)"
            return 0
        else
            log_error "$name PID 文件存在但进程未运行"
            return 1
        fi
    else
        # 尝试通过进程名查找
        if pgrep -f "$process_name" > /dev/null; then
            local pid=$(pgrep -f "$process_name" | head -1)
            log_info "$name 运行中 (PID: $pid, 无 PID 文件)"
            return 0
        else
            log_error "$name 未运行"
            return 1
        fi
    fi
}

# 检查端口服务
check_port_service() {
    local name=$1
    local port=$2
    local url=$3

    if lsof -i :"$port" > /dev/null 2>&1; then
        local pid=$(lsof -t -i :"$port" | head -1)
        log_info "$name 运行中 (端口: $port, PID: $pid)"

        # 检查 HTTP 响应
        if [ -n "$url" ]; then
            if curl -s "$url" > /dev/null 2>&1; then
                log_info "$name HTTP 响应正常"
            else
                log_warn "$name HTTP 响应异常"
            fi
        fi
        return 0
    else
        log_error "$name 未运行 (端口: $port)"
        return 1
    fi
}

# 显示日志信息
show_log_info() {
    local name=$1
    local log_file="$LOG_DIR/$2.log"

    if [ -f "$log_file" ]; then
        echo ""
        echo "最近 5 行日志 ($name):"
        tail -5 "$log_file" | sed 's/^/  /'
    fi
}

# 主函数
main() {
    echo "=========================================="
    echo "  mini-qmd 状态检查"
    echo "=========================================="

    local all_ok=true

    # C++ daemon
    log_section "C++ Daemon"
    if ! check_service "C++ daemon" "cpp-daemon" "qmd-engine-server"; then
        all_ok=false
    fi

    # Java 后端
    log_section "Java 后端"
    if ! check_port_service "Java 后端" 8182 "http://localhost:8182/api/status"; then
        all_ok=false
    else
        # 显示后端状态
        echo ""
        echo "后端状态:"
        curl -s http://localhost:8182/api/status | python3 -m json.tool 2>/dev/null | sed 's/^/  /' || echo "  (无法获取状态)"
    fi

    # 前端
    log_section "前端"
    if ! check_port_service "前端" 5173 "http://localhost:5173"; then
        all_ok=false
    fi

    # 日志信息
    log_section "日志文件"
    if [ -d "$LOG_DIR" ]; then
        ls -lh "$LOG_DIR"/*.log 2>/dev/null | awk '{print "  " $9 " (" $5 ")"}' || log_warn "无日志文件"
    else
        log_warn "日志目录不存在"
    fi

    # 总结
    echo ""
    echo "=========================================="
    if [ "$all_ok" = true ]; then
        log_info "所有服务运行正常"
        echo ""
        echo "访问地址:"
        echo "  前端: http://localhost:5173"
        echo "  后端: http://localhost:8182"
    else
        log_error "部分服务未运行"
        echo ""
        echo "启动服务: ./start.sh"
    fi
    echo "=========================================="
    echo ""
}

main "$@"
