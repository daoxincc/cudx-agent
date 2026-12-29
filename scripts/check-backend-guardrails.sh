#!/usr/bin/env sh
# =============================================================================
# CUDX Agent 后端静态红线门禁（本地 pre-commit 与 GitHub Actions CI 共用）
# 校验项：
#   1. 禁止 Java 通配符导入（import *）
#   2. 模块单向依赖（cudx-platform 禁依赖 cudx-ai*/cudx-biz*；gateway 禁引入 mybatis starter）
#   3. 主源码禁止裸 @Transactional（必须显式声明 rollbackFor）
#   4. deploy/postgres/init.sql 禁止物理外键（FOREIGN KEY / REFERENCES）
#   5. controller/internal/*InternalController 路径必须被网关 blocked-internal-paths 覆盖
#   6. 业务微服务主源码禁止硬编码 BusinessException（必须走 ErrorCode + BusinessException.of）
# =============================================================================
set -eu

ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT_DIR"

FAILED=0

fail() {
  echo "[guardrail][FAIL] $1" >&2
  FAILED=1
}

pass() {
  echo "[guardrail][OK]   $1"
}

# 1. 禁止 Java 通配符导入
WILDCARD_HITS=$(grep -rnE '^import[[:space:]]+[^;]+\.\*;' \
  cudx-framework cudx-gateway cudx-platform cudx-ai cudx-biz \
  --include='*.java' 2>/dev/null || true)
if [ -n "$WILDCARD_HITS" ]; then
  fail "检测到 Java 通配符导入（import *），请改为显式导入："
  echo "$WILDCARD_HITS" >&2
else
  pass "Java 通配符导入检查"
fi

# 2. 模块单向依赖红线
PLATFORM_POM_VIOLATIONS=$(find cudx-platform -name 'pom.xml' -type f -print0 \
  | xargs -0 grep -nE '<artifactId>[[:space:]]*cudx-(ai|biz|platform-admin|agent-runtime|retrieval)' 2>/dev/null || true)
if [ -n "$PLATFORM_POM_VIOLATIONS" ]; then
  fail "检测到 cudx-platform 反向依赖上层 AI/Biz 模块："
  echo "$PLATFORM_POM_VIOLATIONS" >&2
else
  pass "cudx-platform 单向依赖边界检查"
fi

GATEWAY_MYBATIS_HITS=$(grep -nE '<artifactId>[[:space:]]*cudx-mybatis-spring-boot-starter' \
  cudx-gateway/pom.xml 2>/dev/null || true)
if [ -n "$GATEWAY_MYBATIS_HITS" ]; then
  fail "检测到 cudx-gateway（WebFlux）非法引入 cudx-mybatis-spring-boot-starter："
  echo "$GATEWAY_MYBATIS_HITS" >&2
else
  pass "cudx-gateway WebFlux 依赖隔离检查"
fi

# 3. 主源码禁止裸 @Transactional
BARE_TX_HITS=$(find cudx-framework cudx-gateway cudx-platform cudx-ai cudx-biz \
  -path '*/src/main/java/*.java' -type f -print0 2>/dev/null \
  | xargs -0 grep -nE '^[[:space:]]*@Transactional[[:space:]]*(\([[:space:]]*\))?[[:space:]]*$' 2>/dev/null || true)
if [ -n "$BARE_TX_HITS" ]; then
  fail "检测到未声明 rollbackFor 的裸 @Transactional，请改为 @Transactional(rollbackFor = Exception.class)："
  echo "$BARE_TX_HITS" >&2
else
  pass "主源码 @Transactional(rollbackFor) 规范检查"
fi

# 4. SQL 禁止物理外键
FK_HITS=""
for sql_file in deploy/postgres/init.sql; do
  if [ -f "$sql_file" ]; then
    FILE_HITS=$(awk '
      {
        line = $0
        sub(/--.*/, "", line)
        upper = toupper(line)
        if (upper ~ /(^|[^A-Z0-9_])FOREIGN[[:space:]]+KEY([^A-Z0-9_]|$)/ || upper ~ /(^|[^A-Z0-9_])REFERENCES[[:space:]]+[A-Z0-9_."]+/) {
          printf "%s:%d:%s\n", FILENAME, NR, $0
        }
      }
    ' "$sql_file")
    if [ -n "$FILE_HITS" ]; then
      FK_HITS="${FK_HITS}${FILE_HITS}
"
    fi
  fi
done
if [ -n "$FK_HITS" ]; then
  fail "检测到 SQL 物理外键（FOREIGN KEY / REFERENCES），请改由应用层事务维护一致性："
  printf "%s" "$FK_HITS" >&2
else
  pass "PostgreSQL DDL 无物理外键检查"
fi

# 5. controller/internal/*InternalController 路径必须被网关 blocked-internal-paths 覆盖
GATEWAY_YML="cudx-gateway/src/main/resources/application.yml"
if [ -f "$GATEWAY_YML" ]; then
  BLOCKED_PATTERNS=$(awk '
    /blocked-internal-paths:/ { in_block = 1; next }
    in_block {
      if ($0 ~ /^[[:space:]]*-[[:space:]]*\//) {
        sub(/^[[:space:]]*-[[:space:]]*/, "", $0)
        sub(/[[:space:]]*#.*/, "", $0)
        sub(/[[:space:]]+$/, "", $0)
        print $0
      } else if ($0 ~ /^[[:space:]]*#/ || $0 ~ /^[[:space:]]*$/) {
        next
      } else {
        in_block = 0
      }
    }
  ' "$GATEWAY_YML")

  UNBLOCKED_CONTROLLERS=""
  INTERNAL_FILES=$(find cudx-platform cudx-ai cudx-biz \
    -path '*/controller/internal/*InternalController.java' -type f 2>/dev/null || true)

  for ctrl in $INTERNAL_FILES; do
    MAPPING=$(grep -m1 -E '@RequestMapping\(' "$ctrl" \
      | sed -nE 's/.*@RequestMapping\([^"]*"([^"]+)".*/\1/p' || true)
    if [ -z "$MAPPING" ]; then
      continue
    fi
    case "$MAPPING" in
      /api/v*) FULL_PATH="$MAPPING" ;;
      *) FULL_PATH="/api/v1${MAPPING}" ;;
    esac

    MATCHED=0
    for pat in $BLOCKED_PATTERNS; do
      case "$pat" in
        */\*\*)
          PREFIX="${pat%/\*\*}"
          case "$FULL_PATH" in
            "$PREFIX"|"$PREFIX"/*) MATCHED=1; break ;;
          esac
          ;;
        *)
          if [ "$FULL_PATH" = "$pat" ]; then
            MATCHED=1
            break
          fi
          ;;
      esac
    done

    if [ "$MATCHED" -eq 0 ]; then
      UNBLOCKED_CONTROLLERS="${UNBLOCKED_CONTROLLERS}  - ${ctrl} (${FULL_PATH})
"
    fi
  done

  if [ -n "$UNBLOCKED_CONTROLLERS" ]; then
    fail "以下内部 Controller 路径未被 ${GATEWAY_YML} 的 blocked-internal-paths 拦截："
    printf "%s" "$UNBLOCKED_CONTROLLERS" >&2
  else
    pass "内部 Controller 网关 blocked-internal-paths 全覆盖检查"
  fi
fi

# 6. 业务微服务主源码禁止硬编码 BusinessException（必须走 ErrorCode + BusinessException.of 保障国际化生效）
HARDCODED_BIZ_EX_HITS=$(find cudx-platform cudx-ai cudx-biz \
  -path '*/src/main/java/*.java' \
  ! -path '*/cudx-platform-api/*' \
  ! -path '*/cudx-ai-api/*' \
  ! -path '*/cudx-biz-api/*' \
  -type f -print0 2>/dev/null \
  | xargs -0 grep -nE '(new[[:space:]]+BusinessException[[:space:]]*\(|BusinessException\.(badRequest|conflict|notFound|forbidden|unauthorized)[[:space:]]*\()' 2>/dev/null || true)
if [ -n "$HARDCODED_BIZ_EX_HITS" ]; then
  fail "检测到业务微服务主源码直接硬编码 BusinessException（会导致国际化失效），请改用模块 *ErrorCode + BusinessException.of(...)："
  echo "$HARDCODED_BIZ_EX_HITS" >&2
else
  pass "业务微服务 BusinessException 国际化 ErrorCode 强约束检查"
fi

# 7. 禁止 MyBatis Mapper 方法返回装箱类型 Void（Java 21 下反射实例化 private Void() 会抛 InaccessibleObjectException）
MAPPER_VOID_HITS=$(find cudx-platform cudx-ai cudx-biz \
  -path '*/src/main/java/*Mapper.java' \
  -type f -print0 2>/dev/null \
  | xargs -0 grep -nE '^[[:space:]]*Void[[:space:]]+[a-zA-Z0-9_]+[[:space:]]*\(' 2>/dev/null || true)
if [ -n "$MAPPER_VOID_HITS" ]; then
  fail "检测到 MyBatis Mapper 方法返回装箱类型 java.lang.Void（Java 21 运行时会因无法反射实例化 private Void() 报 500），请改为 String（如 pg_advisory_xact_lock）："
  echo "$MAPPER_VOID_HITS" >&2
else
  pass "MyBatis Mapper 禁止返回装箱类型 Void 检查"
fi

if [ "$FAILED" -ne 0 ]; then
  echo "[guardrail] 后端静态红线检查未通过，请修复上述问题后重试。" >&2
  exit 1
fi

echo "[guardrail] 全部后端静态红线检查通过。"
