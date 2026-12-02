# 자동 배포

`main`에 머지하면 서버가 알아서 새 버전으로 바뀝니다.

```
PR 머지 → GitHub Actions CI(테스트) → 서버 cron이 2분마다 확인 → CI 통과한 커밋만 빌드·교체 → 헬스체크 실패 시 직전 이미지로 복구
```

서버가 GitHub를 보러 가는 방식이라 SSH 포트를 외부에 열 필요가 없고, GitHub에 서버 접속 정보(키·IP)를 저장하지 않습니다.
공개 저장소에서도 안전하게 쓸 수 있습니다.

## 처음 한 번 설정 (서버에서)

1. 서버의 저장소 폴더로 이동합니다. `.env`가 있는 폴더입니다.

   ```bash
   cd <서버의 HeritageLoad 경로>
   ```

2. `main` 브랜치에 있고 수정한 파일이 없는지 확인한 뒤 최신 코드를 받습니다.

   ```bash
   git checkout main && git status --short && git pull --ff-only
   ```

3. 실제로 바꾸지 않고 무엇을 할지만 확인합니다.

   ```bash
   DRY_RUN=1 ./deploy/auto-deploy.sh
   ```

4. cron에 등록합니다. `crontab -e`를 열고 아래 한 줄을 추가합니다. (경로는 실제 경로로 바꾸세요)

   ```
   */2 * * * * /path/to/HeritageLoad/deploy/auto-deploy.sh >> /path/to/HeritageLoad/deploy/deploy.log 2>&1
   ```

   cron을 등록하는 계정은 `docker` 명령을 sudo 없이 쓸 수 있어야 합니다. (`docker` 그룹 또는 root)

필요한 명령: `git`, `curl`, `flock`(util-linux), `docker compose`(또는 `docker-compose`)

## 평소에 쓰는 법

| 하고 싶은 것 | 방법 |
|---|---|
| 배포 기록 보기 | `tail -f deploy/deploy.log` |
| 지금 바로 배포 확인 | `./deploy/auto-deploy.sh` |
| 건너뛴 커밋 다시 시도 (CI를 재실행해 통과한 경우 등) | `rm deploy/.state/skipped-sha` |
| 자동 배포 끄기 | `crontab -e`에서 해당 줄 삭제 |

## 동작 규칙

- 새 커밋이 없으면 아무 것도 하지 않고 로그도 남기지 않습니다.
- CI가 실행 중이면 다음 확인 때까지 기다립니다.
- CI가 실패한 커밋, 빌드에 실패한 커밋, 헬스체크(`/support`, 180초)에 실패한 커밋은 건너뛰고 다음 커밋을 기다립니다.
- 헬스체크에 실패하면 직전 이미지(`heritageload-app:previous`)로 컨테이너를 되돌립니다.
- 서버 저장소에 커밋하지 않은 수정이 있으면 덮어쓰지 않고 멈춥니다.
- `.github/workflows/ci.yml`의 job 이름 `test`를 바꾸면 서버에서 `CI_CHECK_NAME`도 같이 바꿔야 합니다.
