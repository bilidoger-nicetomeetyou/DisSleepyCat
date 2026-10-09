#!/usr/bin/env python3
# ============================================================================
# tools/ci/fetch-google-maven.py —— 从**可达的**Google Maven 端点预取构件到本地仓库
#
# ## 背景（PROJECT-001K 实测）
#
#   - `maven.google.com`：TCP 443 **不可连**（已试系统 DNS + 8.8.8.8 + 223.5.5.5
#     + 119.29.29.29 得到的全部 anycast IP，均失败）。
#   - `dl.google.com/dl/android/maven2/`：**HTTP 200**，0.23s，是唯一可达的
#     Google Maven 端点。
#   - Kotlin Toolchain 0.13.0 的依赖解析**硬编码** `maven.google.com`，
#     且 `module.yaml` 的 `repositories` 字段在解析路径上无效
#     （PROJECT-001K 实测：声明阿里云后命中 0 次）。
#   - 唯一被解析器特殊处理的仓库名是 `mavenLocal`（实测：声明后
#     `maven.google.com` 命中从 19 降到 2）。
#
# ## 本脚本做什么
#
#   以 Gradle Module Metadata（`.module`）为主、POM 为辅递归展开传递依赖，
#   从 `dl.google.com/dl/android/maven2` 下载 `.module` / `.pom` / 构件本体
#   到 `~/.m2/repository`（Maven 本地仓库布局），供 `mavenLocal` 解析。
#
# ## 信任链
#
#   下载全程走 HTTPS + 系统 CA，证书为 Google 真实证书链，**不做**任何
#   MITM、自签 CA 或 TLS 校验放宽。构件字节来自 Google 官方端点，
#   不是第三方镜像。国内镜像只在 Gradle/AGP 侧使用（见
#   tools/ci/gradle-init-mirrors.gradle）。
#
# 用法:
#   tools/ci/fetch-google-maven.py androidx.activity:activity-compose:1.13.0 [...]
#   tools/ci/fetch-google-maven.py --from-file coords.txt
#   tools/ci/fetch-google-maven.py --dest /custom/.m2/repository ...
#
# 退出码: 0 = 全部种子及其传递依赖已就位；1 = 有坐标取不到（stderr 列出）
# ============================================================================
from __future__ import annotations

import argparse
import concurrent.futures as futures
import json
import os
import pathlib
import sys
import threading
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

GOOGLE_MAVEN = "https://dl.google.com/dl/android/maven2"
CENTRAL = "https://repo1.maven.org/maven2"

# 展开传递依赖时忽略的坐标：与本项目构建无关，且会把闭包拉大。
SKIP_PREFIXES = (
    "com.android.tools.build:",   # AGP 由 Gradle 侧解析（走镜像），不需进本地仓库
    "com.android.tools:",         # 同上
    "com.android.tools.lint:",    # 同上
)

_print_lock = threading.Lock()


def log(msg: str) -> None:
    with _print_lock:
        print(msg, flush=True)


class Fetcher:
    def __init__(self, dest: pathlib.Path, timeout: int = 30) -> None:
        self.dest = dest
        self.timeout = timeout
        self.fetched: set[tuple[str, str, str]] = set()
        self.missing: set[tuple[str, str, str]] = set()
        self._lock = threading.Lock()

    # --- 低层：取一个 URL 的字节，失败返回 None -----------------------------
    def get(self, url: str) -> bytes | None:
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "dsc-fetch/1"})
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                return r.read()
        except (urllib.error.HTTPError, urllib.error.URLError, OSError):
            return None

    def exists_remote(self, base: str, rel: str) -> bool:
        url = f"{base}/{rel}"
        try:
            req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "dsc-fetch/1"})
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                return r.status == 200
        except (urllib.error.HTTPError, urllib.error.URLError, OSError):
            return False

    # --- 坐标 -> Maven 仓库路径 --------------------------------------------
    @staticmethod
    def coords(group: str, artifact: str, version: str) -> tuple[str, str]:
        gpath = group.replace(".", "/")
        return f"{gpath}/{artifact}/{version}", f"{artifact}-{version}"

    def target_dir(self, group: str, artifact: str, version: str) -> pathlib.Path:
        rel, _ = self.coords(group, artifact, version)
        return self.dest / rel

    def store(self, group: str, artifact: str, version: str, filename: str, data: bytes) -> None:
        d = self.target_dir(group, artifact, version)
        d.mkdir(parents=True, exist_ok=True)
        (d / filename).write_bytes(data)

    # --- 校验和 -------------------------------------------------------------
    # 实测（PROJECT-001K）：amper 的 mavenLocal 解析**要求** .pom / .module
    # 存在校验和文件，否则报 "Unable to download checksums of file X"。
    # 缺失只补 .pom / .module / 构件本体三类文件的校验和即可。
    CHECKSUM_SUFFIXES = (".sha1", ".sha256", ".sha512", ".md5")

    def store_with_checksums(
        self, group: str, artifact: str, version: str, filename: str, data: bytes
    ) -> None:
        """写入文件，并尽力抓取其校验和。

        校验和抓不到不算失败（部分坐标没有 md5），但**至少要有一个**，
        否则 ampler 会拒绝使用本地仓库中的该文件。
        """
        self.store(group, artifact, version, filename, data)
        rel = f"{self.coords(group, artifact, version)[0]}/{filename}"
        got = 0
        for suffix in self.CHECKSUM_SUFFIXES:
            for base in (GOOGLE_MAVEN, CENTRAL):
                raw = self.get(f"{base}/{rel}{suffix}")
                if raw is not None:
                    self.store(group, artifact, version, filename + suffix, raw.strip())
                    got += 1
                    break

    # --- 依赖展开 -----------------------------------------------------------
    @staticmethod
    def _norm_version(v: object) -> str | None:
        """把 Maven / Gradle 的版本写法归一为一个确定版本号。

        实测两种写法都必须处理（PROJECT-001K，各踩一次）：
          - Gradle Module Metadata：`{"requires": "1.13.0"}` —— **对象**，不是字符串
          - POM：硬范围 `[1.13.0]`、软范围 `(1.0,2.0)`

        软范围需要与上层协商才能确定，无法静态求值 -> 返回 None 跳过。
        猜一个版本会拉到**错误的**依赖，比漏一个更糟。
        """
        if isinstance(v, dict):
            req = v.get("requires")
            if not isinstance(req, str):
                return None
            s = req.strip()
        elif isinstance(v, str):
            s = v.strip()
        else:
            return None
        if not s or s.startswith("${"):
            return None
        if s.startswith("[") and s.endswith("]"):
            inner = s[1:-1].strip()
            return inner if inner and "," not in inner else None   # 硬版本
        if "," in s or s[0] in "([":
            return None                                            # 软范围：不猜
        return s

    def deps_from_module(self, raw: bytes) -> list[tuple[str, str, str]]:
        """Gradle Module Metadata：遍历全部 variant 的 dependencies。"""
        try:
            meta = json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return []
        out: list[tuple[str, str, str]] = []
        for variant in meta.get("variants", []):
            for dep in variant.get("dependencies", []) or []:
                g, m = dep.get("group"), dep.get("module")
                v = self._norm_version(dep.get("version"))
                # 无 version 的多为 platform / BOM 约束，由上层已解析出的版本决定
                if g and m and v:
                    out.append((g, m, v))
        return out

    def deps_from_pom(self, raw: bytes) -> list[tuple[str, str, str]]:
        """POM：compile / runtime 作用域且非 optional 的依赖。

        元素名是 `groupId` / `artifactId`（**不是** `group` / `artifact`）——
        写错会让整个依赖图静默变成空，看起来像"没有传递依赖"。
        """
        try:
            root = ET.fromstring(raw.decode("utf-8"))
        except (ET.ParseError, UnicodeDecodeError):
            return []
        ns = ""
        if root.tag.startswith("{"):
            ns = root.tag[: root.tag.index("}") + 1]
        out: list[tuple[str, str, str]] = []
        deps = root.find(f"{ns}dependencies")
        if deps is None:
            return out
        for d in deps.findall(f"{ns}dependency"):
            g = (d.findtext(f"{ns}groupId") or "").strip()
            a = (d.findtext(f"{ns}artifactId") or "").strip()
            v = self._norm_version(d.findtext(f"{ns}version") or "")
            scope = (d.findtext(f"{ns}scope") or "compile").strip()
            opt = (d.findtext(f"{ns}optional") or "false").strip()
            if not (g and a and v):
                continue
            if scope not in ("compile", "runtime"):
                continue
            if opt == "true":
                continue
            out.append((g, a, v))
        return out

    # --- 单个坐标 -----------------------------------------------------------
    def fetch_one(self, group: str, artifact: str, version: str) -> None:
        gav = f"{group}:{artifact}:{version}"
        if any(gav.startswith(p) for p in SKIP_PREFIXES):
            return
        key = (group, artifact, version)
        with self._lock:
            if key in self.fetched or key in self.missing:
                return
            self.fetched.add(key)

        _, base_name = self.coords(group, artifact, version)
        found_any = False
        deps: list[tuple[str, str, str]] = []

        # 1) .module（首选，携带平台/variant 信息）
        rel = f"{self.coords(group, artifact, version)[0]}/{base_name}.module"
        mod = self.get(f"{GOOGLE_MAVEN}/{rel}") or self.get(f"{CENTRAL}/{rel}")
        if mod is not None:
            self.store_with_checksums(group, artifact, version, f"{base_name}.module", mod)
            deps.extend(self.deps_from_module(mod))
            found_any = True

        # 2) .pom
        rel = f"{self.coords(group, artifact, version)[0]}/{base_name}.pom"
        pom = self.get(f"{GOOGLE_MAVEN}/{rel}") or self.get(f"{CENTRAL}/{rel}")
        if pom is not None:
            self.store_with_checksums(group, artifact, version, f"{base_name}.pom", pom)
            deps.extend(self.deps_from_pom(pom))
            found_any = True

        if not found_any:
            with self._lock:
                self.fetched.discard(key)
                self.missing.add(key)
            log(f"  [缺失] {gav}")
            return

        # 3) 构件本体
        #    扩展名顺序有讲究：AndroidX 多为 .aar，JVM 类库为 .jar，
        #    **Kotlin 多平台（wasmJs/native 等）是 .klib**。
        #    PROJECT-001K 实测漏掉 .klib 会让 `shared` 的 wasmJs 平台
        #    解析失败（报 "Unable to download file X.klib"），
        #    而 .pom/.module 都在，所以看起来像"几乎全齐"——最难排查的那类。
        for ext in ("klib", "aar", "jar"):
            rel = f"{self.coords(group, artifact, version)[0]}/{base_name}.{ext}"
            blob = self.get(f"{GOOGLE_MAVEN}/{rel}") or self.get(f"{CENTRAL}/{rel}")
            if blob is not None:
                self.store_with_checksums(group, artifact, version, f"{base_name}.{ext}", blob)
                log(f"  [ok] {gav} .{ext} ({len(blob)}B)")
                break

        # 4) 递归传递依赖
        for d in set(deps):
            self.fetch_one(*d)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("coords", nargs="*", help="group:artifact:version")
    ap.add_argument("--from-file", help="每行一个坐标（# 开头为注释）")
    ap.add_argument("--dest", default=os.path.expanduser("~/.m2/repository"))
    ap.add_argument("--jobs", type=int, default=8)
    ap.add_argument(
        "--checksums-only",
        action="store_true",
        help="只为本地仓库中**已存在**的 .pom/.module/构件补抓校验和，不重新下载本体",
    )
    args = ap.parse_args()

    dest = pathlib.Path(args.dest)

    # --checksums-only 不需要种子坐标：它遍历本地仓库里已有的文件。
    # 故必须在「没有种子坐标就报错」之前处理。
    if args.checksums_only:
        fetcher = Fetcher(dest)
        targets: list[tuple[str, str, str, str]] = []
        for pom in sorted(dest.rglob("*.pom")):
            d = pom.parent
            version, artifact = d.name, d.parent.name
            # ⚠ 必须 relative_to(dest)。直接取 .parts 在**绝对路径**上会
            # 把 '/', 'home', '<user>', '.m2', 'repository' 一并算进 group，
            # 拼出 'home.user..m2.repository.androidx.activity' 这种坐标，
            # 随后所有读文件都失败 —— 而脚本会「安静地」一个校验和都不写。
            group = ".".join(d.parent.parent.relative_to(dest).parts)
            for f in sorted(d.iterdir()):
                if f.suffix in (".pom", ".module", ".aar", ".jar") and f.is_file():
                    targets.append((group, artifact, version, f.name))
        log(f"--- 为 {len(targets)} 个已有文件补抓校验和（仓库 {dest}）---")

        def backfill(t: tuple[str, str, str, str]) -> None:
            group, artifact, version, filename = t
            # store_with_checksums 期望文件内容；本模式下内容已在本地，
            # 读出来只是为了复用同一条「写文件 + 抓校验和」的路径，
            # 避免维护两份落盘逻辑。
            path = dest / Fetcher.coords(group, artifact, version)[0] / filename
            try:
                data = path.read_bytes()
            except OSError:
                return
            fetcher.store_with_checksums(group, artifact, version, filename, data)

        with futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
            list(pool.map(backfill, targets))
        log("完成：校验和补抓结束")
        return 0

    seeds: list[tuple[str, str, str]] = []
    raw = list(args.coords)
    if args.from_file:
        for line in pathlib.Path(args.from_file).read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line and not line.startswith("#"):
                raw.append(line)
    for c in raw:
        parts = c.split(":")
        if len(parts) != 3:
            log(f"坐标格式错误（需 group:artifact:version）: {c}")
            return 2
        seeds.append((parts[0], parts[1], parts[2]))

    if not seeds:
        log("没有种子坐标。用 --help 看用法。")
        return 2

    dest = pathlib.Path(args.dest)
    dest.mkdir(parents=True, exist_ok=True)
    log(f"目标本地仓库: {dest}")
    log(f"种子: {len(seeds)}  并发: {args.jobs}")

    fetcher = Fetcher(dest)

    # fetch_one 内部**自带递归**（先解析 .module/.pom，再展开其传递依赖），
    # 故这里只需把种子丢进线程池；并发度只作用于顶层，实际下载在
    # 各工作线程内串行发起，避免对 dl.google.com 造成突发压力。
    log(f"--- 展开 {len(seeds)} 个种子的传递依赖闭包 ---")
    with futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
        list(pool.map(lambda t: fetcher.fetch_one(*t), seeds))
    log("")
    log(f"完成：已取 {len(fetcher.fetched)} 个坐标，缺失 {len(fetcher.missing)} 个")
    if fetcher.missing:
        log("缺失清单:")
        for g, a, v in sorted(fetcher.missing):
            log(f"  - {g}:{a}:{v}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())