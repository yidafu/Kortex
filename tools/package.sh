#!/usr/bin/env bash
#
# Kortex2 单 JAR 打包：前端 Vite 产物并入 Spring Boot bootJar——前后端同源单进程部署。
#
# 链路：pnpm install → pnpm build（apps/web/dist）→ gradlew :kortex-app:bootJar -Pkortex.webInclude=true
#       （dist 经 kortex-app processResources 并入 classpath:/static，见 kortex-app/build.gradle.kts）
#       SPA 深链回退 = assembly/web/SpaFallbackConfiguration（classpath 存在 index.html 才激活）。
#       /api 前缀不变，api-client baseUrl 同源相对形态开箱即用。
#
# 用法：
#   bash tools/package.sh                 # 全链打包（前端构建 + 后端 bootJar）
#   bash tools/package.sh --skip-install  # 跳过 pnpm install（依赖已就绪时提速）
#   bash tools/package.sh --skip-web      # 复用既有 apps/web/dist（跳过前端构建；缺产物即报错退出）
#
# 产物：dist/kortex-app-<version>.jar（可执行 fat jar，内含前端静态资源）
# 运行（需本地 PG 与 CryptoBox 密钥，缺一 fail-fast）：
#   KORTEX_CRYPTO_KEY=<32+字节随机串> java -jar dist/kortex-app-*.jar
#   数据源缺省 127.0.0.1:5432/kortex2，经 KORTEX_DATASOURCE_URL/USERNAME/PASSWORD 覆写
#
# 说明：bootJar 只编译不打测试——质量门禁维持既有口径（./gradlew build 与 pnpm gate 独立执行），
# 本脚本不重复跑门禁；两条构建链互不感知纪律保持（Gradle 只取前端产物，不调 pnpm）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SKIP_INSTALL=0
SKIP_WEB=0
for arg in "$@"; do
  case "$arg" in
    --skip-install) SKIP_INSTALL=1 ;;
    --skip-web) SKIP_WEB=1 ;;
    *) echo "未知参数: $arg（支持 --skip-install / --skip-web）" >&2; exit 2 ;;
  esac
done

WEB_DIST="$ROOT/apps/web/dist"

# ── 1. 前端产物 ────────────────────────────────────────────────────────────────
if [[ "$SKIP_WEB" -eq 0 ]]; then
  if [[ "$SKIP_INSTALL" -eq 0 ]]; then
    echo "==> pnpm install"
    pnpm install --frozen-lockfile --prefer-offline
  else
    echo "==> pnpm install（跳过）"
  fi
  echo "==> pnpm build（vite build → apps/web/dist）"
  pnpm build
fi

if [[ ! -f "$WEB_DIST/index.html" ]]; then
  echo "前端产物缺失：$WEB_DIST/index.html" >&2
  echo "先跑 pnpm build，或去掉 --skip-web 全量打包" >&2
  exit 1
fi

# ── 2. 后端 bootJar（前端产物经 -Pkortex.webInclude 并入）──────────────────────
echo "==> ./gradlew :kortex-app:bootJar -Pkortex.webInclude=true"
./gradlew :kortex-app:bootJar -Pkortex.webInclude=true

# ── 3. 产物收口到 dist/（bootJar 与 -plain.jar 同目录——排除 plain 取可执行 fat jar）─────
BOOT_JAR="$(ls -t "$ROOT"/kortex-app/build/libs/*.jar 2>/dev/null | grep -v -- '-plain\.jar$' | head -1 || true)"
if [[ -z "$BOOT_JAR" ]]; then
  echo "未找到 bootJar 产物（kortex-app/build/libs/*.jar）" >&2
  exit 1
fi

mkdir -p "$ROOT/dist"
rm -f "$ROOT"/dist/kortex-app-*.jar
cp "$BOOT_JAR" "$ROOT/dist/"
OUT="$ROOT/dist/$(basename "$BOOT_JAR")"

SIZE="$(du -h "$OUT" | cut -f1 | tr -d ' ')"
echo ""
echo "✅ 打包完成：${OUT}（${SIZE}）"
echo "   运行：KORTEX_CRYPTO_KEY=<密钥> java -jar ${OUT}   # 需本地 PG；/api + 前端静态资源同源"
