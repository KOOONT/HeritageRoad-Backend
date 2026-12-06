#!/usr/bin/env bash
#
# 서버에서 cron으로 몇 분마다 실행하는 자동 배포 스크립트.
#
# 1. 운영 브랜치(origin/production)에 아직 배포하지 않은 새 커밋이 있는지 확인한다. (없으면 조용히 종료)
# 2. GitHub Actions의 CI(test)가 그 커밋에서 통과했을 때만 배포한다.
# 3. 새 이미지를 빌드해 컨테이너를 교체하고, 헬스체크에 실패하면 직전 이미지로 되돌린다.
# 4. 배포에 성공하면 그 커밋에 배포 일시 태그(deploy-YYYYMMDD-HHMM, 한국 시간)를 붙여 GitHub에 올린다.
#
# 서버의 SSH 포트를 외부에 열지 않아도 되고, GitHub에 서버 접속 정보를 저장할 필요도 없다.
# 태그를 올릴 때만 이 저장소 전용 배포 키(쓰기 권한)를 쓴다.
# 설치 방법은 deploy/README.md 참고.
#
# 환경 변수로 동작을 바꿀 수 있다.
#   DRY_RUN=1            실제로 배포하지 않고 무엇을 할지만 출력
#   DEPLOY_BRANCH        배포할 브랜치 (기본 production)
#   DEPLOY_KEY           태그를 올릴 때 쓰는 SSH 배포 키 (기본 ~/.ssh/heritageload_deploy)
#   HEALTH_URL           헬스체크 주소 (기본 http://localhost:8080/support)
#   HEALTH_TIMEOUT       헬스체크 대기 시간(초) (기본 180)

set -euo pipefail

export PATH="${PATH:-}:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BRANCH="${DEPLOY_BRANCH:-production}"
GITHUB_REPO="${GITHUB_REPO:-KOOONT/HeritageRoad-Backend}"
CI_CHECK_NAME="${CI_CHECK_NAME:-test}"
HEALTH_URL="${HEALTH_URL:-http://localhost:8080/support}"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-180}"
DRY_RUN="${DRY_RUN:-0}"
DEPLOY_KEY="${DEPLOY_KEY:-${HOME}/.ssh/heritageload_deploy}"
TAG_REMOTE="${TAG_REMOTE:-git@github.com:${GITHUB_REPO}.git}"

SERVICE="app"
IMAGE="heritageload-app"
STATE_DIR="${REPO_DIR}/deploy/.state"
DEPLOYED_FILE="${STATE_DIR}/deployed-sha"
SKIPPED_FILE="${STATE_DIR}/skipped-sha"

log() { echo "[$(date '+%Y-%m-%d %H:%M:%S')] $*"; }

# 배포에 성공한 커밋에 배포 일시를 태그로 남긴다. 실패해도 배포 자체는 성공으로 둔다.
tag_deploy() {
  local base tag n=1
  base="deploy-$(TZ=Asia/Seoul date '+%Y%m%d-%H%M')"
  tag="$base"
  while git rev-parse -q --verify "refs/tags/${tag}" >/dev/null; do
    n=$((n + 1))
    tag="${base}-${n}"
  done

  git -c user.name="auto-deploy" -c user.email="auto-deploy@localhost" \
    tag -a "$tag" "$target" \
    -m "운영 배포 $(TZ=Asia/Seoul date '+%Y-%m-%d %H:%M') KST" \
    -m "$(git log -1 --format='%h %s' "$target")"

  if [ ! -f "$DEPLOY_KEY" ]; then
    log "${short}: 태그 ${tag}를 서버에만 만듦 (배포 키 ${DEPLOY_KEY}가 없어 GitHub에 올리지 못함)"
    return 0
  fi

  if GIT_SSH_COMMAND="ssh -i ${DEPLOY_KEY} -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new" \
    git push --quiet "$TAG_REMOTE" "refs/tags/${tag}"; then
    log "${short}: 태그 ${tag} 등록"
  else
    log "${short}: 태그 ${tag}를 GitHub에 올리지 못함 (배포 키에 쓰기 권한이 있는지 확인)"
  fi
}

run() {
  if [ "$DRY_RUN" = "1" ]; then
    log "(dry-run) $*"
  else
    "$@"
  fi
}

if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
else
  COMPOSE=(docker-compose)
fi

cd "$REPO_DIR"
mkdir -p "$STATE_DIR"

# cron이 이전 실행이 끝나기 전에 다시 실행해도 겹치지 않게 한다.
exec 9>"${STATE_DIR}/lock"
if ! flock -n 9; then
  exit 0
fi

current_branch="$(git rev-parse --abbrev-ref HEAD)"
if [ "$current_branch" != "$BRANCH" ]; then
  log "서버 저장소가 ${BRANCH}가 아닌 ${current_branch} 브랜치에 있어 배포하지 않음"
  exit 1
fi

git fetch --quiet origin "$BRANCH"
target="$(git rev-parse "origin/${BRANCH}")"
deployed="$(cat "$DEPLOYED_FILE" 2>/dev/null || true)"
skipped="$(cat "$SKIPPED_FILE" 2>/dev/null || true)"

if [ "$target" = "$deployed" ] || [ "$target" = "$skipped" ]; then
  exit 0
fi

short="${target:0:7}"

# --- CI 결과 확인 -----------------------------------------------------------
# 공개 저장소라 토큰 없이 조회할 수 있다. (새 커밋이 있을 때만 호출하므로 rate limit 걱정 없음)
ci_response="$(curl -fsS --max-time 10 \
  -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/${GITHUB_REPO}/commits/${target}/check-runs?check_name=${CI_CHECK_NAME}" \
  || true)"

if [ -z "$ci_response" ]; then
  log "${short}: GitHub API 조회 실패, 다음 실행 때 다시 시도"
  exit 0
fi

compact="$(printf '%s' "$ci_response" | tr -d ' \n')"
if grep -q '"total_count":0' <<<"$compact"; then
  log "${short}: CI가 아직 시작되지 않음, 대기"
  exit 0
fi
if ! grep -q '"status":"completed"' <<<"$compact"; then
  log "${short}: CI 실행 중, 대기"
  exit 0
fi
if ! grep -q '"conclusion":"success"' <<<"$compact"; then
  log "${short}: CI 실패라 배포하지 않음 (다음 커밋을 기다림)"
  [ "$DRY_RUN" = "1" ] || echo "$target" > "$SKIPPED_FILE"
  exit 1
fi

# --- 배포 -------------------------------------------------------------------
if ! git diff --quiet HEAD; then
  log "${short}: 서버 저장소에 커밋되지 않은 수정이 있어 배포하지 않음 (git status 확인 필요)"
  exit 1
fi

log "${short}: CI 통과, 배포 시작 ($(git log -1 --format=%s "$target"))"

has_previous=0
if docker image inspect "${IMAGE}:latest" >/dev/null 2>&1; then
  run docker tag "${IMAGE}:latest" "${IMAGE}:previous"
  has_previous=1
fi

run git merge --ff-only --quiet "origin/${BRANCH}"

if ! run "${COMPOSE[@]}" build "$SERVICE"; then
  log "${short}: 이미지 빌드 실패, 기존 컨테이너를 그대로 유지"
  [ "$DRY_RUN" = "1" ] || echo "$target" > "$SKIPPED_FILE"
  exit 1
fi

run "${COMPOSE[@]}" up -d --no-build "$SERVICE"

if [ "$DRY_RUN" = "1" ]; then
  log "(dry-run) ${HEALTH_URL} 헬스체크 후 성공 시 ${short}를 배포 완료로 기록하고 deploy-날짜 태그를 올림"
  exit 0
fi

# --- 헬스체크 ----------------------------------------------------------------
sleep 5
deadline=$(( $(date +%s) + HEALTH_TIMEOUT ))
healthy=0
while [ "$(date +%s)" -lt "$deadline" ]; do
  if curl -fsS -o /dev/null --max-time 5 "$HEALTH_URL"; then
    healthy=1
    break
  fi
  sleep 5
done

if [ "$healthy" = "1" ]; then
  echo "$target" > "$DEPLOYED_FILE"
  rm -f "$SKIPPED_FILE"
  docker image prune -f >/dev/null 2>&1 || true
  log "${short}: 배포 완료"
  tag_deploy || log "${short}: 배포 태그를 만들지 못함"
  exit 0
fi

log "${short}: ${HEALTH_TIMEOUT}초 안에 응답이 없어 배포 실패. 최근 로그:"
"${COMPOSE[@]}" logs --tail 40 "$SERVICE" || true
echo "$target" > "$SKIPPED_FILE"

if [ "$has_previous" = "1" ]; then
  docker tag "${IMAGE}:previous" "${IMAGE}:latest"
  "${COMPOSE[@]}" up -d --no-build "$SERVICE"
  log "${short}: 직전 이미지로 되돌림 (코드는 새 커밋에 있음, 다음 커밋이 올라오면 다시 배포)"
else
  log "${short}: 되돌릴 이전 이미지가 없음, 직접 확인 필요"
fi
exit 1
