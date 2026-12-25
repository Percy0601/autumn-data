#!/usr/bin/env bash
# =============================================================================
#  GraalVM Native Image —— 构建 using 示例（autumn-data-using）
#
#  等价于 README 里那条命令，额外把 native-image 的两口大锅管住：
#    mvn -Pnative package -pl autumn-data-jdbc-spring-boot-starter-using -am -DskipTests
#
#  用法：
#    ./scripts/build-native.sh                        # 默认 24g 堆 + 2 线程
#    NATIVE_IMAGE_PARALLELISM=4 ./scripts/build-native.sh
#    NATIVE_IMAGE_XMX=32g ./scripts/build-native.sh
#    CHECK_ONLY=1 ./scripts/build-native.sh           # 只检查工具链，不构建
#    RUN_AFTER=1 ./scripts/build-native.sh            # 构建完直接前台跑起来
#    FORCE_UPDATE=1 ./scripts/build-native.sh         # 加 -U 强制刷新依赖元数据
#    GRAALVM_HOME=/path/to/graalvm ./scripts/build-native.sh
#
#  环境变量（都可选）：
#    NATIVE_IMAGE_XMX          native-image 宿主 JVM 堆上限（默认 24g）
#    NATIVE_IMAGE_PARALLELISM  native-image 并行线程数（默认 2）
#    MODULE                    要构建的模块（默认 autumn-data-jdbc-spring-boot-starter-using）
#    CHECK_ONLY                1 = 只探测工具链，不构建
#    FORCE_UPDATE              1 = Maven 加 -U
#    RUN_AFTER                 1 = 构建成功后前台运行镜像
#    GRAALVM_HOME / JAVA_HOME  指定 GraalVM（含 bin/native-image）；不配则自动探测
#
#  为什么默认 24g / 2 线程：
#    native-image 默认按机器核数铺满线程，16 核笔记本会被打到 100%、90℃；
#    堆默认又偏保守，AOT / 指针分析阶段反复 GC 反而更久。
#    这台 64G 的机器给 24g 堆、2 线程，构建时间差不多但机身是凉的。
#    小内存机器请显式降：NATIVE_IMAGE_XMX=12g NATIVE_IMAGE_PARALLELISM=4 ./scripts/build-native.sh
#
#  前置条件：
#    - GraalVM JDK 25（带 native-image 组件）
#    - Maven 3.9+ 在 PATH 上
#    - macOS：Xcode Command Line Tools（xcode-select --install）
#    - 依赖库需要额外动态库时用 Homebrew 装（brew install <lib>）
# =============================================================================
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

MODULE="${MODULE:-autumn-data-jdbc-spring-boot-starter-using}"
NATIVE_IMAGE_XMX="${NATIVE_IMAGE_XMX:-24g}"
NATIVE_IMAGE_PARALLELISM="${NATIVE_IMAGE_PARALLELISM:-2}"
IMAGE_NAME="autumn-data-using"   # 与 using 模块 pom 的 native.image.name 保持一致

is_graalvm_home() {
    local home="$1"
    [ -n "$home" ] || return 1
    [ -x "$home/bin/java" ] || return 1
    [ -x "$home/bin/native-image" ] || return 1
    return 0
}

# 既接受 JDK home，也接受 macOS 的 .jdk bundle 根目录
normalize_home() {
    local home="${1%/}"
    [ -n "$home" ] || return 1
    if is_graalvm_home "$home"; then
        printf '%s\n' "$home"
        return 0
    fi
    if is_graalvm_home "$home/Contents/Home"; then
        printf '%s\n' "$home/Contents/Home"
        return 0
    fi
    return 1
}

detect_graalvm_home() {
    local cand home bin pattern cmd
    for cand in "${JAVA_HOME:-}" "${GRAALVM_HOME:-}"; do
        if home="$(normalize_home "$cand")"; then
            printf '%s\n' "$home"
            return 0
        fi
    done
    for cmd in native-image java; do
        if command -v "$cmd" >/dev/null 2>&1; then
            bin="$(cd "$(dirname "$(command -v "$cmd")")" && pwd)" || continue
            if home="$(normalize_home "$(dirname "$bin")")"; then
                printf '%s\n' "$home"
                return 0
            fi
        fi
    done
    for pattern in \
        /Library/Java/JavaVirtualMachines/graalvm*/Contents/Home \
        "$HOME"/Library/Java/JavaVirtualMachines/graalvm*/Contents/Home \
        "$HOME"/opt/graalvm*/Contents/Home \
        "$HOME"/opt/graalvm* \
        /opt/graalvm*/Contents/Home \
        /opt/graalvm* \
        /usr/lib/jvm/graalvm*; do
        for cand in $pattern; do
            if home="$(normalize_home "$cand")"; then
                printf '%s\n' "$home"
                return 0
            fi
        done
    done
    if [ -x /usr/libexec/java_home ]; then
        if cand="$(/usr/libexec/java_home -v 25 2>/dev/null)" && home="$(normalize_home "$cand")"; then
            printf '%s\n' "$home"
            return 0
        fi
    fi
    return 1
}

if ! GRAALVM_HOME_DETECTED="$(detect_graalvm_home)"; then
    cat >&2 <<'EOF'
ERROR: 没找到带 native-image 的 GraalVM。

任选一种方式指定（macOS 上 bundle 根目录与 JDK home 都行）：
  export JAVA_HOME=/Users/mac/opt/graalvm-community-openjdk-25.0.1+8.1/Contents/Home
  export GRAALVM_HOME=/Users/mac/opt/graalvm-community-openjdk-25.0.1+8.1
  export PATH="$JAVA_HOME/bin:$PATH"
EOF
    exit 1
fi

# 让 Maven 与 native:compile 派生的子进程都用这一份 JDK
export JAVA_HOME="$GRAALVM_HOME_DETECTED"
export GRAALVM_HOME="$GRAALVM_HOME_DETECTED"
export PATH="$JAVA_HOME/bin:$PATH"

if [ "$(uname -s)" = "Darwin" ] && ! xcode-select -p >/dev/null 2>&1; then
    echo "ERROR: 需要 Xcode Command Line Tools：xcode-select --install" >&2
    exit 1
fi

if ! command -v mvn >/dev/null 2>&1; then
    cat >&2 <<'EOF'
ERROR: PATH 上没有 Maven 3.9+。
  export PATH="/Users/mac/opt/apache-maven-3.9.12/bin:$PATH"
  # 或：brew install maven
EOF
    exit 1
fi

JAVA_VERSION_LINE="$("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
JAVA_MAJOR="$(printf '%s\n' "$JAVA_VERSION_LINE" | sed -E 's/.*version "([0-9]+).*/\1/')"
echo "GraalVM : $JAVA_VERSION_LINE"
echo "          $JAVA_HOME"
echo "native-image: $("$JAVA_HOME/bin/native-image" --version 2>&1 | head -1)"
echo "Maven   : $(mvn -v 2>&1 | head -1)"
echo "模块     : $MODULE"
echo "内存/并行: -Xmx$NATIVE_IMAGE_XMX  --parallelism=$NATIVE_IMAGE_PARALLELISM"
if [ "$JAVA_MAJOR" != "25" ]; then
    echo "WARNING: 本项目基线是 JDK 25，当前 JDK ${JAVA_MAJOR}，构建可能失败" >&2
fi

if [ "${CHECK_ONLY:-0}" = "1" ]; then
    echo "CHECK_ONLY=1：工具链 OK，未构建。"
    exit 0
fi

MVN_UPDATE=""
if [ "${FORCE_UPDATE:-0}" = "1" ]; then
    MVN_UPDATE="-U"
fi

START_TS="$(date +%s)"
echo
echo "[1/2] AOT + native-image：${MODULE}（-Xmx${NATIVE_IMAGE_XMX}，--parallelism=${NATIVE_IMAGE_PARALLELISM}）"
mvn -B ${MVN_UPDATE:-} -Pnative package -pl "$MODULE" -am -DskipTests \
    -Dnative.image.xmx="$NATIVE_IMAGE_XMX" \
    -Dnative.image.parallelism="$NATIVE_IMAGE_PARALLELISM"

BIN="$MODULE/target/$IMAGE_NAME"
echo
echo "[2/2] 产物"
if [ -x "$BIN" ]; then
    ls -lh "$BIN" | awk '{print "  " $NF "\t" $5}'
    echo "  耗时 $(( $(date +%s) - START_TS ))s"
    echo
    echo "运行（工作目录要在模块下，target/sql 由构建复制好）："
    echo "  cd $MODULE && ./target/$IMAGE_NAME"
else
    echo "ERROR: 没找到可执行文件 $BIN" >&2
    exit 1
fi

if [ "${RUN_AFTER:-0}" = "1" ]; then
    echo
    echo "RUN_AFTER=1：前台启动（Ctrl+C 退出）"
    cd "$MODULE"
    exec "./target/$IMAGE_NAME"
fi
