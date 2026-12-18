"""仅暂停下一次工具调用，让并发测试能在指定阶段执行操作。"""
from contextlib import contextmanager
import time


class ToolGate:
    def __init__(self, root):
        self.root = root
        self.tool = root / "gated-ffmpeg"
        self.tool.write_text("""#!/bin/sh
cd "$(dirname "$0")" || exit 1
if mv armed entered 2>/dev/null; then
    n=0
    while [ ! -f release ]; do
        n=$((n+1))
        [ "$n" -lt 400 ] || exit 1
        sleep 0.02
    done
fi
exec ffmpeg "$@"
""")
        self.tool.chmod(0o700)

    @contextmanager
    def pause(self):
        (self.root / "armed").touch()
        try:
            yield self.wait
        finally:
            (self.root / "release").touch()

    def wait(self):
        deadline = time.monotonic() + 5
        while not (self.root / "entered").exists():
            if time.monotonic() >= deadline:
                raise TimeoutError("未进入受控音频工具")
            time.sleep(.02)
