#!/bin/sh
set -eu
# 两个容器仅共享无外网的回环网络。随机值只传给此次试验。
: "${P0_BINARY:?指定仓库内的 Linux 可执行文件相对路径}"
: "${LAB_IMAGE:?指定含 Python 与 FFmpeg 的本地测试镜像}"
export AUDIORELAY_API_KEY="$(python3 -c 'import secrets; print(secrets.token_hex(32))')"
relay=$(docker run --rm --pull never --network none -d -e AUDIORELAY_API_KEY \
    -e PYTHONPATH=/fixture -e AUDIORELAY_PROVIDER=synthetic:Synthetic \
    -e AUDIORELAY_PLAYLIST_PARSERS=synthetic:Synthetic -e AUDIORELAY_PLUGIN_AUTODISCOVER=false \
    -v "$PWD/scripts/relay:/fixture:ro" "${RELAY_IMAGE:-ghcr.io/yongchangsong/audiorelay:latest}")
trap 'docker stop "$relay" >/dev/null' EXIT
for i in $(seq 1 30); do
    if docker exec "$relay" python -c 'import urllib.request; urllib.request.urlopen("http://127.0.0.1:8090/v1/health",timeout=2)' 2>/dev/null; then break; fi
    sleep 1
done
docker run --rm --pull never --network "container:$relay" -v "$PWD:/work:ro" -w /work \
    -e AUDIORELAY_API_KEY -e PYTHONPATH=scripts/p0 -e P0_BINARY "$LAB_IMAGE" python3 scripts/relay/real.py
