"""OpenAPI 3.1.0 契约校验、兼容性检查与 Go/TypeScript/Kotlin 传输类型生成器。

遇到不支持的 OpenAPI 结构、保留标识符、Go 字段名冲突、循环值引用或破坏性变更时直接失败。
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import re
import shutil
import subprocess

SPEC = Path("api/openapi/v1.json")
BASELINE = Path("api/openapi/v1.baseline.json")

HTTP_METHODS = {"get", "head", "post", "put", "patch", "delete"}
STRING_FORMATS = {"date-time"}
INTEGER_FORMATS = {"int32", "int64"}
ACRONYMS = {"id": "ID", "api": "API", "url": "URL", "uri": "URI", "http": "HTTP"}

# v1 只接受可直接用作三端属性的名称，避开 JS 原型成员、Kotlin 硬关键字和 Go 关键字。
RESERVED = {
    "constructor", "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable",
    "toLocaleString", "toString", "valueOf",
    "as", "break", "case", "chan", "class", "const", "continue", "default",
    "defer", "do", "else", "fallthrough", "false", "for", "fun", "func", "go",
    "goto", "if", "import", "in", "interface", "is", "map", "null", "object",
    "package", "range", "return", "select", "struct", "super", "switch", "this",
    "throw", "true", "try", "type", "typealias", "typeof", "val", "var", "when",
    "while",
}

SCHEMA_NAME_RE = re.compile(r"^[A-Z][a-zA-Z0-9]*$")
FIELD_NAME_RE = re.compile(r"^[a-z][a-zA-Z0-9]*$")
PATH_PARAM_RE = re.compile(r"\{([a-zA-Z][a-zA-Z0-9_]*)\}")
STATUS_CODE_RE = re.compile(r"^[1-5][0-9]{2}$")
TOKEN_RE = re.compile(r"[A-Z]+(?=[A-Z][a-z]|\d|$)|[A-Z]?[a-z]+|\d+")


@dataclass(frozen=True)
class OutputOptions:
    out_dir: Path | None = None
    go_package: str = "contract"
    fixture_layout: bool = False
    targets: frozenset[str] = frozenset({"go", "ts", "kt"})


@dataclass
class SchemaFeatures:
    uses_array: bool = False
    uses_datetime: bool = False
    uses_int64: bool = False
    uses_number: bool = False
    uses_int_bounds: bool = False
    uses_string_helper: bool = False


def go_ident(name: str) -> str:
    tokens = TOKEN_RE.findall(name)
    if not tokens:
        raise ValueError(f"无法转换 Go 标识符 {name}")
    parts = []
    for token in tokens:
        low = token.lower()
        parts.append(ACRONYMS[low] if low in ACRONYMS else token[0].upper() + token[1:])
    return "".join(parts)


def extract_ref(obj: dict, prefix: str, context: str) -> str:
    if not isinstance(obj, dict) or "$ref" not in obj:
        raise ValueError(f"{context} 必须使用 $ref")
    if set(obj.keys()) != {"$ref"}:
        raise ValueError(f"{context} 不能在 $ref 同级添加额外约束")
    ref = obj["$ref"]
    if not isinstance(ref, str) or not ref.startswith(prefix):
        raise ValueError(f"{context} 引用前缀无效: {ref}")
    target = ref[len(prefix):]
    if not target or "/" in target:
        raise ValueError(f"{context} 引用目标无效: {ref}")
    return target


def schema_ref_name(spec: dict) -> str:
    return spec["$ref"].removeprefix("#/components/schemas/")


def validate_bounds(
    context: str,
    spec: dict,
    min_key: str,
    max_key: str,
    *,
    allow_float: bool = False,
    non_negative: bool = False,
) -> None:
    num_types = (int, float) if allow_float else (int,)
    for key in (min_key, max_key):
        if key in spec:
            val = spec[key]
            if not isinstance(val, num_types) or isinstance(val, bool):
                raise ValueError(f"无效的 {key} 约束 {context}")
            if non_negative and val < 0:
                raise ValueError(f"{key} 不能为负数 {context}")
    if min_key in spec and max_key in spec and spec[min_key] > spec[max_key]:
        raise ValueError(f"{min_key} 大于 {max_key} {context}")


def is_binary_schema(spec: dict) -> bool:
    return (
        isinstance(spec, dict)
        and set(spec.keys()) <= {"type", "format", "description"}
        and spec.get("type") == "string"
        and spec.get("format") == "binary"
    )


def is_binary_media(media_type: str) -> bool:
    return (
        media_type in {"application/octet-stream", "multipart/byteranges", "image/jpeg", "image/png"}
        or media_type.startswith("audio/")
    )


def resolve_header(doc: dict, name: str, entry: dict, context: str) -> dict:
    headers = doc.get("components", {}).get("headers", {})
    if "$ref" in entry:
        target = extract_ref(entry, "#/components/headers/", f"{context} 响应头 {name}")
        if target not in headers:
            raise ValueError(f"{context} 引用了未定义响应头 {target}")
        resolved = headers[target]
    else:
        resolved = entry
    validate_header_object(f"{context} 响应头 {name}", resolved)
    return resolved


def validate_header_object(context: str, header: dict) -> None:
    if not isinstance(header, dict):
        raise ValueError(f"{context} 必须是对象")
    extra = set(header.keys()) - {"required", "description", "schema"}
    if extra:
        raise ValueError(f"{context} 包含不支持的键: {sorted(extra)}")
    if "required" in header and not isinstance(header["required"], bool):
        raise ValueError(f"{context} required 必须是布尔值")
    if "schema" not in header:
        raise ValueError(f"{context} 缺少 schema")
    validate_primitive_schema(context, header["schema"])


def resolve_parameter(doc: dict, entry: dict, context: str) -> dict:
    params = doc.get("components", {}).get("parameters", {})
    if "$ref" in entry:
        target = extract_ref(entry, "#/components/parameters/", f"{context} 参数")
        if target not in params:
            raise ValueError(f"{context} 引用了未定义参数 {target}")
        resolved = params[target]
    else:
        resolved = entry
    if not isinstance(resolved, dict):
        raise ValueError(f"{context} 参数必须是对象")
    extra = set(resolved.keys()) - {"name", "in", "required", "description", "schema"}
    if extra:
        raise ValueError(f"{context} 参数包含不支持的键: {sorted(extra)}")
    location = resolved.get("in")
    name = resolved.get("name")
    if location not in {"path", "query", "header"} or not isinstance(name, str) or not name:
        raise ValueError(f"{context} 参数位置或名称无效: {name}")
    if location == "path" and resolved.get("required") is not True:
        raise ValueError(f"{context} 路径参数 {name} 必须设置 required: true")
    if "schema" not in resolved:
        raise ValueError(f"{context} 参数 {name} 缺少 schema")
    validate_primitive_schema(f"{context} 参数 {name}", resolved["schema"])
    return resolved


def validate_primitive_schema(context: str, spec: dict) -> None:
    if not isinstance(spec, dict):
        raise ValueError(f"{context} 模式必须是对象")
    kind = spec.get("type")
    if kind == "string":
        allowed = {"type", "description", "format", "enum", "minLength", "maxLength", "const"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
        fmt = spec.get("format")
        if fmt is not None and fmt not in STRING_FORMATS:
            raise ValueError(f"不支持的字符串格式 {context}: {fmt}")
        if "enum" in spec:
            vals = spec["enum"]
            if not isinstance(vals, list) or not vals or not all(isinstance(x, str) and x for x in vals):
                raise ValueError(f"无效的字符串枚举 {context}")
            if len(set(vals)) != len(vals):
                raise ValueError(f"枚举值重复 {context}")
        if "const" in spec and not isinstance(spec["const"], str):
            raise ValueError(f"无效的字符串 const 约束 {context}")
        validate_bounds(context, spec, "minLength", "maxLength", non_negative=True)
    elif kind == "integer":
        allowed = {"type", "description", "format", "minimum", "maximum"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
        fmt = spec.get("format")
        if fmt is not None and fmt not in INTEGER_FORMATS:
            raise ValueError(f"不支持的整数格式 {context}: {fmt}")
        validate_bounds(context, spec, "minimum", "maximum")
    elif kind == "number":
        allowed = {"type", "description", "minimum", "maximum"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
        validate_bounds(context, spec, "minimum", "maximum", allow_float=True)
    elif kind == "boolean":
        allowed = {"type", "description"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
    else:
        raise ValueError(f"不支持的字段类型 {context}: {kind}")


def validate_field_schema(context: str, spec: dict, schemas: dict) -> None:
    if not isinstance(spec, dict):
        raise ValueError(f"{context} 字段模式必须是对象")
    if "$ref" in spec:
        target = extract_ref(spec, "#/components/schemas/", context)
        if target not in schemas:
            raise ValueError(f"{context} 引用了未定义模式 {target}")
        return
    if spec.get("type") == "array":
        extra = set(spec.keys()) - {"type", "description", "items", "minItems", "maxItems"}
        if extra:
            raise ValueError(f"不支持的数组约束 {context}: {sorted(extra)}")
        if "items" not in spec:
            raise ValueError(f"数组缺少 items 定义 {context}")
        validate_bounds(context, spec, "minItems", "maxItems", non_negative=True)
        validate_field_schema(f"{context}[]", spec["items"], schemas)
        return
    validate_primitive_schema(context, spec)


def validate_multipart_schema(context: str, spec: dict) -> None:
    if not isinstance(spec, dict) or spec.get("type") != "object":
        raise ValueError(f"{context} multipart/form-data 必须为对象模式")
    extra = set(spec.keys()) - {"type", "description", "required", "properties"}
    if extra:
        raise ValueError(f"{context} 不支持的 multipart 约束: {sorted(extra)}")
    props = spec.get("properties")
    if not isinstance(props, dict) or not props:
        raise ValueError(f"{context} multipart 缺少 properties")
    required = spec.get("required", [])
    if not isinstance(required, list) or len(set(required)) != len(required) or not set(required) <= set(props.keys()):
        raise ValueError(f"{context} multipart required 无效")
    for key, prop in props.items():
        if not isinstance(prop, dict):
            raise ValueError(f"{context}.{key} 必须是对象")
        if is_binary_schema(prop):
            continue
        if prop.get("type") == "array" and is_binary_schema(prop.get("items")):
            arr_extra = set(prop.keys()) - {"type", "items", "description", "minItems", "maxItems"}
            if arr_extra:
                raise ValueError(f"{context}.{key} 不支持的数组约束: {sorted(arr_extra)}")
            validate_bounds(f"{context}.{key}", prop, "minItems", "maxItems", non_negative=True)
            continue
        validate_primitive_schema(f"{context}.{key}", prop)


def validate_security_schemes(doc: dict) -> set[str]:
    schemes = doc.get("components", {}).get("securitySchemes", {})
    if not isinstance(schemes, dict):
        raise ValueError("components.securitySchemes 必须是对象")
    for name, scheme in schemes.items():
        if not isinstance(scheme, dict):
            raise ValueError(f"鉴权方案 {name} 必须是对象")
        kind = scheme.get("type")
        if kind == "http":
            extra = set(scheme.keys()) - {"type", "scheme", "bearerFormat", "description"}
            if extra or scheme.get("scheme") != "bearer":
                raise ValueError(f"不支持的 HTTP 鉴权方案 {name}")
        elif kind == "apiKey":
            extra = set(scheme.keys()) - {"type", "in", "name", "description"}
            if extra or scheme.get("in") not in {"cookie", "header"} or not scheme.get("name"):
                raise ValueError(f"不支持的 apiKey 鉴权方案 {name}")
        else:
            raise ValueError(f"不支持的鉴权方案类型 {name}: {kind}")
    return set(schemes.keys())


def validate_security_requirements(context: str, requirements, defined: set[str]) -> None:
    if not isinstance(requirements, list):
        raise ValueError(f"{context} security 必须是列表")
    for req in requirements:
        if not isinstance(req, dict):
            raise ValueError(f"{context} security 项必须是对象")
        for scheme_name, scopes in req.items():
            if scheme_name not in defined:
                raise ValueError(f"{context} 引用了未定义的鉴权方案 {scheme_name}")
            if not isinstance(scopes, list) or not all(isinstance(s, str) for s in scopes):
                raise ValueError(f"{context} 鉴权方案 {scheme_name} 的 scopes 无效")


def problem_field_mismatch(schema: dict) -> str | None:
    props = schema.get("properties", {})
    req = set(schema.get("required", []))
    expected = {"status": "integer", "code": "string", "detail": "string", "requestId": "string"}
    for key, kind in expected.items():
        if key not in req or props.get(key, {}).get("type") != kind:
            return key
    return None


def check_value_cycles(schemas: dict) -> None:
    """检测 Go 值结构体中不可表示的直接必填循环引用。"""
    visiting: set[str] = set()
    visited: set[str] = set()

    def dfs(name: str) -> None:
        if name in visiting:
            raise ValueError(f"检测到不可表示的必填循环引用: {name}")
        if name in visited:
            return
        visiting.add(name)
        schema = schemas[name]
        req = set(schema.get("required", []))
        for field_name, spec in schema.get("properties", {}).items():
            if field_name in req and "$ref" in spec:
                dfs(schema_ref_name(spec))
        visiting.remove(name)
        visited.add(name)

    for schema_name in schemas:
        dfs(schema_name)


def validate_standard_response_headers(resp_ctx: str, doc: dict, headers: dict) -> None:
    for required_header in ("X-Request-Id", "Cache-Control"):
        if required_header not in headers:
            raise ValueError(f"{resp_ctx} 缺少必需响应头 {required_header}")
    resolved = {h_name: resolve_header(doc, h_name, h_obj, resp_ctx) for h_name, h_obj in headers.items()}

    req_id = resolved["X-Request-Id"]
    if req_id.get("required") is not True or req_id["schema"].get("type") != "string" or req_id["schema"].get("minLength", 0) < 1:
        raise ValueError(f"{resp_ctx} 响应头 X-Request-Id 必须为 required 非空字符串")

    no_store = resolved["Cache-Control"]
    if no_store.get("required") is not True or no_store["schema"].get("type") != "string" or no_store["schema"].get("const") != "no-store":
        raise ValueError(f"{resp_ctx} 响应头 Cache-Control 必须为 required 且 const 为 no-store")


def validate_document(doc: dict) -> None:
    if not isinstance(doc, dict) or doc.get("openapi") != "3.1.0":
        raise ValueError("仅支持 OpenAPI 3.1.0 契约")
    info = doc.get("info")
    if not isinstance(info, dict) or not info.get("title") or not info.get("version"):
        raise ValueError("缺少有效的 info.title 或 info.version")

    components = doc.get("components")
    if not isinstance(components, dict):
        raise ValueError("缺少 components 定义")
    schemas = components.get("schemas")
    if not isinstance(schemas, dict) or not schemas:
        raise ValueError("缺少 components.schemas 定义")

    defined_schemes = validate_security_schemes(doc)
    if "security" in doc:
        validate_security_requirements("顶层", doc["security"], defined_schemes)

    for header_name, header_obj in components.get("headers", {}).items():
        validate_header_object(f"components.headers.{header_name}", header_obj)
    for param_name, param_obj in components.get("parameters", {}).items():
        resolve_parameter(doc, param_obj, f"components.parameters.{param_name}")

    for name, schema in schemas.items():
        if not SCHEMA_NAME_RE.fullmatch(name) or name in RESERVED:
            raise ValueError(f"不支持的模式名 {name}")
        if not isinstance(schema, dict) or schema.get("type") != "object":
            raise ValueError(f"{name} 必须是 object 模式")
        extra = set(schema.keys()) - {"type", "description", "required", "properties"}
        if extra:
            raise ValueError(f"不支持的对象约束 {name}: {sorted(extra)}")
        props = schema.get("properties")
        if not isinstance(props, dict) or not props:
            raise ValueError(f"{name} 缺少有效的 properties")
        required = schema.get("required", [])
        if not isinstance(required, list) or len(set(required)) != len(required) or not set(required) <= set(props.keys()):
            raise ValueError(f"{name} 必填字段无效")
        seen_go_idents: dict[str, str] = {}
        for key, spec in props.items():
            if key in RESERVED or not FIELD_NAME_RE.fullmatch(key):
                raise ValueError(f"不支持的字段名 {name}.{key}")
            exported = go_ident(key)
            if exported in seen_go_idents:
                raise ValueError(f"Go 字段名冲突 {name}.{key} 与 {name}.{seen_go_idents[exported]} 均映射到 {exported}")
            seen_go_idents[exported] = key
            validate_field_schema(f"{name}.{key}", spec, schemas)

    check_value_cycles(schemas)

    paths = doc.get("paths")
    if not isinstance(paths, dict) or not paths:
        raise ValueError("缺少 paths 定义")

    seen_op_ids: set[str] = set()
    for path, path_item in paths.items():
        if not isinstance(path, str) or not path.startswith("/v1/"):
            raise ValueError(f"路径必须以 /v1/ 开头: {path}")
        if not isinstance(path_item, dict) or not path_item:
            raise ValueError(f"路径 {path} 必须包含至少一个操作")
        template_params = set(PATH_PARAM_RE.findall(path))
        for method, op in path_item.items():
            if method not in HTTP_METHODS:
                raise ValueError(f"不支持的 HTTP 方法 {path} {method}")
            if not isinstance(op, dict):
                raise ValueError(f"操作 {method.upper()} {path} 必须是对象")
            op_ctx = f"{method.upper()} {path}"
            op_id = op.get("operationId")
            if not isinstance(op_id, str) or not FIELD_NAME_RE.fullmatch(op_id) or op_id in seen_op_ids:
                raise ValueError(f"{op_ctx} 缺少唯一且合法的 operationId")
            seen_op_ids.add(op_id)

            if "security" in op:
                validate_security_requirements(op_ctx, op["security"], defined_schemes)

            declared_path_params: set[str] = set()
            seen_params: set[tuple[str, str]] = set()
            for raw_param in op.get("parameters", []):
                param = resolve_parameter(doc, raw_param, op_ctx)
                key = (param["in"], param["name"])
                if key in seen_params:
                    raise ValueError(f"{op_ctx} 重复定义参数 {param['in']}:{param['name']}")
                seen_params.add(key)
                if param["in"] == "path":
                    declared_path_params.add(param["name"])
            if declared_path_params != template_params:
                raise ValueError(
                    f"{op_ctx} 路径参数不匹配: 模板 {sorted(template_params)}, 声明 {sorted(declared_path_params)}"
                )

            if "requestBody" in op:
                rb = op["requestBody"]
                if not isinstance(rb, dict) or not isinstance(rb.get("content"), dict) or not rb["content"]:
                    raise ValueError(f"{op_ctx} requestBody 无效")
                for media_type, media_obj in rb["content"].items():
                    if not isinstance(media_obj, dict) or "schema" not in media_obj:
                        raise ValueError(f"{op_ctx} requestBody {media_type} 缺少 schema")
                    if media_type == "application/json":
                        target = extract_ref(media_obj["schema"], "#/components/schemas/", f"{op_ctx} 请求体")
                        if target not in schemas:
                            raise ValueError(f"{op_ctx} 请求体引用了未定义模式 {target}")
                    elif media_type == "multipart/form-data":
                        validate_multipart_schema(f"{op_ctx} 请求体", media_obj["schema"])
                    elif is_binary_media(media_type):
                        if not is_binary_schema(media_obj["schema"]):
                            raise ValueError(f"{op_ctx} 二进制请求体 {media_type} 必须使用 binary schema")
                    else:
                        raise ValueError(f"{op_ctx} 不支持的请求体媒体类型 {media_type}")

            responses = op.get("responses")
            if not isinstance(responses, dict) or not responses:
                raise ValueError(f"{op_ctx} 缺少 responses")
            for status_code, resp in responses.items():
                if not STATUS_CODE_RE.fullmatch(status_code):
                    raise ValueError(f"{op_ctx} 无效状态码 {status_code}")
                if not isinstance(resp, dict):
                    raise ValueError(f"{op_ctx} {status_code} 响应必须是对象")
                resp_ctx = f"{op_ctx} {status_code}"
                headers = resp.get("headers")
                if not isinstance(headers, dict):
                    raise ValueError(f"{resp_ctx} 缺少响应头定义")
                validate_standard_response_headers(resp_ctx, doc, headers)

                content = resp.get("content")
                if status_code in {"204", "304"} or method == "head":
                    if content:
                        raise ValueError(f"{resp_ctx} 不得包含响应正文 content")
                    continue
                if not isinstance(content, dict) or not content:
                    raise ValueError(f"{resp_ctx} 缺少响应正文 content")
                status_int = int(status_code)
                for media_type, media_obj in content.items():
                    if not isinstance(media_obj, dict) or "schema" not in media_obj:
                        raise ValueError(f"{resp_ctx} {media_type} 缺少 schema")
                    if media_type == "application/json":
                        target = extract_ref(media_obj["schema"], "#/components/schemas/", f"{resp_ctx} 响应契约")
                        if target not in schemas:
                            raise ValueError(f"{resp_ctx} 引用了未定义模式 {target}")
                        if status_int >= 400:
                            bad_field = problem_field_mismatch(schemas[target])
                            if bad_field is not None:
                                raise ValueError(
                                    f"{resp_ctx} 错误响应 {target}.{bad_field} 不符合 Problem 必填字段约束"
                                )
                    elif is_binary_media(media_type):
                        if not is_binary_schema(media_obj["schema"]):
                            raise ValueError(f"{resp_ctx} 二进制响应 {media_type} 必须使用 binary schema")
                    else:
                        raise ValueError(f"{resp_ctx} 不支持的响应媒体类型 {media_type}")


def canonical_field_type(spec: dict) -> tuple:
    """提取决定线格式兼容性的规范类型签名（枚举按集合比较，不受元素顺序影响）。"""
    if "$ref" in spec:
        return ("ref", spec["$ref"])
    if is_binary_schema(spec):
        return ("binary",)
    kind = spec["type"]
    if kind == "array":
        return ("array", canonical_field_type(spec["items"]))
    if kind == "string":
        return (
            "string",
            spec.get("format"),
            frozenset(spec["enum"]) if "enum" in spec else None,
            spec.get("const"),
        )
    if kind == "integer":
        return ("integer", spec.get("format", "int32"))
    return (kind,)


def check_bounds_compatible(context: str, base_spec: dict, cand_spec: dict, *, strict_for_readers: bool) -> None:
    """递归校验顶层及数组元素边界兼容性。

    - strict_for_readers=True（响应/共享模式）：客户端已把边界编译进读取校验器，收紧或放宽均破坏兼容。
    - strict_for_readers=False（纯请求参数/请求体）：仅禁止收紧边界，放宽边界兼容旧客户端写入。
    """
    for lower_key in ("minimum", "minLength", "minItems"):
        b_has, c_has = lower_key in base_spec, lower_key in cand_spec
        if strict_for_readers:
            if b_has != c_has or (b_has and base_spec[lower_key] != cand_spec[lower_key]):
                raise ValueError(f"与 v1 不兼容 {context}: 响应边界 {lower_key} 变更会破坏旧读者")
        elif c_has and (not b_has or cand_spec[lower_key] > base_spec[lower_key]):
            raise ValueError(f"与 v1 不兼容 {context}: {lower_key} 约束收紧")

    for upper_key in ("maximum", "maxLength", "maxItems"):
        b_has, c_has = upper_key in base_spec, upper_key in cand_spec
        if strict_for_readers:
            if b_has != c_has or (b_has and base_spec[upper_key] != cand_spec[upper_key]):
                raise ValueError(f"与 v1 不兼容 {context}: 响应边界 {upper_key} 变更会破坏旧读者")
        elif c_has and (not b_has or cand_spec[upper_key] < base_spec[upper_key]):
            raise ValueError(f"与 v1 不兼容 {context}: {upper_key} 约束收紧")

    if base_spec.get("type") == "array" and cand_spec.get("type") == "array":
        check_bounds_compatible(f"{context}[]", base_spec["items"], cand_spec["items"], strict_for_readers=strict_for_readers)


def collect_response_schemas(doc: dict) -> set[str]:
    """收集所有从响应体可达的组件模式名（含递归引用的子对象）。"""
    schemas = doc["components"]["schemas"]
    roots: set[str] = set()
    for path_item in doc["paths"].values():
        for op in path_item.values():
            for resp in op["responses"].values():
                for media_type, media_obj in resp.get("content", {}).items():
                    if media_type == "application/json":
                        roots.add(schema_ref_name(media_obj["schema"]))

    visited: set[str] = set()

    def walk_spec(spec: dict) -> None:
        if "$ref" in spec:
            visit(schema_ref_name(spec))
        elif spec.get("type") == "array":
            walk_spec(spec["items"])

    def visit(name: str) -> None:
        if name in visited:
            return
        visited.add(name)
        for prop in schemas[name]["properties"].values():
            walk_spec(prop)

    for root in roots:
        visit(root)
    return visited


def normalized_security(doc: dict, op: dict) -> list[dict]:
    if "security" in op:
        return op["security"]
    if "security" in doc:
        return doc["security"]
    return []


def check_security_schemes_compatible(baseline: dict, candidate: dict, used_schemes: set[str]) -> None:
    base_schemes = baseline.get("components", {}).get("securitySchemes", {})
    cand_schemes = candidate.get("components", {}).get("securitySchemes", {})
    for name in sorted(used_schemes):
        if name not in cand_schemes:
            raise ValueError(f"与 v1 不兼容: 删除了已使用的鉴权方案 {name}")
        b, c = base_schemes[name], cand_schemes[name]
        for key in ("type", "scheme", "in", "name"):
            if b.get(key) != c.get(key):
                raise ValueError(f"与 v1 不兼容: 鉴权方案 {name}.{key} 变更 ({b.get(key)} -> {c.get(key)})")


def check_security_compatible(context: str, base_doc: dict, base_op: dict, cand_doc: dict, cand_op: dict) -> set[str]:
    base_sec = normalized_security(base_doc, base_op)
    cand_sec = normalized_security(cand_doc, cand_op)
    used = {scheme_name for req in base_sec for scheme_name in req}
    base_public = not base_sec or {} in base_sec
    cand_public = not cand_sec or {} in cand_sec
    if cand_public:
        return used
    if base_public:
        raise ValueError(f"与 v1 不兼容 {context}: 鉴权收紧，原公开接口不可改为受保护")
    for req in base_sec:
        if req not in cand_sec:
            raise ValueError(f"与 v1 不兼容 {context}: 鉴权收紧，移除了原有认证方式 {sorted(req.keys())}")
    return used


def check_multipart_compatible(context: str, base_spec: dict, cand_spec: dict) -> None:
    base_props = base_spec["properties"]
    cand_props = cand_spec["properties"]
    base_req = set(base_spec.get("required", []))
    cand_req = set(cand_spec.get("required", []))

    for field_name, base_field in base_props.items():
        if field_name not in cand_props:
            raise ValueError(f"与 v1 不兼容 {context}.{field_name}: 删除 multipart 字段")
        cand_field = cand_props[field_name]
        if canonical_field_type(base_field) != canonical_field_type(cand_field):
            raise ValueError(f"与 v1 不兼容 {context}.{field_name}: multipart 字段类型变化")
        if field_name not in base_req and field_name in cand_req:
            raise ValueError(f"与 v1 不兼容 {context}.{field_name}: multipart 字段变为必填")
        check_bounds_compatible(f"{context}.{field_name}", base_field, cand_field, strict_for_readers=False)

    new_required = cand_req - set(base_props.keys())
    if new_required:
        raise ValueError(f"与 v1 不兼容 {context}: 新增必填 multipart 字段 {sorted(new_required)}")


def check_compatibility(baseline: dict, candidate: dict) -> None:
    response_schemas = collect_response_schemas(baseline)
    base_schemas = baseline["components"]["schemas"]
    cand_schemas = candidate["components"]["schemas"]
    for name, base_schema in base_schemas.items():
        if name not in cand_schemas:
            raise ValueError(f"与 v1 不兼容: 删除了模式 {name}")
        cand_schema = cand_schemas[name]
        base_props = base_schema["properties"]
        cand_props = cand_schema["properties"]
        base_req = set(base_schema.get("required", []))
        cand_req = set(cand_schema.get("required", []))
        strict_bounds = name in response_schemas

        for field_name, base_field in base_props.items():
            if field_name not in cand_props:
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 删除已有字段")
            cand_field = cand_props[field_name]
            if canonical_field_type(base_field) != canonical_field_type(cand_field):
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 字段类型或格式变化")
            if (field_name in base_req) != (field_name in cand_req):
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 必填性变化")
            check_bounds_compatible(f"{name}.{field_name}", base_field, cand_field, strict_for_readers=strict_bounds)

        new_required = cand_req - set(base_props.keys())
        if new_required:
            raise ValueError(f"与 v1 不兼容 {name}: 新字段必须可选 {sorted(new_required)}")

    used_security_schemes: set[str] = set()
    base_paths = baseline["paths"]
    cand_paths = candidate["paths"]
    for path, base_item in base_paths.items():
        if path not in cand_paths:
            raise ValueError(f"与 v1 不兼容: 删除路径 {path}")
        cand_item = cand_paths[path]
        for method, base_op in base_item.items():
            if method not in cand_item:
                raise ValueError(f"与 v1 不兼容: 删除操作 {method.upper()} {path}")
            cand_op = cand_item[method]
            op_ctx = f"{method.upper()} {path}"

            used_security_schemes |= check_security_compatible(op_ctx, baseline, base_op, candidate, cand_op)

            base_params = {
                (p["in"], p["name"]): p
                for p in (resolve_parameter(baseline, raw, op_ctx) for raw in base_op.get("parameters", []))
            }
            cand_params = {
                (p["in"], p["name"]): p
                for p in (resolve_parameter(candidate, raw, op_ctx) for raw in cand_op.get("parameters", []))
            }
            for key, base_p in base_params.items():
                if key not in cand_params:
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 删除参数 {key[0]}:{key[1]}")
                cand_p = cand_params[key]
                if canonical_field_type(base_p["schema"]) != canonical_field_type(cand_p["schema"]):
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 参数类型变化 {key[1]}")
                if not base_p.get("required", False) and cand_p.get("required", False):
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 参数 {key[1]} 变为必填")
                check_bounds_compatible(f"{op_ctx} 参数 {key[1]}", base_p["schema"], cand_p["schema"], strict_for_readers=False)
            for key, cand_p in cand_params.items():
                if key not in base_params and cand_p.get("required", False):
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 新增必填参数 {key[1]}")

            base_rb = base_op.get("requestBody")
            cand_rb = cand_op.get("requestBody")
            if base_rb is None:
                if cand_rb is not None and cand_rb.get("required", False):
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 新增必填请求体")
            else:
                if cand_rb is None:
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 移除已有请求体")
                if not base_rb.get("required", False) and cand_rb.get("required", False):
                    raise ValueError(f"与 v1 不兼容 {op_ctx}: 请求体变为必填")
                for media_type, base_media in base_rb["content"].items():
                    if media_type not in cand_rb["content"]:
                        raise ValueError(f"与 v1 不兼容 {op_ctx}: 移除请求体媒体类型 {media_type}")
                    cand_media = cand_rb["content"][media_type]
                    if media_type == "application/json":
                        if base_media["schema"] != cand_media["schema"]:
                            raise ValueError(
                                f"与 v1 不兼容 {op_ctx}: 请求体契约变化 {base_media['schema']} -> {cand_media['schema']}"
                            )
                    elif media_type == "multipart/form-data":
                        check_multipart_compatible(f"{op_ctx} 请求体", base_media["schema"], cand_media["schema"])
                    elif is_binary_media(media_type):
                        if not is_binary_schema(cand_media["schema"]):
                            raise ValueError(f"与 v1 不兼容 {op_ctx}: 二进制请求体契约变化 {media_type}")

            base_resps = base_op["responses"]
            cand_resps = cand_op["responses"]
            if set(base_resps.keys()) != set(cand_resps.keys()):
                raise ValueError(
                    f"与 v1 不兼容 {op_ctx}: 响应状态码变化 {sorted(base_resps.keys())} -> {sorted(cand_resps.keys())}"
                )
            for status_code, base_resp in base_resps.items():
                cand_resp = cand_resps[status_code]
                base_headers = base_resp.get("headers", {})
                cand_headers = cand_resp.get("headers", {})
                for h_name, base_h_raw in base_headers.items():
                    if h_name not in cand_headers:
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 删除响应头 {h_name}")
                    base_h = resolve_header(baseline, h_name, base_h_raw, op_ctx)
                    cand_h = resolve_header(candidate, h_name, cand_headers[h_name], op_ctx)
                    if base_h.get("required", False) and not cand_h.get("required", False):
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 响应头 {h_name} 不再必需")
                    if canonical_field_type(base_h["schema"]) != canonical_field_type(cand_h["schema"]):
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 响应头 {h_name} 模式变化")
                    check_bounds_compatible(
                        f"{op_ctx} {status_code} 响应头 {h_name}",
                        base_h["schema"],
                        cand_h["schema"],
                        strict_for_readers=True,
                    )

                base_content = base_resp.get("content", {})
                cand_content = cand_resp.get("content", {})
                for media_type, base_media in base_content.items():
                    if media_type not in cand_content:
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 移除响应媒体类型 {media_type}")
                    if canonical_field_type(base_media["schema"]) != canonical_field_type(cand_content[media_type]["schema"]):
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 响应契约变化 {media_type}")

    check_security_schemes_compatible(baseline, candidate, used_security_schemes)


def collect_schema_features(schemas: dict) -> SchemaFeatures:
    """通过结构遍历收集代码生成所需的辅助函数，不依赖 JSON 字符串启发式匹配。"""
    features = SchemaFeatures()

    def walk(spec: dict) -> None:
        if "$ref" in spec:
            return
        kind = spec["type"]
        if kind == "array":
            features.uses_array = True
            walk(spec["items"])
        elif kind == "string":
            if spec.get("format") == "date-time":
                features.uses_datetime = True
                features.uses_string_helper = True
            if any(k in spec for k in ("enum", "const", "minLength", "maxLength")):
                features.uses_string_helper = True
        elif kind == "integer":
            if spec.get("format") == "int64":
                features.uses_int64 = True
            elif "minimum" in spec or "maximum" in spec:
                features.uses_int_bounds = True
        elif kind == "number":
            features.uses_number = True

    for schema in schemas.values():
        for spec in schema["properties"].values():
            walk(spec)
    return features


def go_field_type(spec: dict, optional: bool) -> str:
    if "$ref" in spec:
        target = schema_ref_name(spec)
        return f"*{target}" if optional else target
    kind = spec["type"]
    if kind == "array":
        return f"[]{go_field_type(spec['items'], False)}"
    base = {
        "string": "string",
        "integer": "int64" if spec.get("format") == "int64" else "int",
        "number": "float64",
        "boolean": "bool",
    }[kind]
    return f"*{base}" if optional else base


def ts_type(spec: dict, wrap_union: bool = False) -> str:
    if "$ref" in spec:
        return schema_ref_name(spec)
    kind = spec["type"]
    if kind == "array":
        return f"{ts_type(spec['items'], wrap_union=True)}[]"
    if kind == "string":
        if "const" in spec:
            return json.dumps(spec["const"])
        if "enum" in spec:
            union = " | ".join(json.dumps(v) for v in spec["enum"])
            return f"({union})" if wrap_union else union
        return "string"
    if kind in {"integer", "number"}:
        return "number"
    if kind == "boolean":
        return "boolean"
    raise ValueError(f"不支持的 TypeScript 类型 {kind}")


def ts_check_expr(expr: str, spec: dict, depth: int = 0) -> str:
    if "$ref" in spec:
        return f"is{schema_ref_name(spec)}({expr})"
    kind = spec["type"]
    if kind == "array":
        item_var = f"v{depth}"
        checks = [f"Array.isArray({expr})"]
        if "minItems" in spec:
            checks.append(f"{expr}.length >= {spec['minItems']}")
        if "maxItems" in spec:
            checks.append(f"{expr}.length <= {spec['maxItems']}")
        inner = ts_check_expr(item_var, spec["items"], depth + 1)
        checks.append(f"{expr}.every(({item_var}: unknown) => {inner})")
        return "(" + " && ".join(checks) + ")"
    if kind == "string":
        checks = [f"isIsoUtcDateTime({expr})" if spec.get("format") == "date-time" else f'typeof {expr} === "string"']
        if "minLength" in spec:
            checks.append(f"{expr}.length >= {spec['minLength']}")
        if "maxLength" in spec:
            checks.append(f"{expr}.length <= {spec['maxLength']}")
        if "enum" in spec:
            enum_cond = " || ".join(f"{expr} === {json.dumps(v)}" for v in spec["enum"])
            checks.append(f"({enum_cond})")
        if "const" in spec:
            checks.append(f"{expr} === {json.dumps(spec['const'])}")
        return checks[0] if len(checks) == 1 else "(" + " && ".join(checks) + ")"
    if kind == "integer":
        if spec.get("format") == "int64":
            checks = [f'typeof {expr} === "number"', f"Number.isSafeInteger({expr})"]
        else:
            checks = [
                f'typeof {expr} === "number"',
                f"Number.isInteger({expr})",
                f"{expr} >= -2147483648",
                f"{expr} <= 2147483647",
            ]
        if "minimum" in spec:
            checks.append(f"{expr} >= {spec['minimum']}")
        if "maximum" in spec:
            checks.append(f"{expr} <= {spec['maximum']}")
        return "(" + " && ".join(checks) + ")"
    if kind == "number":
        checks = [f'typeof {expr} === "number"', f"Number.isFinite({expr})"]
        if "minimum" in spec:
            checks.append(f"{expr} >= {spec['minimum']}")
        if "maximum" in spec:
            checks.append(f"{expr} <= {spec['maximum']}")
        return "(" + " && ".join(checks) + ")"
    if kind == "boolean":
        return f'typeof {expr} === "boolean"'
    raise ValueError(f"不支持的 TypeScript 校验 {kind}")


def kt_type(spec: dict) -> str:
    if "$ref" in spec:
        return schema_ref_name(spec)
    kind = spec["type"]
    if kind == "array":
        return f"List<{kt_type(spec['items'])}>"
    return {
        "string": "String",
        "integer": "Long" if spec.get("format") == "int64" else "Int",
        "number": "Double",
        "boolean": "Boolean",
    }[kind]


def kt_read_expr(expr: str, spec: dict, depth: int = 0) -> str:
    if "$ref" in spec:
        return f"read{schema_ref_name(spec)}({expr} as JSONObject)"
    kind = spec["type"]
    if kind == "array":
        item_var = f"v{depth}"
        inner = kt_read_expr(item_var, spec["items"], depth + 1)
        min_items = spec.get("minItems", "null")
        max_items = spec.get("maxItems", "null")
        return f"readList({expr}, {min_items}, {max_items}) {{ {item_var} -> {inner} }}"
    if kind == "string":
        has_constraints = any(k in spec for k in ("format", "enum", "const", "minLength", "maxLength"))
        if not has_constraints:
            return f"{expr} as String"
        min_len = spec.get("minLength", "null")
        max_len = spec.get("maxLength", "null")
        allowed = (
            "setOf(" + ", ".join(json.dumps(v) for v in spec["enum"]) + ")"
            if "enum" in spec
            else "null"
        )
        const_val = json.dumps(spec["const"]) if "const" in spec else "null"
        iso_utc = "true" if spec.get("format") == "date-time" else "false"
        return f"readString({expr}, {min_len}, {max_len}, {allowed}, {const_val}, {iso_utc})"
    if kind == "integer":
        if spec.get("format") == "int64":
            min_v = f"{spec['minimum']}L" if "minimum" in spec else "null"
            max_v = f"{spec['maximum']}L" if "maximum" in spec else "null"
            return f"readLong({expr}, {min_v}, {max_v})"
        if "minimum" in spec or "maximum" in spec:
            min_v = spec.get("minimum", "null")
            max_v = spec.get("maximum", "null")
            return f"readInt({expr}, {min_v}, {max_v})"
        return f"{expr} as Int"
    if kind == "number":
        min_v = float(spec["minimum"]) if "minimum" in spec else "null"
        max_v = float(spec["maximum"]) if "maximum" in spec else "null"
        return f"readDouble({expr}, {min_v}, {max_v})"
    if kind == "boolean":
        return f"{expr} as Boolean"
    raise ValueError(f"不支持的 Kotlin 读取 {kind}")


def format_go(source: str) -> str:
    gofmt = shutil.which("gofmt")
    if not gofmt:
        local = Path("tmp/tools/go/bin/gofmt")
        if local.is_file():
            gofmt = str(local)
    if not gofmt:
        raise ValueError("未找到 gofmt，无法格式化生成的 Go 文件")
    return subprocess.check_output([gofmt], input=source, text=True)


def render_go(doc: dict, package: str) -> str:
    header = "// 由 scripts/contract/generate.py 生成，请勿手改。\n"
    out = [header, f"package {package}\n"]
    for name, schema in doc["components"]["schemas"].items():
        required = set(schema.get("required", []))
        out.append(f"\ntype {name} struct {{\n")
        for key, spec in schema["properties"].items():
            opt = key not in required
            tag = key + (",omitempty" if opt else "")
            out.append(f'\t{go_ident(key)} {go_field_type(spec, opt)} `json:"{tag}"`\n')
        out.append("}\n")
    return format_go("".join(out))


def render_ts(doc: dict) -> str:
    header = "// 由 scripts/contract/generate.py 生成，请勿手改。\n"
    features = collect_schema_features(doc["components"]["schemas"])
    lines = [
        header,
        "function isRecord(value: unknown): value is Record<string, unknown> {\n"
        '  return typeof value === "object" && value !== null && !Array.isArray(value)\n'
        "}\n",
    ]
    if features.uses_datetime:
        lines.append(
            "\nconst ISO_UTC_RE = /^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$/\n"
            "function isIsoUtcDateTime(value: unknown): value is string {\n"
            '  if (typeof value !== "string" || !ISO_UTC_RE.test(value)) return false\n'
            "  const ms = Date.parse(value)\n"
            "  if (Number.isNaN(ms)) return false\n"
            "  return new Date(ms).toISOString().startsWith(value.slice(0, 19))\n"
            "}\n"
        )
    for name, schema in doc["components"]["schemas"].items():
        required = set(schema.get("required", []))
        lines.append(f"\nexport interface {name} {{\n")
        checks = []
        for key, spec in schema["properties"].items():
            opt = key not in required
            lines.append(f'  {key}{"?" if opt else ""}: {ts_type(spec)}\n')
            cond = ts_check_expr(f"o.{key}", spec)
            checks.append(f"(o.{key} === undefined || {cond})" if opt else cond)
        lines.append("}\n")
        lines.append(f"export function is{name}(value: unknown): value is {name} {{\n")
        lines.append("  if (!isRecord(value)) return false\n")
        lines.append("  const o = value\n")
        lines.append("  return " + " &&\n    ".join(checks) + "\n")
        lines.append("}\n")
        lines.append(f"export function read{name}(value: unknown): {name} {{\n")
        lines.append(f'  if (!is{name}(value)) throw Error("契约不匹配")\n')
        lines.append("  return value\n")
        lines.append("}\n")
    return "".join(lines)


def render_kt(doc: dict) -> str:
    header = "// 由 scripts/contract/generate.py 生成，请勿手改。\n"
    features = collect_schema_features(doc["components"]["schemas"])

    lines = [header]
    if features.uses_datetime:
        lines.append("import java.time.Instant\n")
    if features.uses_array:
        lines.append("import org.json.JSONArray\n")
    lines.append("import org.json.JSONObject\n")

    if features.uses_datetime:
        lines.append('\nprivate val ISO_UTC = Regex("""^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$""")\n')

    if features.uses_string_helper:
        iso_check = (
            '    if (isoUtc) {\n'
            '        if (!ISO_UTC.matches(s)) throw IllegalArgumentException("非法 UTC 时间: $s")\n'
            '        try {\n'
            '            Instant.parse(s)\n'
            '        } catch (e: Exception) {\n'
            '            throw IllegalArgumentException("非法 UTC 日期时间: $s", e)\n'
            '        }\n'
            '    }\n'
            if features.uses_datetime
            else ""
        )
        lines.append(
            "\nprivate fun readString(\n"
            "    v: Any?,\n"
            "    minLen: Int?,\n"
            "    maxLen: Int?,\n"
            "    allowed: Set<String>?,\n"
            "    constVal: String?,\n"
            "    isoUtc: Boolean,\n"
            "): String {\n"
            "    val s = v as String\n"
            '    if (minLen != null && s.length < minLen) throw IllegalArgumentException("字符串过短")\n'
            '    if (maxLen != null && s.length > maxLen) throw IllegalArgumentException("字符串过长")\n'
            '    if (allowed != null && s !in allowed) throw IllegalArgumentException("非法枚举值: $s")\n'
            '    if (constVal != null && s != constVal) throw IllegalArgumentException("常量值不匹配: $s")\n'
            f"{iso_check}"
            "    return s\n"
            "}\n"
        )
    if features.uses_int_bounds:
        lines.append(
            "\nprivate fun readInt(v: Any?, minVal: Int?, maxVal: Int?): Int {\n"
            "    val n = v as Int\n"
            '    if (minVal != null && n < minVal) throw IllegalArgumentException("整数过小")\n'
            '    if (maxVal != null && n > maxVal) throw IllegalArgumentException("整数过大")\n'
            "    return n\n"
            "}\n"
        )
    if features.uses_int64:
        lines.append(
            "\nprivate fun readLong(v: Any?, minVal: Long?, maxVal: Long?): Long {\n"
            "    val n = when (v) {\n"
            "        is Int -> v.toLong()\n"
            "        is Long -> v\n"
            '        else -> throw ClassCastException("预期整数")\n'
            "    }\n"
            '    if (minVal != null && n < minVal) throw IllegalArgumentException("整数过小")\n'
            '    if (maxVal != null && n > maxVal) throw IllegalArgumentException("整数过大")\n'
            "    return n\n"
            "}\n"
        )
    if features.uses_number:
        lines.append(
            "\nprivate fun readDouble(v: Any?, minVal: Double?, maxVal: Double?): Double {\n"
            "    val n = when (v) {\n"
            "        is Int -> v.toDouble()\n"
            "        is Long -> v.toDouble()\n"
            "        is Double -> v\n"
            '        else -> throw ClassCastException("预期数值")\n'
            "    }\n"
            '    if (!n.isFinite()) throw IllegalArgumentException("非有限数值")\n'
            '    if (minVal != null && n < minVal) throw IllegalArgumentException("数值过小")\n'
            '    if (maxVal != null && n > maxVal) throw IllegalArgumentException("数值过大")\n'
            "    return n\n"
            "}\n"
        )
    if features.uses_array:
        lines.append(
            "\nprivate inline fun <T> readList(v: Any?, minItems: Int?, maxItems: Int?, parse: (Any?) -> T): List<T> {\n"
            "    val arr = v as JSONArray\n"
            '    if (minItems != null && arr.length() < minItems) throw IllegalArgumentException("数组元素过少")\n'
            '    if (maxItems != null && arr.length() > maxItems) throw IllegalArgumentException("数组元素过多")\n'
            "    return List(arr.length()) { i -> parse(arr.get(i)) }\n"
            "}\n"
        )

    for name, schema in doc["components"]["schemas"].items():
        required = set(schema.get("required", []))
        lines.append(f"\ndata class {name}(\n")
        args = []
        for key, spec in schema["properties"].items():
            opt = key not in required
            lines.append(f'    val {key}: {kt_type(spec)}{"?" if opt else ""},\n')
            val = kt_read_expr(f'o.get("{key}")', spec)
            args.append(f'if (o.has("{key}")) {val} else null' if opt else val)
        lines.append(")\n")
        lines.append(f"fun read{name}(o: JSONObject) = {name}(\n    ")
        lines.append(",\n    ".join(args) + "\n)\n")
    return "".join(lines)


def generate(doc: dict, baseline: dict | None = None, options: OutputOptions | None = None) -> dict[Path, str]:
    opts = options if options is not None else OutputOptions()
    validate_document(doc)
    if baseline is not None:
        validate_document(baseline)
        check_compatibility(baseline, doc)

    unknown = opts.targets - {"go", "ts", "kt"}
    if unknown:
        raise ValueError(f"不支持的目标语言: {sorted(unknown)}")

    base = opts.out_dir if opts.out_dir is not None else Path(".")
    outputs: dict[Path, str] = {}

    if opts.fixture_layout:
        if "go" in opts.targets:
            outputs[base / "wire.go"] = render_go(doc, opts.go_package)
        if "ts" in opts.targets:
            outputs[base / "wire.ts"] = render_ts(doc)
        if "kt" in opts.targets:
            outputs[base / "Wire.kt"] = render_kt(doc)
        return outputs

    if "go" in opts.targets:
        outputs[base / "server/internal/contract/wire.go"] = render_go(doc, "contract")
        outputs[base / "server/cmd/p0/wire.go"] = render_go(doc, "main")
    if "ts" in opts.targets:
        outputs[base / "admin/contract/wire.ts"] = render_ts(doc)
    if "kt" in opts.targets:
        outputs[base / "android/contract/Wire.kt"] = render_kt(doc)
    return outputs


def check(
    spec: Path,
    write: bool = False,
    baseline: Path | None = BASELINE,
    options: OutputOptions | None = None,
) -> None:
    doc = json.loads(spec.read_text(encoding="utf-8"))
    base_doc = json.loads(baseline.read_text(encoding="utf-8")) if baseline is not None else None
    outputs = generate(doc, baseline=base_doc, options=options)
    for path, text in outputs.items():
        if write:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        elif not path.is_file() or path.read_text(encoding="utf-8") != text:
            raise ValueError(f"生成结果漂移 {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--spec", type=Path, default=SPEC)
    parser.add_argument("--baseline", type=Path, default=BASELINE)
    parser.add_argument("--out-dir", type=Path, default=None)
    parser.add_argument("--go-package", default="contract")
    parser.add_argument("--fixture-layout", action="store_true")
    parser.add_argument("--targets", default="go,ts,kt")
    args = parser.parse_args()
    try:
        opts = OutputOptions(
            out_dir=args.out_dir,
            go_package=args.go_package,
            fixture_layout=args.fixture_layout,
            targets=frozenset(item.strip() for item in args.targets.split(",") if item.strip()),
        )
        check(args.spec, write=args.write, baseline=args.baseline, options=opts)
    except (KeyError, TypeError, ValueError) as exc:
        parser.error(str(exc))
