"""仅生成本次 OpenAPI 的扁平传输类型，遇到未支持结构直接失败。"""
import argparse
import json
from pathlib import Path
import re
import subprocess

SPEC = Path("api/openapi/v1.json")
TYPES = {"integer": ("int", "number", "Int"), "boolean": ("bool", "boolean", "Boolean"),
         "string": ("string", "string", "String")}


# v1 只接受可直接用作三端属性的名称，避开 JS 原型成员和 Kotlin 硬关键字。
RESERVED = {
    "constructor", "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable",
    "toLocaleString", "toString", "valueOf",
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if",
    "in", "interface", "is", "null", "object", "package", "return", "super", "this",
    "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
}

# 旧读者依赖的 v1 最低保证，独立于可重新生成的代码。问号表示可省略。
V1 = {
    "ServiceInfo": {"apiVersion": "string", "version": "string", "audio": "boolean",
                    "transcode": "boolean?", "relay": "boolean?"},
    "Problem": {"status": "integer", "code": "string", "detail": "string", "requestId": "string"},
}


def compatible(name, schema):
    if schema.keys() - {"type", "description", "required", "properties"}:
        raise ValueError(f"不支持的对象约束 {name}")
    fields = schema["properties"]
    required = set(schema["required"])
    if schema["type"] != "object" or not required <= fields.keys():
        raise ValueError(f"{name} 对象或必填字段无效")
    for key, expected in V1[name].items():
        mandatory = not expected.endswith("?")
        if (fields.get(key, {}).get("type") != expected.rstrip("?")
                or (key in required) != mandatory):
            raise ValueError(f"与 v1 不兼容 {name}.{key}")
    if required - V1[name].keys():
        raise ValueError(f"{name} 新字段必须可选")


def generate(doc):
    header = "// 由 scripts/contract/generate.py 生成，请勿手改。\n"
    go = header + "package main\n"
    ts = header
    kt = header + "import org.json.JSONObject\n"
    responses = doc["paths"]["/v1/info"]["get"]["responses"]
    expected = {"200": "ServiceInfo", "503": "Problem"}
    if responses.keys() != expected.keys():
        raise ValueError("v1 响应状态码变化")
    for code, name in expected.items():
        # OpenAPI 3.1 的 $ref 同级约束也会生效，本生成器只接受纯引用。
        response = responses[code]["content"]["application/json"]["schema"]
        if response != {"$ref": "#/components/schemas/" + name} or doc["openapi"] != "3.1.0":
            raise ValueError(f"{code} 响应契约必须直接引用 {name}")
        schema = doc["components"]["schemas"][name]
        fields = schema["properties"]
        required = set(schema["required"])
        compatible(name, schema)
        go += f"\ntype {name} struct {{\n"
        ts += f"\nexport interface {name} {{\n"
        kt += f"\ndata class {name}(\n"
        checks, args = [], []
        for key, spec in fields.items():
            if spec.keys() - {"type", "description"}:
                raise ValueError(f"不支持的字段约束 {name}.{key}")
            if key in RESERVED or not re.fullmatch("[a-z][a-zA-Z0-9]*", key):
                raise ValueError(f"不支持的字段名 {name}.{key}")
            g, t, k = TYPES[spec["type"]]
            opt = key not in required
            tag = key + (",omitempty" if opt else "")
            ident = {"apiVersion": "APIVersion", "requestId": "RequestID"}.get(key, key[0].upper() + key[1:])
            go += f' {ident} {"*" if opt else ""}{g} `json:"{tag}"`\n'
            ts += f'  {key}{"?" if opt else ""}: {t}\n'
            kt += f'    val {key}: {k}{"?" if opt else ""},\n'
            cond = f'typeof o.{key} === "{t}"'
            if t == "number":
                cond = f"Number.isInteger(o.{key})"
            checks.append(f"(o.{key} === undefined || {cond})" if opt else cond)
            val = f'o.get("{key}") as {k}'
            args.append(f'if (o.has("{key}")) {val} else null' if opt else val)
        go += "}\n"
        ts += "}\n" + f"export function read{name}(value: unknown): {name} {{\n"
        ts += "  const o = value as Record<string, unknown>\n  if (!o || !("
        ts += " &&\n      ".join(checks) + ')) throw Error("契约不匹配")\n'
        ts += f"  return value as {name}\n}}\n"
        kt += f")\nfun read{name}(o: JSONObject) = {name}(\n    "
        kt += ",\n    ".join(args) + "\n)\n"
    return {Path("server/cmd/p0/wire.go"): subprocess.check_output(["gofmt"], input=go, text=True),
            Path("admin/contract/wire.ts"): ts, Path("android/contract/Wire.kt"): kt}


def check(spec, write=False):
    for path, text in generate(json.loads(spec.read_text())).items():
        if write:
            path.write_text(text)
        elif path.read_text() != text:
            raise ValueError(f"生成结果漂移 {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--spec", type=Path, default=SPEC)
    args = parser.parse_args()
    try:
        check(args.spec, args.write)
    except (KeyError, TypeError, ValueError) as exc:
        parser.error(str(exc))
