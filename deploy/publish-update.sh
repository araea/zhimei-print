#!/usr/bin/env bash
# GitHub 已发布的 APK 先经签名、版本、摘要核验，再上传并由 HTTPS 回读。
# 云端边缘（Caddy）路由支持原子替换与失败回滚；发布后校验缓存与类型响应头。
set -euo pipefail
cd "$(dirname "$0")/.."
host="${ZHIMEI_SSH_HOST:-bot}"
version=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
code=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' AndroidManifest.xml)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && $code =~ ^[1-9][0-9]*$ ]]
apk="ZhimeiPrint-$version.apk"
base=https://120.26.241.127/zhimei-print
dir=/var/www/zhimei-print
cert=8178aa0e7e9f9460a1f7ecb8d6e701680d798e6b0ebb7b1f28cb7400e84d69ed
apksigner verify --print-certs "build/$apk" | grep -F "certificate SHA-256 digest: $cert" >/dev/null
aapt2 dump badging "build/$apk" | grep -F "package: name='com.zhimei.print' versionCode='$code' versionName='$version'" >/dev/null
sha=$(sha256sum "build/$apk" | cut -d' ' -f1)
size=$(stat -c%s "build/$apk")
gh release view "v$version" --repo araea/zhimei-print --json isDraft,isPrerelease,assets |
    jq -e --arg name "$apk" --arg digest "sha256:$sha" \
    '(.isDraft == false and .isPrerelease == false) and any(.assets[]; .name == $name and .digest == $digest)' >/dev/null
jq -n --arg name "$version" --argjson code "$code" --argjson size "$size" --arg sha "$sha" \
    '{package:"com.zhimei.print", versionName:$name, versionCode:$code, size:$size, sha256:$sha}' >build/latest.json

# 1) 边缘路由：先把标准输入完整落到临时文件（不能用 cmp - 比较，它会消耗 stdin），
#    再校验 Caddy 配置并原子替换、reload；任何一步失败都回滚到旧路由。
ssh "$host" 'set -eu
route=/etc/caddy/routes/36-zhimei-print.caddy
install -d -m 0755 /var/www/zhimei-print
tmp=$(mktemp /etc/caddy/routes/.zhimei.XXXXXXXX)
backup=$(mktemp /etc/caddy/routes/.zhimei-old.XXXXXXXX)
trap '\''rm -f "$tmp" "$backup"'\'' EXIT
cat > "$tmp"
chown root:caddy "$tmp"
chmod 640 "$tmp"
if test -e "$route" && cmp -s "$route" "$tmp"; then exit 0; fi
had_old=0
if test -e "$route"; then cp -p "$route" "$backup"; had_old=1; fi
mv "$tmp" "$route"
if ! caddy validate --envfile /etc/caddy/edge.env --config /etc/caddy/Caddyfile >/dev/null 2>&1 ||
   ! systemctl reload caddy; then
    if test "$had_old" = 1; then cp -p "$backup" "$route"; else rm -f "$route"; fi
    systemctl reload caddy >/dev/null 2>&1 || true
    echo "路由验证失败，已还原原配置" >&2
    exit 1
fi' <deploy/36-zhimei-print.caddy

# 2) 版本化 APK：上传到临时文件、校验摘要、原子改名；同名文件必须字节一致。
ssh "$host" "set -eu
cd $dir
tmp=\$(mktemp .apk.XXXXXXXX)
trap 'rm -f \"\$tmp\"' EXIT
cat >\"\$tmp\"
echo '$sha  '\"\$tmp\" | sha256sum -c -
chmod 644 \"\$tmp\"
if test -f $apk; then cmp $apk \"\$tmp\"; else mv \"\$tmp\" $apk; fi" <"build/$apk"
curl -fsS --retry 2 --max-time 30 "$base/$apk" | cmp - "build/$apk"

# 3) 更新清单：flock 串行、版本只增不减、原子替换后公网回读一致。
ssh "$host" "set -eu
cd $dir
exec 9>.publish.lock
flock -x 9
tmp=\$(mktemp .manifest.XXXXXXXX)
trap 'rm -f \"\$tmp\"' EXIT
cat >\"\$tmp\"
python3 -c 'import os,json; assert not os.path.exists(\"latest.json\") or json.load(open(\"latest.json\"))[\"versionCode\"] <= $code'
chmod 644 \"\$tmp\"
mv \"\$tmp\" latest.json" <build/latest.json
curl -fsS --retry 2 --max-time 30 "$base/latest.json" | cmp - build/latest.json

# 4) 云端特化验收：清单 no-cache、APK 一年 immutable、类型正确。
curl -fsSI --retry 2 --max-time 30 "$base/latest.json" | tr -d '\r' |
    grep -qi '^cache-control: no-cache, max-age=0, must-revalidate$'
curl -fsSI --retry 2 --max-time 30 "$base/$apk" | tr -d '\r' |
    grep -qi '^cache-control: public, max-age=31536000, immutable$'
curl -fsSI --retry 2 --max-time 30 "$base/$apk" | tr -d '\r' |
    grep -qi '^content-type: application/vnd.android.package-archive$'
curl -fsSI --retry 2 --max-time 30 "$base/$apk" | tr -d '\r' |
    grep -qi "^content-security-policy: default-src 'none'; frame-ancestors 'none'$"
echo "已发布 $apk"
