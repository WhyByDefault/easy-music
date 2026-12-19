#!/bin/sh
# 只数编码 exec，透传路径、参数、退出码和信号，不设置门闩或延时。
set -eu
for arg do
    if [ "$arg" = aac ]; then
        printf '%s\n' "$$" >> /lab/encode-pids
        break
    fi
done
exec /usr/bin/ffmpeg "$@"
