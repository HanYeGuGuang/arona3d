#!/usr/bin/env bash
# 构建可部署资源：<repo>/dist-deploy
#  - 拉取上游 ARONA3D（Lumi083/ARONA3D）并构建
#  - day.glb / night.glb 按 20 MiB 切成 day.glb.part00/01…，写 glb-parts.json
#  - 其余静态文件原样复制；worker.js 负责把分片拼回完整 /day.glb
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$(cd "$HERE/.." && pwd)/dist-deploy"
UPSTREAM="${UPSTREAM:-$HERE/../ARONA3D}"

if [ ! -f "$UPSTREAM/package.json" ]; then
  echo "==> 克隆上游：https://github.com/Lumi083/ARONA3D"
  rm -rf "$UPSTREAM"
  git clone --depth 1 https://github.com/Lumi083/ARONA3D.git "$UPSTREAM"
fi

cd "$UPSTREAM"
npm ci
npm run check:public
npm run build

rm -rf "$OUT"
cp -r dist "$OUT"

python3 - "$OUT" <<'PY'
import json, os, sys
base = sys.argv[1]
manifest, chunk = {}, 20 * 1024 * 1024
for name in ("day.glb", "night.glb"):
    path = os.path.join(base, name)
    size = os.path.getsize(path)
    parts, i = [], 0
    with open(path, "rb") as f:
        while True:
            data = f.read(chunk)
            if not data:
                break
            pname = f"{name}.part{i:02d}"
            with open(os.path.join(base, pname), "wb") as o:
                o.write(data)
            parts.append({"path": pname, "bytes": len(data)})
            i += 1
    os.remove(path)
    manifest[name] = parts
    print(f"{name}: {size/1048576:.1f} MB -> {len(parts)} parts")
with open(os.path.join(base, "glb-parts.json"), "w") as f:
    json.dump(manifest, f)
PY

echo "--- 最大文件（Cloudflare 单文件上限 25 MiB） ---"
find "$OUT" -type f -printf '%s\t%p\n' | sort -rn | head -3 | awk '{printf "%.1f MB\t%s\n", $1/1048576, $2}'
echo "--- 文件总数 ---"
find "$OUT" -type f | wc -l
