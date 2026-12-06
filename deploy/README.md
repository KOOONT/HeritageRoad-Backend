# 배포

## 브랜치

| 브랜치 | 역할 |
|---|---|
| `main` | 개발 브랜치. 기능 브랜치를 PR로 머지한다. 서버에는 반영되지 않는다. |
| `production` | 운영 브랜치. 여기에 푸시(머지)하면 서버에 자동 배포된다. |

운영 배포는 `main` → `production` PR을 머지하면 됩니다.

```
기능 브랜치 → PR → main → PR → production → (자동) 테스트 → 서버 배포 → deploy-날짜 태그
```

## 자동 배포 흐름

1. `production`에 푸시되면 GitHub Actions가 테스트를 돌립니다.
2. 서버의 cron이 2분마다 `production`을 확인하고, 테스트를 통과한 커밋만 빌드해서 컨테이너를 교체합니다.
3. `/support`가 180초 안에 응답하지 않으면 직전 이미지로 되돌립니다.
4. 배포에 성공하면 그 커밋에 `deploy-20261206-1530` 같은 태그(한국 시간)를 붙여 GitHub에 올립니다. 같은 분에 두 번 배포하면 `-2`가 붙습니다.

서버가 GitHub를 보러 가는 방식이라 SSH 포트를 외부에 열 필요가 없고, GitHub에 서버 접속 정보를 저장하지 않습니다.
태그를 올릴 때만 이 저장소 전용 배포 키를 씁니다.

배포 기록은 GitHub의 Tags 화면이나 `git tag -l 'deploy-*' -n1`로 볼 수 있습니다.

## 처음 한 번 설정 (서버에서)

필요한 명령: `git`, `curl`, `flock`(util-linux), `docker compose`(또는 `docker-compose`)

cron을 등록하는 계정이 저장소 폴더의 소유자이고, `docker`를 sudo 없이 쓸 수 있어야 합니다. (`docker` 그룹 또는 root)

### 1. 서버 코드를 production에 맞추기

서버에서 직접 고친 파일은 이 단계에서 사라집니다. (`.env`는 git이 관리하지 않으므로 그대로 남습니다)

```bash
cd <서버의 HeritageRoad-Backend 경로>
git fetch origin
git checkout -f -B production origin/production
find . -name '._*' -delete
```

### 2. 태그용 배포 키 만들기

```bash
ssh-keygen -t ed25519 -N "" -C "heritageload-deploy" -f ~/.ssh/heritageload_deploy
cat ~/.ssh/heritageload_deploy.pub
```

출력된 공개 키를 GitHub 저장소 → Settings → Deploy keys → Add deploy key에 붙여 넣고 **Allow write access**를 체크합니다.
배포 키가 없어도 배포는 되고, 태그만 서버에 남고 GitHub에 올라가지 않습니다.

### 3. 확인 후 cron 등록

실제로 바꾸지 않고 무엇을 할지만 확인합니다.

```bash
DRY_RUN=1 ./deploy/auto-deploy.sh
```

`crontab -e`를 열고 아래 한 줄을 추가합니다. (경로는 실제 경로로 바꾸세요)

```
*/2 * * * * /path/to/HeritageRoad-Backend/deploy/auto-deploy.sh >> /path/to/HeritageRoad-Backend/deploy/deploy.log 2>&1
```

## 평소에 쓰는 법

| 하고 싶은 것 | 방법 |
|---|---|
| 운영 배포 | GitHub에서 `main` → `production` PR 생성 후 머지 |
| 배포 기록 보기 | `tail -f deploy/deploy.log` |
| 배포된 버전 보기 | GitHub Tags 화면, 또는 `git tag -l 'deploy-*' -n1` |
| 지금 바로 배포 확인 | `./deploy/auto-deploy.sh` |
| 건너뛴 커밋 다시 시도 (CI를 재실행해 통과한 경우 등) | `rm deploy/.state/skipped-sha` |
| 자동 배포 끄기 | `crontab -e`에서 해당 줄 삭제 |

## 동작 규칙

- 새 커밋이 없으면 아무 것도 하지 않고 로그도 남기지 않습니다.
- CI가 실행 중이면 다음 확인 때까지 기다립니다.
- CI가 실패한 커밋, 빌드에 실패한 커밋, 헬스체크에 실패한 커밋은 건너뛰고 다음 커밋을 기다립니다. 이 경우 태그를 붙이지 않습니다.
- 서버 저장소가 `production`이 아닌 브랜치에 있거나, 커밋하지 않은 수정이 있으면 덮어쓰지 않고 멈춥니다.
- `.github/workflows/ci.yml`의 job 이름 `test`를 바꾸면 서버에서 `CI_CHECK_NAME`도 같이 바꿔야 합니다.
