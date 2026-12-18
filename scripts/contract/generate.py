"""OpenAPI 3.1.0 契约校验、兼容性检查与 Go/TypeScript/Kotlin 传输类型生成器。

遇到不支持的 OpenAPI 结构、保留标识符、循环值引用或破坏性变更时直接失败。
"""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess

SPEC = Path("api/openapi/v1.json")
BASELINE = Path("api/openapi/v1.baseline.json")

HTTP_METHODS = {"get", "head", "post", "put", "patch", "delete"}
PRIMITIVE_TYPES = {"string", "integer", "number", "boolean"}
STRING_FORMATS = {"date-time", "uuid"}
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


def go_ident(name: str) -> str:
    tokens = TOKEN_RE.findall(name)
    if not tokens:
        raise ValueError(f"无法转换 Go 标识符 {name}")
    parts = []
    for token in tokens:
        low = token.lower()
        if low in ACRONYMS:
            parts.append(ACRONYMS[low])
        else:
            parts.append(token[0].upper() + token[1:])
    return "".join(parts)


def extract_ref(obj: dict, prefix: str, context: str) -> str:
    if not isinstance(obj, dict) or "$ref" not in obj:
        raise ValueError(f"{context} 必须使用 $ref")
    if set(obj.keys()) != {"$ref"}:
        raise ValueError(f"{context} 响应契约不能在 $ref 同级添加额外约束")
    ref = obj["$ref"]
    if not isinstance(ref, str) or not ref.startswith(prefix):
        raise ValueError(f"{context} 引用前缀无效: {ref}")
    target = ref[len(prefix):]
    if not target or "/" in target:
        raise ValueError(f"{context} 引用目标无效: {ref}")
    return target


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
        for key in ("minLength", "maxLength"):
            if key in spec and (not isinstance(spec[key], int) or isinstance(spec[key], bool) or spec[key] < 0):
                raise ValueError(f"无效的 {key} 约束 {context}")
        if "minLength" in spec and "maxLength" in spec and spec["minLength"] > spec["maxLength"]:
            raise ValueError(f"minLength 大于 maxLength {context}")
    elif kind == "integer":
        allowed = {"type", "description", "format", "minimum", "maximum"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
        fmt = spec.get("format")
        if fmt is not None and fmt not in INTEGER_FORMATS:
            raise ValueError(f"不支持的整数格式 {context}: {fmt}")
        for key in ("minimum", "maximum"):
            if key in spec and (not isinstance(spec[key], int) or isinstance(spec[key], bool)):
                raise ValueError(f"无效的 {key} 约束 {context}")
        if "minimum" in spec and "maximum" in spec and spec["minimum"] > spec["maximum"]:
            raise ValueError(f"minimum 大于 maximum {context}")
    elif kind == "number":
        allowed = {"type", "description", "minimum", "maximum"}
        extra = set(spec.keys()) - allowed
        if extra:
            raise ValueError(f"不支持的字段约束 {context}: {sorted(extra)}")
        for key in ("minimum", "maximum"):
            if key in spec and (not isinstance(spec[key], (int, float)) or isinstance(spec[key], bool)):
                raise ValueError(f"无效的 {key} 约束 {context}")
        if "minimum" in spec and "maximum" in spec and spec["minimum"] > spec["maximum"]:
            raise ValueError(f"minimum 大于 maximum {context}")
    elif kind == "boolean":
        allowed = {"type", "description", "const"}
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
    kind = spec.get("type")
    if kind == "array":
        extra = set(spec.keys()) - {"type", "description", "items", "minItems", "maxItems"}
        if extra:
            raise ValueError(f"不支持的数组约束 {context}: {sorted(extra)}")
        if "items" not in spec:
            raise ValueError(f"数组缺少 items 定义 {context}")
        for key in ("minItems", "maxItems"):
            if key in spec and (not isinstance(spec[key], int) or isinstance(spec[key], bool) or spec[key] < 0):
                raise ValueError(f"无效的 {key} 约束 {context}")
        if "minItems" in spec and "maxItems" in spec and spec["minItems"] > spec["maxItems"]:
            raise ValueError(f"minItems 大于 maxItems {context}")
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
    if not isinstance(required, list) or not set(required) <= set(props.keys()):
        raise ValueError(f"{context} multipart required 无效")
    for key, prop in props.items():
        if prop == {"type": "string", "format": "binary"}:
            continue
        if prop.get("type") == "array" and prop.get("items") == {"type": "string", "format": "binary"}:
            arr_extra = set(prop.keys()) - {"type", "items", "description", "minItems", "maxItems"}
            if arr_extra:
                raise ValueError(f"{context}.{key} 不支持的数组约束: {sorted(arr_extra)}")
            continue
        validate_primitive_schema(f"{context}.{key}", prop)


def is_binary_media(media_type: str) -> bool:
    return (
        media_type in {"application/octet-stream", "multipart/byteranges"}
        or media_type.startswith("audio/")
        or media_type.startswith("image/")
    )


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
                target = spec["$ref"].removeprefix("#/components/schemas/")
                dfs(target)
        visiting.remove(name)
        visited.add(name)

    for schema_name in schemas:
        dfs(schema_name)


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

    # 校验所有对象模式定义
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
        for key, spec in props.items():
            if key in RESERVED or not FIELD_NAME_RE.fullmatch(key):
                raise ValueError(f"不支持的字段名 {name}.{key}")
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
                        if media_obj["schema"] != {"type": "string", "format": "binary"}:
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
                for required_header in ("X-Request-Id", "Cache-Control"):
                    if required_header not in headers:
                        raise ValueError(f"{resp_ctx} 缺少必需响应头 {required_header}")
                for h_name, h_obj in headers.items():
                    resolve_header(doc, h_name, h_obj, resp_ctx)

                content = resp.get("content")
                if status_code == "204" or method == "head":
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
                        if media_obj["schema"] != {"type": "string", "format": "binary"}:
                            raise ValueError(f"{resp_ctx} 二进制响应 {media_type} 必须使用 binary schema")
                    else:
                        raise ValueError(f"{resp_ctx} 不支持的响应媒体类型 {media_type}")


def canonical_field_type(spec: dict) -> tuple:
    """提取决定线格式兼容性的规范类型签名。"""
    if "$ref" in spec:
        return ("ref", spec["$ref"])
    kind = spec["type"]
    if kind == "array":
        return ("array", canonical_field_type(spec["items"]))
    if kind == "string":
        return (
            "string",
            spec.get("format"),
            tuple(spec["enum"]) if "enum" in spec else None,
            spec.get("const"),
        )
    if kind == "integer":
        return ("integer", spec.get("format", "int32"))
    if kind == "boolean":
        return ("boolean", spec.get("const"))
    return (kind,)


def check_bounds_not_narrowed(context: str, base_spec: dict, cand_spec: dict) -> None:
    for lower_key in ("minimum", "minLength", "minItems"):
        if lower_key in cand_spec:
            if lower_key not in base_spec or cand_spec[lower_key] > base_spec[lower_key]:
                raise ValueError(f"与 v1 不兼容 {context}: {lower_key} 约束收紧")
    for upper_key in ("maximum", "maxLength", "maxItems"):
        if upper_key in cand_spec:
            if upper_key not in base_spec or cand_spec[upper_key] < base_spec[upper_key]:
                raise ValueError(f"与 v1 不兼容 {context}: {upper_key} 约束收紧")


def normalized_security(doc: dict, op: dict) -> list[dict]:
    if "security" in op:
        return op["security"]
    if "security" in doc:
        return doc["security"]
    return []


def check_security_compatible(context: str, base_doc: dict, base_op: dict, cand_doc: dict, cand_op: dict) -> None:
    base_sec = normalized_security(base_doc, base_op)
    cand_sec = normalized_security(cand_doc, cand_op)
    base_public = not base_sec or {} in base_sec
    cand_public = not cand_sec or {} in cand_sec
    if cand_public:
        return
    if base_public:
        raise ValueError(f"与 v1 不兼容 {context}: 鉴权收紧，原公开接口不可改为受保护")
    for req in base_sec:
        if req not in cand_sec:
            raise ValueError(f"与 v1 不兼容 {context}: 鉴权收紧，移除了原有认证方式 {sorted(req.keys())}")


def check_compatibility(baseline: dict, candidate: dict) -> None:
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

        for field_name, base_field in base_props.items():
            if field_name not in cand_props:
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 删除已有字段")
            cand_field = cand_props[field_name]
            if canonical_field_type(base_field) != canonical_field_type(cand_field):
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 字段类型或格式变化")
            if (field_name in base_req) != (field_name in cand_req):
                raise ValueError(f"与 v1 不兼容 {name}.{field_name}: 必填性变化")
            check_bounds_not_narrowed(f"{name}.{field_name}", base_field, cand_field)

        new_required = cand_req - set(base_props.keys())
        if new_required:
            raise ValueError(f"与 v1 不兼容 {name}: 新字段必须可选 {sorted(new_required)}")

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

            check_security_compatible(op_ctx, baseline, base_op, candidate, cand_op)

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
                check_bounds_not_narrowed(f"{op_ctx} 参数 {key[1]}", base_p["schema"], cand_p["schema"])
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

                base_content = base_resp.get("content", {})
                cand_content = cand_resp.get("content", {})
                for media_type, base_media in base_content.items():
                    if media_type not in cand_content:
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 移除响应媒体类型 {media_type}")
                    if base_media["schema"] != cand_content[media_type]["schema"]:
                        raise ValueError(f"与 v1 不兼容 {op_ctx} {status_code}: 响应契约变化 {media_type}")


def go_field_type(spec: dict, optional: bool) -> str:
    if "$ref" in spec:
        target = spec["$ref"].removeprefix("#/components/schemas/")
        return f"*{target}" if optional else target
    kind = spec["type"]
    if kind == "array":
        elem = go_field_type(spec["items"], False)
        return f"[]{elem}"
    if kind == "string":
        base = "string"
    elif kind == "integer":
        base = "int64" if spec.get("format") == "int64" else "int"
    elif kind == "number":
        base = "float64"
    elif kind == "boolean":
        base = "bool"
    else:
        raise ValueError(f"不支持的 Go 类型 {kind}")
    return f"*{base}" if optional else base


def ts_type(spec: dict, wrap_union: bool = False) -> str:
    if "$ref" in spec:
        return spec["$ref"].removeprefix("#/components/schemas/")
    kind = spec["type"]
    if kind == "array":
        elem = ts_type(spec["items"], wrap_union=True)
        return f"{elem}[]"
    if kind == "string":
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
        target = spec["$ref"].removeprefix("#/components/schemas/")
        return f"is{target}({expr})"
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
        checks = [f'typeof {expr} === "string"']
        if spec.get("format") == "date-time":
            checks = [f"isIsoUtcDateTime({expr})"]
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
        fn = "Number.isSafeInteger" if spec.get("format") == "int64" else "Number.isInteger"
        checks = [f'typeof {expr} === "number"', f"{fn}({expr})"]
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
        if "const" in spec:
            return f"{expr} === {json.dumps(spec['const'])}"
        return f'typeof {expr} === "boolean"'
    raise ValueError(f"不支持的 TypeScript 校验 {kind}")


def kt_type(spec: dict) -> str:
    if "$ref" in spec:
        return spec["$ref"].removeprefix("#/components/schemas/")
    kind = spec["type"]
    if kind == "array":
        return f"List<{kt_type(spec['items'])}>"
    if kind == "string":
        return "String"
    if kind == "integer":
        return "Long" if spec.get("format") == "int64" else "Int"
    if kind == "number":
        return "Double"
    if kind == "boolean":
        return "Boolean"
    raise ValueError(f"不支持的 Kotlin 类型 {kind}")


def kt_read_expr(expr: str, spec: dict, depth: int = 0) -> str:
    if "$ref" in spec:
        target = spec["$ref"].removeprefix("#/components/schemas/")
        return f"read{target}({expr} as JSONObject)"
    kind = spec["type"]
    if kind == "array":
        item_var = f"v{depth}"
        inner = kt_read_expr(item_var, spec["items"], depth + 1)
        min_items = spec.get("minItems", "null")
        max_items = spec.get("maxItems", "null")
        return f"readList({expr}, {min_items}, {max_items}) {{ {item_var} -> {inner} }}"
    if kind == "string":
        if spec.get("format") == "date-time":
            return f"readIsoUtc({expr})"
        if "enum" in spec:
            allowed = ", ".join(json.dumps(v) for v in spec["enum"])
            return f"readStringEnum({expr}, setOf({allowed}))"
        if "minLength" in spec or "maxLength" in spec:
            min_len = spec.get("minLength", "null")
            max_len = spec.get("maxLength", "null")
            return f"readBoundedString({expr}, {min_len}, {max_len})"
        return f"{expr} as String"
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
    uses_datetime = "date-time" in json.dumps(doc["components"]["schemas"])
    lines = [
        header,
        "function isRecord(value: unknown): value is Record<string, unknown> {\n"
        '  return typeof value === "object" && value !== null && !Array.isArray(value)\n'
        "}\n",
    ]
    if uses_datetime:
        lines.append(
            "\nconst ISO_UTC_RE = /^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$/\n"
            "function isIsoUtcDateTime(value: unknown): value is string {\n"
            '  return typeof value === "string" && ISO_UTC_RE.test(value) && !Number.isNaN(Date.parse(value))\n'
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
    schema_dump = json.dumps(doc["components"]["schemas"])
    uses_array = '"array"' in schema_dump
    uses_datetime = '"date-time"' in schema_dump
    uses_int64 = '"int64"' in schema_dump
    uses_number = '"number"' in schema_dump
    uses_enum = '"enum"' in schema_dump
    uses_int_bounds = False
    uses_str_bounds = False
    for schema in doc["components"]["schemas"].values():
        for spec in schema["properties"].values():
            cur = spec
            while cur.get("type") == "array":
                cur = cur["items"]
            if cur.get("type") == "integer" and cur.get("format") != "int64" and ("minimum" in cur or "maximum" in cur):
                uses_int_bounds = True
            if cur.get("type") == "string" and "enum" not in cur and cur.get("format") != "date-time" and (
                "minLength" in cur or "maxLength" in cur
            ):
                uses_str_bounds = True

    lines = [header]
    if uses_array:
        lines.append("import org.json.JSONArray\n")
    lines.append("import org.json.JSONObject\n")

    if uses_datetime:
        lines.append(
            '\nprivate val ISO_UTC = Regex("""^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z$""")\n'
            "private fun readIsoUtc(v: Any?): String {\n"
            "    val s = v as String\n"
            '    if (!ISO_UTC.matches(s)) throw IllegalArgumentException("非法 UTC 时间: $s")\n'
            "    return s\n"
            "}\n"
        )
    if uses_enum:
        lines.append(
            "\nprivate fun readStringEnum(v: Any?, allowed: Set<String>): String {\n"
            "    val s = v as String\n"
            '    if (s !in allowed) throw IllegalArgumentException("非法枚举值: $s")\n'
            "    return s\n"
            "}\n"
        )
    if uses_str_bounds:
        lines.append(
            "\nprivate fun readBoundedString(v: Any?, minLen: Int?, maxLen: Int?): String {\n"
            "    val s = v as String\n"
            '    if (minLen != null && s.length < minLen) throw IllegalArgumentException("字符串过短")\n'
            '    if (maxLen != null && s.length > maxLen) throw IllegalArgumentException("字符串过长")\n'
            "    return s\n"
            "}\n"
        )
    if uses_int_bounds:
        lines.append(
            "\nprivate fun readInt(v: Any?, minVal: Int?, maxVal: Int?): Int {\n"
            "    val n = v as Int\n"
            '    if (minVal != null && n < minVal) throw IllegalArgumentException("整数过小")\n'
            '    if (maxVal != null && n > maxVal) throw IllegalArgumentException("整数过大")\n'
            "    return n\n"
            "}\n"
        )
    if uses_int64:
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
    if uses_number:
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
    if uses_array:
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


def generate(
    doc: dict,
    baseline: dict | None = None,
    out_dir: Path | None = None,
    go_package: str = "contract",
    fixture_layout: bool = False,
    targets: set[str] | None = None,
) -> dict[Path, str]:
    validate_document(doc)
    if baseline is not None:
        validate_document(baseline)
        check_compatibility(baseline, doc)

    selected = targets if targets is not None else {"go", "ts", "kt"}
    unknown = selected - {"go", "ts", "kt"}
    if unknown:
        raise ValueError(f"不支持的目标语言: {sorted(unknown)}")

    base = out_dir if out_dir is not None else Path(".")
    outputs: dict[Path, str] = {}

    if fixture_layout:
        if "go" in selected:
            outputs[base / "wire.go"] = render_go(doc, go_package)
        if "ts" in selected:
            outputs[base / "wire.ts"] = render_ts(doc)
        if "kt" in selected:
            outputs[base / "Wire.kt"] = render_kt(doc)
        return outputs

    if "go" in selected:
        outputs[base / "server/internal/contract/wire.go"] = render_go(doc, "contract")
        outputs[base / "server/cmd/p0/wire.go"] = render_go(doc, "main")
    if "ts" in selected:
        outputs[base / "admin/contract/wire.ts"] = render_ts(doc)
    if "kt" in selected:
        outputs[base / "android/contract/Wire.kt"] = render_kt(doc)
    return outputs


def check(
    spec: Path,
    write: bool = False,
    baseline: Path | None = BASELINE,
    out_dir: Path | None = None,
    go_package: str = "contract",
    fixture_layout: bool = False,
    targets: set[str] | None = None,
) -> None:
    doc = json.loads(spec.read_text(encoding="utf-8"))
    base_doc = json.loads(baseline.read_text(encoding="utf-8")) if baseline is not None else None
    outputs = generate(
        doc,
        baseline=base_doc,
        out_dir=out_dir,
        go_package=go_package,
        fixture_layout=fixture_layout,
        targets=targets,
    )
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
        selected_targets = {item.strip() for item in args.targets.split(",") if item.strip()}
        check(
            args.spec,
            write=args.write,
            baseline=args.baseline,
            out_dir=args.out_dir,
            go_package=args.go_package,
            fixture_layout=args.fixture_layout,
            targets=selected_targets,
        )
    except (KeyError, TypeError, ValueError) as exc:
        parser.error(str(exc))
