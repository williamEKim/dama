#!/data/data/com.termux/files/usr/bin/bash
# 앱 서명 키 폴더(~/.앱이름/release.jks)를 암호로 잠가 Documents에 백업한다.
#   keys-backup.sh               백업
#   keys-backup.sh restore 파일   홈에 되돌리기 (이미 있는 폴더는 건드리지 않음)
set -euo pipefail
umask 077

docs="${KEYS_DOCS:-/storage/emulated/0/Documents}"
dest="$docs/keys-backup"
die() { echo "오류: $*" >&2; exit 1; }
lock() { openssl enc "$@" -aes-256-cbc -pbkdf2 -iter 600000 -md sha256 -pass fd:3 3<<<"$pass"; }

command -v openssl >/dev/null || pkg install -y openssl-tool
command -v tar >/dev/null || pkg install -y tar
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
file="${2:+$(realpath -m "$2")}" # 홈으로 옮기기 전에 경로를 정한다
cd "$HOME"

case "${1:-backup}" in
backup)
  [ -w "$docs" ] || { termux-setup-storage; die "저장소 권한을 허용한 뒤 다시 실행하세요."; }
  dirs=()
  for key in .[!.]*/release.jks; do [ -f "$key" ] && dirs+=("${key%/*}"); done
  [ ${#dirs[@]} -gt 0 ] || die "서명 키 폴더를 찾지 못했습니다."
  echo "백업할 폴더: ${dirs[*]}"
  read -rsp "백업 암호(12자 이상): " pass; echo
  [ ${#pass} -ge 12 ] || die "암호가 너무 짧습니다."
  read -rsp "한 번 더: " again; echo
  [ "$pass" = "$again" ] || die "암호가 다릅니다."

  tar -czf "$tmp/keys.tgz" -- "${dirs[@]}"
  mkdir -p "$dest"
  out="$dest/keys-$(date +%Y%m%d-%H%M%S).tgz.enc"
  lock < "$tmp/keys.tgz" > "$out"
  # 저장된 파일을 다시 풀어 원본과 같은지 확인한다.
  lock -d < "$out" | cmp -s - "$tmp/keys.tgz" || { rm -f "$out"; die "백업 확인에 실패해 지웠습니다."; }
  echo "백업하고 확인했습니다: Documents/keys-backup/$(basename "$out")"
  echo "암호를 잊으면 되살릴 수 없습니다. 이 파일을 다른 기기나 클라우드에도 복사해 두세요."
  ;;
restore)
  [ -f "$file" ] || die "백업 파일을 적어 주세요."
  read -rsp "백업 암호: " pass; echo
  lock -d < "$file" > "$tmp/keys.tgz" 2>/dev/null && tar -xzf "$tmp/keys.tgz" -C "$tmp" 2>/dev/null \
    || die "암호가 틀렸거나 파일이 손상됐습니다."
  for key in "$tmp"/.[!.]*/release.jks; do
    dir=$(basename "$(dirname "$key")")
    if [ -e "$HOME/$dir" ]; then echo "건너뜀(이미 있음): ~/$dir"
    else cp -R "$tmp/$dir" "$HOME/$dir"; chmod 700 "$HOME/$dir"; echo "되살림: ~/$dir"; fi
  done
  ;;
*) sed -n '2,4p' "$0" ;;
esac
