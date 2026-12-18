"""把已下载的 Unicode Unihan.zip 转成正式服务使用的普通话注音表。"""

import argparse
from pathlib import Path
import unicodedata
from zipfile import ZipFile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with ZipFile(args.archive) as archive:
        readings = archive.read("Unihan_Readings.txt").decode("utf-8")
    rows = []
    for line in readings.splitlines():
        if not line.startswith("U+"):
            continue
        code, field, value = line.split("\t")
        if field != "kMandarin":
            continue
        # 双读音次序为简体、繁体。默认采用第一个；常用词由上下文词表校正。
        plain = unicodedata.normalize("NFD", value.split()[0]).replace("u\u0308", "v")
        plain = "".join(c for c in plain if not unicodedata.combining(c))
        if not plain.isascii() or not plain.isalpha() or not plain.islower():
            raise ValueError(f"无效的普通话注音 {code}")
        rows.append((int(code[2:], 16), plain))
    args.output.write_text("".join(f"{chr(code)}\t{value}\n" for code, value in sorted(rows)), encoding="utf-8")


if __name__ == "__main__":
    main()
