#!/bin/bash

# mini-qmd 整体启动脚本
# 启动后端（Java Spring Boot）+ 前端（Vue dev server）

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA_DIR="$SCRIPT_DIR/java"
WEB_DIR="$SCRIPT_DIR/web"
CPP_DIR="$SCRIPT_DIR/cpp"
LOG_DIR="$SCRIPT_DIR/logs"

# 颜色定义
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

# 日志函数
log_info() {
    echo -e "${GREEN}[INFO]${NC} $1"
}

log_warn() {
    echo -e "${YELLOW}[WARN]${NC} $1"
}

log_error() {
    echo -e "${RED}[ERROR]${NC} $1"
}

# 创建日志目录
mkdir -p "$LOG_DIR"

# 解析命令行参数
SKIP_GENERATOR=false
ASYNC_MODELS=false

while [[ $# -gt 0 ]]; do
    case $1 in
        --fast)
            SKIP_GENERATOR=true
            log_info "快速启动模式：跳过 generator 模型加载"
            shift
            ;;
        --async)
            ASYNC_MODELS=true
            log_info "异步模式：模型后台加载"
            shift
            ;;
        --full)
            log_info "完整模式：加载所有模型（CPU 环境下可能需要 25 分钟）"
            shift
            ;;
        --help|-h)
            echo "用法: $0 [选项]"
            echo ""
            echo "选项:"
            echo "  --fast     快速启动，跳过 generator 模型（启动时间 < 5 秒）"
            echo "  --async    异步加载模型，Spring Boot 立即启动，模型后台加载"
            echo "  --full     加载所有模型（默认，CPU 环境下可能需要 25 分钟）"
            echo "  --help     显示此帮助信息"
            echo ""
            echo "示例:"
            echo "  $0 --fast    # 快速启动，跳过 generator"
            echo "  $0           # 默认模式，加载所有模型"
            exit 0
            ;;
        *)
            log_error "未知参数: $1"
            echo "使用 --help 查看帮助"
            exit 1
            ;;
    esac
done

# 设置环境变量传递给 Java 后端
if [ "$SKIP_GENERATOR" = true ]; then
    export QMD_SKIP_GENERATOR=true
fi

if [ "$ASYNC_MODELS" = true ]; then
    export QMD_ASYNC_MODELS=true
fi

# 检查依赖
check_dependencies() {
    log_info "检查依赖..."

    # 检查 Java
    if ! command -v java &> /dev/null; then
        log_error "未找到 Java，请先安装 Java 25+"
        exit 1
    fi

    # 检查 Node.js
    if ! command -v node &> /dev/null; then
        log_error "未找到 Node.js，请先安装 Node.js 18+"
        exit 1
    fi

    # 检查 npm
    if ! command -v npm &> /dev/null; then
        log_error "未找到 npm，请先安装 Node.js 18+"
        exit 1
    fi

    # 检查 Gradle
    if ! command -v gradle &> /dev/null; then
        log_warn "未找到 Gradle，将使用 ./gradlew"
    fi

    log_info "依赖检查完成"
}

# 启动 C++ daemon
start_cpp_daemon() {
    log_info "启动 C++ daemon..."

    DAEMON_BIN="$CPP_DIR/build/server/qmd-engine-server"

    if [ ! -f "$DAEMON_BIN" ]; then
        log_warn "C++ daemon 未编译，跳过启动"
        log_warn "如需启动，请运行: cd cpp/build && cmake --build . --target qmd-engine-server"
        return 0
    fi

    # 检查是否已运行
    if pgrep -f "qmd-engine-server" > /dev/null; then
        log_warn "C++ daemon 已在运行"
        return 0
    fi

    # 启动 daemon（使用 --daemon 参数保持运行）
    nohup "$DAEMON_BIN" --daemon > "$LOG_DIR/cpp-daemon.log" 2>&1 &
    echo $! > "$LOG_DIR/cpp-daemon.pid"

    sleep 2

    if pgrep -f "qmd-engine-server" > /dev/null; then
        log_info "C++ daemon 启动成功 (PID: $(cat "$LOG_DIR/cpp-daemon.pid"))"
    else
        log_error "C++ daemon 启动失败，请查看日志: $LOG_DIR/cpp-daemon.log"
        return 1
    fi
}

# 启动 Java 后端
start_java_backend() {
    log_info "启动 Java 后端..."

    cd "$JAVA_DIR"

    # 检查是否已运行
    if lsof -i :8182 > /dev/null 2>&1; then
        log_warn "Java 后端已在端口 8182 运行"
        return 0
    fi

    # 构建（如果需要）
    if [ ! -f "qmd-server/target/qmd-server-0.1.0.jar" ]; then
        log_info "构建 Java 项目..."
        mvn clean package -DskipTests
    fi

    # 启动后端
    nohup java -jar qmd-server/target/qmd-server-0.1.0.jar \
        --server.port=8182 \
        > "$LOG_DIR/java-backend.log" 2>&1 &
    echo $! > "$LOG_DIR/java-backend.pid"

    # 等待启动（加载 3 个模型需要时间，特别是 generator 1.7B 模型在 CPU 上需要 60-120 秒）
    log_info "等待 Java 后端启动（加载模型中，可能需要 2-3 分钟）..."
    local max_wait=180
    local waited=0
    while [ $waited -lt $max_wait ]; do
        sleep 5
        waited=$((waited + 5))

        # 检查进程是否还在运行
        if ! ps -p $(cat "$LOG_DIR/java-backend.pid") > /dev/null 2>&1; then
            log_error "Java 后端进程已退出，请查看日志: $LOG_DIR/java-backend.log"
            return 1
        fi

        # 检查是否启动成功（Tomcat 已启动）
        if grep -q "Tomcat started on port" "$LOG_DIR/java-backend.log" 2>/dev/null; then
            log_info "Java 后端启动成功 (PID: $(cat "$LOG_DIR/java-backend.pid"))"
            return 0
        fi

        # 每 30 秒报告一次进度
        if [ $((waited % 30)) -eq 0 ]; then
            log_info "仍在启动中... (${waited}s/${max_wait}s，正在加载模型)"
        fi
    done

    # 超时检查
    if curl -s http://localhost:8182/api/status > /dev/null 2>&1; then
        log_info "Java 后端启动成功 (PID: $(cat "$LOG_DIR/java-backend.pid"))"
    else
        log_error "Java 后端启动失败，请查看日志: $LOG_DIR/java-backend.log"
        return 1
    fi
}

# 启动前端
start_frontend() {
    log_info "启动前端开发服务器..."

    cd "$WEB_DIR"

    # 检查是否已运行
    if lsof -i :5173 > /dev/null 2>&1; then
        log_warn "前端已在端口 5173 运行"
        return 0
    fi

    # 安装依赖（如果需要）
    if [ ! -d "node_modules" ]; then
        log_info "安装前端依赖..."
        npm install
    fi

    # 启动前端
    nohup npm run dev > "$LOG_DIR/frontend.log" 2>&1 &
    echo $! > "$LOG_DIR/frontend.pid"

    # 等待启动
    log_info "等待前端启动..."
    sleep 5

    # 检查是否启动成功
    if curl -s http://localhost:5173 > /dev/null 2>&1; then
        log_info "前端启动成功 (PID: $(cat "$LOG_DIR/frontend.pid"))"
    else
        log_error "前端启动失败，请查看日志: $LOG_DIR/frontend.log"
        return 1
    fi
}

# 主函数
main() {
    echo "=========================================="
    echo "  mini-qmd 整体启动脚本"
    echo "=========================================="
    echo ""

    # 解析参数
    SKIP_CPP=false
    SKIP_JAVA=false
    SKIP_FRONTEND=false

    while [[ "$#" -gt 0 ]]; do
        case $1 in
            --skip-cpp) SKIP_CPP=true ;;
            --skip-java) SKIP_JAVA=true ;;
            --skip-frontend) SKIP_FRONTEND=true ;;
            --help)
                echo "用法: $0 [选项]"
                echo ""
                echo "选项:"
                echo "  --skip-cpp       跳过 C++ daemon 启动"
                echo "  --skip-java      跳过 Java 后端启动"
                echo "  --skip-frontend  跳过前端启动"
                echo "  --help           显示帮助信息"
                exit 0
                ;;
            *)
                log_error "未知参数: $1"
                exit 1
                ;;
        esac
        shift
    done

    # 检查依赖
    check_dependencies

    # 启动服务
    if [ "$SKIP_CPP" = false ]; then
        start_cpp_daemon || log_warn "C++ daemon 启动失败，继续..."
    fi

    if [ "$SKIP_JAVA" = false ]; then
        start_java_backend || exit 1
    fi

    if [ "$SKIP_FRONTEND" = false ]; then
        start_frontend || exit 1
    fi

    echo ""
    echo "=========================================="
    log_info "所有服务启动完成！"
    echo "=========================================="
    echo ""
    echo "访问地址:"
    echo "  前端: http://localhost:5173"
    echo "  后端: http://localhost:8182"
    echo ""
    echo "日志文件:"
    echo "  C++ daemon: $LOG_DIR/cpp-daemon.log"
    echo "  Java 后端:  $LOG_DIR/java-backend.log"
    echo "  前端:       $LOG_DIR/frontend.log"
    echo ""
    echo "停止服务: ./stop.sh"
    echo "查看状态: ./status.sh"
    echo ""
}

main "$@"
