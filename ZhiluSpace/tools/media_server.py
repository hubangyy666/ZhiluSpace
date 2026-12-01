#!/usr/bin/env python3
"""
本地视频服务（支持 HTTP Range），用于演示：
  - 在线播放 + ExoPlayer LRU 缓存
  - WorkManager 离线下载的断点续传（Range 请求返回 206）

用法：
  1. 在工程目录运行 python tools/download_sample_media.py --lecture 1。
  2. python tools/media_server.py ../media 8000
  3. adb -s YOUR_DEVICE_SERIAL reverse tcp:8000 tcp:8000
  4. App 默认访问 http://127.0.0.1:8000/；模拟器重启或重新连接后需重新执行 adb reverse。
默认只监听本机回环地址；若需局域网访问，可传 --bind 0.0.0.0 并覆盖构建参数 mediaBaseUrl。

为什么不直接用 `python -m http.server`？它不支持 Range，下载断点续传无法验证（服务端只会返回 200，
DownloadWorker 会走"服务端不支持 Range → 从头下载"的分支）。
可选参数 --throttle KBps 用于限速，方便在下载到一半时杀进程/断网，验证续传。
"""
import argparse
import os
import re
import time
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from functools import partial

THROTTLE_KBPS = 0


class RangeHandler(SimpleHTTPRequestHandler):
    def send_head(self):
        path = self.translate_path(self.path)
        if not os.path.isfile(path):
            return super().send_head()
        size = os.path.getsize(path)
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        if rng:
            m = re.match(r"bytes=(\d*)-(\d*)", rng)
            if not m:
                self.send_error(400)
                return None
            if m.group(1):
                start = int(m.group(1))
            if m.group(2):
                end = min(int(m.group(2)), size - 1)
            if start >= size:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{size}")
                self.end_headers()
                return None
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            self.send_response(200)
        self.send_header("Content-Type", self.guess_type(path))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        f = open(path, "rb")
        f.seek(start)
        self._remaining = end - start + 1
        return f

    def copyfile(self, source, outputfile):
        remaining = getattr(self, "_remaining", None)
        chunk = 64 * 1024
        while remaining is None or remaining > 0:
            n = chunk if remaining is None else min(chunk, remaining)
            buf = source.read(n)
            if not buf:
                break
            outputfile.write(buf)
            if remaining is not None:
                remaining -= len(buf)
            if THROTTLE_KBPS > 0:
                time.sleep(len(buf) / 1024 / THROTTLE_KBPS)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("directory")
    p.add_argument("port", nargs="?", type=int, default=8000)
    p.add_argument("--bind", default="127.0.0.1", help="监听地址，默认仅本机")
    p.add_argument("--throttle", type=int, default=0, help="限速 KB/s，0 表示不限速")
    a = p.parse_args()
    THROTTLE_KBPS = a.throttle
    server = ThreadingHTTPServer((a.bind, a.port), partial(RangeHandler, directory=a.directory))
    print(f"serving {a.directory} on {a.bind}:{a.port} (throttle={a.throttle}KB/s)", flush=True)
    server.serve_forever()
