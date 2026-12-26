"""Restricted classroom Python. One isolated interpreter per debug session."""
import ast
import builtins
import json
import os
import reprlib
import sys


class SandboxBlockedError(PermissionError):
    def __init__(self, rule, line, message):
        super().__init__(message)
        self.rule = rule
        self.line = line


class SandboxLimitError(BaseException):
    """Not a subclass of Exception so user `except Exception:` cannot swallow step/output guards."""
    pass


def limit_memory():
    limit = 128 * 1024 * 1024
    if os.name == "nt":
        import ctypes as c
        from ctypes import wintypes as w

        class Basic(c.Structure):
            _fields_ = [("times", c.c_int64 * 2), ("flags", w.DWORD),
                        ("working", c.c_size_t * 2), ("processes", w.DWORD),
                        ("affinity", c.c_size_t), ("priority", w.DWORD), ("schedule", w.DWORD)]

        class Extended(c.Structure):
            _fields_ = [("basic", Basic), ("io", c.c_uint64 * 6),
                        ("process_memory", c.c_size_t), ("other", c.c_size_t * 3)]

        kernel = c.WinDLL("kernel32", use_last_error=True)
        kernel.CreateJobObjectW.restype = w.HANDLE
        job = w.HANDLE(kernel.CreateJobObjectW(None, None))
        limits = Extended()
        limits.basic.flags = 0x100  # JOB_OBJECT_LIMIT_PROCESS_MEMORY
        limits.process_memory = limit
        if not (job and kernel.SetInformationJobObject(job, 9, c.byref(limits), c.sizeof(limits))
                and kernel.AssignProcessToJobObject(job, w.HANDLE(-1))):
            raise RuntimeError("无法启用内存限制")
    else:
        import resource
        resource.setrlimit(resource.RLIMIT_AS, (limit, limit))


FORBIDDEN_NAMES = {
    "open", "exec", "eval", "compile", "input", "globals", "locals",
    "vars", "dir", "getattr", "setattr", "delattr", "breakpoint",
    "type", "object", "memoryview", "super", "__import__", "__builtins__"
}

FORBIDDEN_ATTRS = {"format", "format_map", "mro"}


def check(tree):
    allowed = set((
        "Module Expr Assign AugAssign AnnAssign Delete Name Load Store Del Constant "
        "List Tuple Dict Set Subscript Slice Starred BinOp UnaryOp BoolOp Compare "
        "If IfExp For While Break Continue Pass Assert Lambda Try ExceptHandler Raise "
        "ClassDef FunctionDef arguments arg Return Call keyword Attribute "
        "JoinedStr FormattedValue ListComp DictComp SetComp GeneratorExp comprehension"
    ).split())
    for node in ast.walk(tree):
        if isinstance(node, (ast.operator, ast.unaryop, ast.boolop, ast.cmpop)):
            continue
        lineno = getattr(node, "lineno", None)
        node_type = type(node).__name__
        if node_type not in allowed:
            hint = "不支持 import 导入外部模块" if node_type in ("Import", "ImportFrom") else "仅支持基础教学语句"
            prefix = f"第 {lineno} 行" if lineno else "代码"
            raise SandboxBlockedError(
                f"DISALLOWED_SYNTAX:{node_type}",
                lineno,
                f"{prefix}使用了沙箱不支持的语法 [{node_type}]（{hint}）",
            )
        if isinstance(node, ast.Name):
            name = node.id
            # 允许常规入口判断 if __name__ == "__main__":（仅限只读），禁止改写 __name__
            if name == "__name__":
                if not isinstance(node.ctx, ast.Load):
                    prefix = f"第 {lineno} 行" if lineno else "代码"
                    raise SandboxBlockedError(
                        "FORBIDDEN_IDENTIFIER:__name__",
                        lineno,
                        f"{prefix}禁止修改特殊变量 __name__",
                    )
                continue
            # 禁止所有双下划线 dunder 名称及高危内建函数；允许单下划线占位符 _ 与私有辅助名 _helper
            if name.startswith("__") or name in FORBIDDEN_NAMES:
                prefix = f"第 {lineno} 行" if lineno else "代码"
                raise SandboxBlockedError(
                    f"FORBIDDEN_IDENTIFIER:{name}",
                    lineno,
                    f"{prefix}命中安全规则 [FORBIDDEN_IDENTIFIER:{name}]：禁止访问系统或动态执行",
                )
        if isinstance(node, ast.Attribute) and (node.attr.startswith("_") or node.attr in FORBIDDEN_ATTRS):
            prefix = f"第 {lineno} 行" if lineno else "代码"
            raise SandboxBlockedError(
                f"FORBIDDEN_ATTRIBUTE:{node.attr}",
                lineno,
                f"{prefix}命中安全规则 [FORBIDDEN_ATTRIBUTE:{node.attr}]：禁止访问内部属性",
            )
        if isinstance(node, (ast.FunctionDef, ast.ClassDef)):
            if node.decorator_list:
                prefix = f"第 {lineno} 行" if lineno else "代码"
                raise SandboxBlockedError(
                    "UNSUPPORTED_DECORATOR",
                    lineno,
                    f"{prefix}命中安全规则 [UNSUPPORTED_DECORATOR]：不支持装饰器语法",
                )
            if node.name.startswith("__") and node.name != "__init__":
                prefix = f"第 {lineno} 行" if lineno else "代码"
                raise SandboxBlockedError(
                    f"UNSUPPORTED_DUNDER_DEF:{node.name}",
                    lineno,
                    f"{prefix}命中安全规则 [UNSUPPORTED_DUNDER_DEF:{node.name}]：不支持自定义特殊方法",
                )
            if isinstance(node, ast.ClassDef) and (node.bases or node.keywords):
                prefix = f"第 {lineno} 行" if lineno else "代码"
                raise SandboxBlockedError(
                    "UNSUPPORTED_CLASS_INHERITANCE",
                    lineno,
                    f"{prefix}命中安全规则 [UNSUPPORTED_CLASS_INHERITANCE]：仅支持普通无继承数据类",
                )


output = []
budget = 16384
remaining = 5000
mode = ""
points = set()
printer = reprlib.Repr()
printer.maxstring = 180


def emit(status, message="", line=None, values=None, rule=None):
    payload = dict(
        status=status,
        line=line,
        values=values or {},
        output="".join(output),
        message=message,
    )
    if rule:
        payload["rule"] = rule
    print(json.dumps(payload), flush=True)
    output.clear()


def capture(*args, sep=" ", end="\n"):
    global budget
    text = (sep.join(map(str, args)) + end).encode("utf-8")
    output.append(text[:budget].decode("utf-8", "ignore"))
    if len(text) > budget:
        raise SandboxLimitError("输出超过 16 KB")
    budget -= len(text)


def command():
    global points, mode
    line = sys.stdin.readline()
    if not line:
        sys.exit(0)
    data = json.loads(line)
    mode = data["command"]
    points = set(data["breakpoints"])


def trace(frame, event, arg):
    global remaining
    if frame.f_code.co_filename != "<lesson>":
        return None
    if event == "line":
        remaining -= 1
        if remaining < 0:
            raise SandboxLimitError("超过 5000 步，请检查循环退出条件")
        line = frame.f_lineno
        if mode == "STEP" or line in points:
            values = {k: printer.repr(v)[:200] for k, v in sorted(frame.f_locals.items())
                      if not k.startswith("_") and not callable(v)}
            emit("PAUSED", f"暂停于第 {line} 行", line, values)
            command()
    return trace


try:
    req = json.loads(sys.stdin.readline())
    check_only = bool(req.get("checkOnly", False))
    if not check_only:
        limit_memory()
    tree = ast.parse(req["source"], "<lesson>")
    check(tree)
    code = compile(tree, "<lesson>", "exec")
    if check_only:
        emit("READY", "预检通过")
        sys.exit(0)
    safe = {k: getattr(builtins, k) for k in (
        "abs bool dict enumerate float int len list max min range reversed round set sorted "
        "str sum tuple zip all any pow divmod chr ord map filter hex bin oct "
        "Exception ValueError IndexError KeyError ZeroDivisionError TypeError AssertionError "
        "__build_class__"
    ).split()}
    safe["print"] = capture
    emit("READY")
    command()
    sys.settrace(trace)
    try:
        exec(code, {"__builtins__": safe, "__name__": "__main__"})
    finally:
        sys.settrace(None)
    emit("COMPLETED", "执行完成")
except SandboxBlockedError as error:
    emit("BLOCKED", str(error), line=error.line, rule=error.rule)
except PermissionError as error:
    emit("BLOCKED", str(error), rule="PERMISSION_DENIED")
except SyntaxError as error:
    lineno = getattr(error, "lineno", None)
    prefix = f"第 {lineno} 行" if lineno else "代码"
    emit("ERROR", f"{prefix}存在 Python 语法错误: {error.msg}", line=lineno, rule="SYNTAX_ERROR")
except (SandboxLimitError, TimeoutError) as error:
    emit("TIMEOUT", str(error))
except Exception as error:
    emit("ERROR", type(error).__name__ + ": " + str(error)[:240])
