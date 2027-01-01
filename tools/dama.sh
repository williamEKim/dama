#!/data/data/com.termux/files/usr/bin/bash
# 담아(Dama) 작업 스크립트
#   dama.sh            최신 소스 zip 올리기 → 빌드 → APK를 Download에 저장
#   dama.sh apk        지금 커밋의 APK만 다시 받기
#   dama.sh release    현재 버전을 GitHub Releases에 공개
#   dama.sh site       다운로드 웹페이지(GitHub Pages) 켜고 올리기
#   dama.sh domain 주소  웹페이지에 내 도메인 연결 (두 번째 실행부터는 상태 확인과 HTTPS 켜기)
set -euo pipefail

name=dama
down="${DAMA_DOWN:-/storage/emulated/0/Download}"
repo="$HOME/projects/$name"
keys="$HOME/.$name"
self=$(realpath "$0")

die() { echo "오류: $*" >&2; exit 1; }
ask() { local a; read -rp "$1 [y/N] " a; [[ "$a" == [yY] ]]; }
ver() { sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$1/app/build.gradle.kts" 2>/dev/null || true; }

setup() {
  local need=()
  command -v git   >/dev/null || need+=(git)
  command -v gh    >/dev/null || need+=(gh)
  command -v unzip >/dev/null || need+=(unzip)
  command -v curl  >/dev/null || need+=(curl)
  if [ ${#need[@]} -gt 0 ]; then pkg install -y "${need[@]}"; fi
  [ -r "$down" ] || { termux-setup-storage; die "저장소 권한을 허용한 뒤 다시 실행하세요."; }
  gh auth status >/dev/null 2>&1 || gh auth login -h github.com -p https -w -s workflow
  gh auth setup-git
  user=$(gh api user -q .login)
  slug="$user/$name"
}

make_repo() {
  gh repo view "$slug" >/dev/null 2>&1 && return
  ask "GitHub에 공개 저장소 $slug 를 만들까요?" || die "취소했습니다."
  gh repo create "$slug" --public --description "YouTube to MP3/MP4 for Android, on-device (yt-dlp)"
}

make_keys() {
  local set
  set=$(gh secret list -R "$slug" --json name -q '.[].name')
  if grep -qx SIGNING_KEYSTORE_B64 <<<"$set" && grep -qx SIGNING_PASSWORD <<<"$set"; then return; fi
  if [ ! -f "$keys/release.jks" ]; then
    command -v keytool >/dev/null || pkg install -y openjdk-17
    mkdir -p "$keys"; chmod 700 "$keys"
    (umask 077; od -An -N24 -tx1 /dev/urandom | tr -d ' \n' > "$keys/password")
    keytool -genkeypair -keystore "$keys/release.jks" -storetype PKCS12 -alias "$name" \
      -keyalg RSA -keysize 3072 -validity 18250 -dname "CN=Dama" -storepass:file "$keys/password"
    chmod 600 "$keys/release.jks"
    echo "서명 키를 만들었습니다. $keys 폴더를 백업하세요. 잃어버리면 덮어쓰기 업데이트를 못 합니다."
  fi
  base64 < "$keys/release.jks" | tr -d '\n' | gh secret set SIGNING_KEYSTORE_B64 -R "$slug"
  gh secret set SIGNING_PASSWORD -R "$slug" < "$keys/password"
}

push() {
  local zip old new
  zip=$(ls -t "$down/$name"-source*.zip 2>/dev/null | head -n1 || true)
  [ -n "$zip" ] || die "Download 폴더에 $name-source zip이 없습니다."
  make_repo
  make_keys
  if [ ! -d "$repo/.git" ]; then
    mkdir -p "$(dirname "$repo")"
    git clone -q "https://github.com/$slug.git" "$repo"
    git -C "$repo" symbolic-ref HEAD refs/heads/main
    git -C "$repo" config user.name "$user"
    # 공개 저장소에 실제 이메일이 남지 않게 한다.
    git -C "$repo" config user.email "$(gh api user -q .id)+$user@users.noreply.github.com"
  fi
  cd "$repo"
  [ -z "$(git status --porcelain)" ] || die "커밋하지 않은 변경이 있어 멈춥니다: $repo"
  if git ls-remote --exit-code -q origin refs/heads/main >/dev/null; then git pull -q --ff-only origin main; fi

  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  unzip -q "$zip" -d "$tmp"
  [ -f "$tmp/$name/settings.gradle.kts" ] || die "zip 구조가 예상과 다릅니다."
  old=$(ver "$repo"); new=$(ver "$tmp/$name")
  echo "파일: $(basename "$zip")"
  echo "버전: ${old:-없음} → $new"
  git ls-files -z | xargs -0 -r rm -f --
  cp -R "$tmp/$name/." "$repo/"
  git add -A
  if git diff --cached --quiet; then echo "이미 올라간 내용과 같습니다."; return; fi
  git diff --cached --stat | tail -n 15
  if ! ask "$slug 에 올릴까요?"; then
    if git rev-parse -q --verify HEAD >/dev/null; then git reset -q --hard HEAD
    else git rm -rqf --cached . && git clean -qfdx; fi
    echo "취소했습니다."; exit 0
  fi
  git commit -qm "v$new"
  git push -q -u origin HEAD:main || die "올리지 못했습니다. workflow 권한 오류라면: gh auth refresh -h github.com -s workflow 후 git -C $repo push -u origin HEAD:main"
  echo "올렸습니다."
}

# $1: 브랜치나 태그 이름. 그 커밋의 빌드가 끝날 때까지 기다리고 id에 넣는다.
wait_build() {
  local sha
  sha=$(git -C "$repo" rev-parse HEAD); id=""
  for _ in $(seq 12); do
    id=$(gh run list -R "$slug" -w apk.yml -b "$1" -c "$sha" -L 1 --json databaseId -q '.[0].databaseId // empty')
    [ -n "$id" ] && break
    sleep 5
  done
  [ -n "$id" ] || die "빌드를 찾지 못했습니다: https://github.com/$slug/actions"
  gh run watch "$id" -R "$slug" --exit-status || {
    gh run view "$id" -R "$slug" --log-failed | tail -n 60
    die "빌드 실패. 위 내용을 붙여 주세요."
  }
}

# 진행률을 보여 주고, 끊기거나 멈추면 받은 곳부터 잇는다. 중간에 꺼도 다음 실행에서 이어진다.
fetch() {
  mkdir -p "$(dirname "$2")"
  find "$(dirname "$2")" -name '*.zip' ! -name "$1.zip" -delete
  for _ in $(seq 100); do
    if [ -s "$2" ] && unzip -tqq "$2" >/dev/null 2>&1; then return; fi
    curl -fL --progress-bar -C - --speed-limit 1000 --speed-time 20 \
      -H "Authorization: Bearer $(gh auth token 2>/dev/null)" \
      -o "$2" "https://api.github.com/repos/$slug/actions/artifacts/$1/zip" && return
    echo "연결이 끊겨 이어받습니다."
    sleep "${DAMA_WAIT:-3}"
  done
  die "내려받지 못했습니다. 네트워크를 확인하고 dama.sh apk 를 실행하세요."
}

# 저장소에 새 스크립트가 있으면 실행 중인 이 파일을 다음 실행부터 바꾼다.
refresh() {
  cmp -s "$repo/tools/dama.sh" "$self" && return
  cp "$repo/tools/dama.sh" "$self.new" && chmod +x "$self.new" && mv "$self.new" "$self"
  echo "dama.sh를 새 버전으로 바꿨습니다."
}

apk() {
  local out file zip art
  wait_build main
  art=$(gh api "repos/$slug/actions/runs/$id/artifacts" -q ".artifacts[] | select(.name == \"$name-apk\") | .id" | head -n1)
  [ -n "$art" ] || die "빌드에 APK가 없습니다: https://github.com/$slug/actions/runs/$id"
  zip="$HOME/.cache/$name/$art.zip"
  fetch "$art" "$zip"
  out=$(mktemp -d)
  unzip -q "$zip" -d "$out" || { rm -f "$zip"; die "받은 파일이 손상됐습니다. dama.sh apk 로 다시 받으세요."; }
  (cd "$out" && sha256sum -c --quiet SHA256SUMS) || { rm -f "$zip"; die "받은 파일이 손상됐습니다. dama.sh apk 로 다시 받으세요."; }
  file=$(basename "$out"/*.apk)
  cp "$out/$file" "$down/$file"; rm -rf "$out" "$zip"
  echo "저장했습니다: Download/$file"
  if command -v termux-open >/dev/null && ask "지금 설치할까요?"; then termux-open "$down/$file"; fi
}

release() {
  local tag
  cd "$repo"
  [ -z "$(git status --porcelain)" ] || die "커밋하지 않은 변경이 있어 멈춥니다: $repo"
  git fetch -q origin main --tags
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || die "GitHub의 main과 다릅니다."
  tag="v$(ver "$repo")"
  if git ls-remote --exit-code -q origin "refs/tags/$tag" >/dev/null; then die "$tag 는 이미 공개했습니다. 버전을 올리세요."; fi
  [ -s "notes/${tag#v}.md" ] || die "notes/${tag#v}.md 가 없습니다."
  cat "notes/${tag#v}.md"; echo
  ask "$tag 를 누구나 받을 수 있게 공개할까요?" || die "취소했습니다."
  git tag -f "$tag" >/dev/null
  git push -q origin "$tag"
  wait_build "$tag"
  echo "공개했습니다: https://github.com/$slug/releases/tag/$tag"
}

site() {
  if ! gh api "repos/$slug/pages" >/dev/null 2>&1; then
    ask "$slug 의 웹페이지를 누구나 볼 수 있게 켤까요?" || die "취소했습니다."
    gh api -X POST "repos/$slug/pages" -f build_type=workflow >/dev/null
  fi
  local before run
  before=$(gh run list -R "$slug" -w pages.yml -L 1 --json databaseId -q '.[0].databaseId // 0')
  gh workflow run pages.yml -R "$slug" --ref main
  for _ in $(seq 12); do
    sleep "${DAMA_WAIT:-5}"
    run=$(gh run list -R "$slug" -w pages.yml -L 1 --json databaseId -q '.[0].databaseId // 0')
    [ "$run" != "$before" ] && break
  done
  [ "$run" != "$before" ] || die "웹페이지 작업을 찾지 못했습니다: https://github.com/$slug/actions"
  gh run watch "$run" -R "$slug" --exit-status || { gh run view "$run" -R "$slug" --log-failed | tail -n 40; die "웹페이지를 올리지 못했습니다."; }
  echo "올렸습니다: $(gh api "repos/$slug/pages" -q .html_url)"
}

domain() {
  local host="${1:-}" now state reason
  now=$(gh api "repos/$slug/pages" -q '.cname // empty' 2>/dev/null) || die "먼저 dama.sh site 를 실행하세요."
  host="${host:-$now}"
  [[ "$host" =~ ^[a-z0-9-]+(\.[a-z0-9-]+)+$ ]] || die "도메인을 적어 주세요. 예: dama.sh domain dama.wkim.dev"
  if [ "$host" != "$now" ]; then
    gh api -X PUT "repos/$slug/pages" -f "cname=$host" >/dev/null
    cat <<TEXT
GitHub에 $host 를 등록했습니다. 이제 도메인을 관리하는 곳(DNS)에 추가하세요.

  종류    CNAME
  호스트  ${host%%.*}
  값      $(tr '[:upper:]' '[:lower:]' <<<"$user").github.io

추가한 뒤 dama.sh domain 을 다시 실행하면 상태를 확인하고 HTTPS를 켭니다.
TEXT
    return
  fi
  state=$(gh api "repos/$slug/pages" -q '.https_certificate.state // "없음"')
  if reason=$(gh api -X PUT "repos/$slug/pages" -F https_enforced=true 2>&1 >/dev/null); then
    echo "연결됐습니다: https://$host"
  else
    echo "아직 준비 중입니다(인증서 상태: $state). DNS를 추가한 뒤 최대 24시간 걸립니다. 나중에 다시 실행하세요."
    echo "GitHub의 답: $reason"
    curl -sSI -m 15 "https://$host" 2>&1 | head -n 1 || true
  fi
}

case "${1:-all}" in
  all)     setup; push; refresh; apk ;;
  apk)     setup; [ -d "$repo/.git" ] || die "먼저 dama.sh 를 실행하세요."; apk ;;
  site)    setup; site ;;
  domain)  setup; domain "${2:-}" ;;
  release) setup; [ -d "$repo/.git" ] || die "먼저 dama.sh 를 실행하세요."; release ;;
  *)       sed -n '2,7p' "$0" ;;
esac
