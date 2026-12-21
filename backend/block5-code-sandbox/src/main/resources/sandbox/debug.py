"""Restricted classroom Python. One isolated interpreter per debug session."""
import ast
import builtins
import json
import os
import reprlib
import sys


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


def check(tree):
    allowed = set(("Module Expr Assign AugAssign Name Load Store Constant List Tuple Dict Set "
                   "Subscript Slice BinOp UnaryOp BoolOp Compare If IfExp For While Break Continue "
                   "Pass ClassDef FunctionDef arguments arg Return Call keyword Attribute "
                   "JoinedStr FormattedValue ListComp comprehension").split())
    for node in ast.walk(tree):
        if isinstance(node, (ast.operator, ast.unaryop, ast.boolop, ast.cmpop)):
            continue
        if type(node).__name__ not in allowed:
            raise PermissionError("仅支持基础教学语句")
        if isinstance(node, ast.Name) and (node.id.startswith("_") or node.id in
                {"open", "exec", "eval", "compile", "input", "globals", "locals", "getattr", "setattr"}):
            raise PermissionError("禁止访问系统或动态执行")
        if isinstance(node, ast.Attribute) and (node.attr.startswith("_") or node.attr in
                {"format", "format_map", "mro"}):
            raise PermissionError("禁止访问内部属性")
        if isinstance(node, (ast.FunctionDef, ast.ClassDef)):
            if node.decorator_list or (node.name.startswith("_") and node.name != "__init__"):
                raise PermissionError("不支持装饰器和特殊方法")
            if isinstance(node, ast.ClassDef) and (node.bases or node.keywords):
                raise PermissionError("仅支持普通数据类")


output = []
budget = 16384
remaining = 5000
mode = ""
points = set()
printer = reprlib.Repr()
printer.maxstring = 180


def emit(status, message="", line=None, values=None):
    print(json.dumps(dict(status=status, line=line, values=values or {},
                          output="".join(output), message=message)), flush=True)
    output.clear()


def capture(*args, sep=" ", end="\n"):
    global budget
    text = (sep.join(map(str, args)) + end).encode("utf-8")
    output.append(text[:budget].decode("utf-8", "ignore"))
    if len(text) > budget:
        raise TimeoutError("输出超过 16 KB")
    budget -= len(text)


def command():
    global points, mode
    data = json.loads(sys.stdin.readline())
    mode = data["command"]
    points = set(data["breakpoints"])


def trace(frame, event, arg):
    global remaining
    if frame.f_code.co_filename != "<lesson>":
        return None
    if event == "line":
        remaining -= 1
        if remaining < 0:
            raise TimeoutError("超过 5000 步，请检查循环退出条件")
        line = frame.f_lineno
        if mode == "STEP" or line in points:
            values = {k: printer.repr(v)[:200] for k, v in sorted(frame.f_locals.items())
                      if not k.startswith("_") and not callable(v)}
            emit("PAUSED", f"暂停于第 {line} 行", line, values)
            command()
    return trace


try:
    limit_memory()
    tree = ast.parse(json.loads(sys.stdin.readline())["source"], "<lesson>")
    check(tree)
    code = compile(tree, "<lesson>", "exec")
    safe = {k: getattr(builtins, k) for k in (
        "abs bool dict enumerate float int len list max min range reversed round set sorted "
        "str sum tuple zip all any __build_class__").split()}
    safe["print"] = capture
    emit("READY")
    command()
    sys.settrace(trace)
    try:
        exec(code, {"__builtins__": safe, "__name__": "lesson"})
    finally:
        sys.settrace(None)
    emit("COMPLETED", "执行完成")
except PermissionError as error:
    emit("BLOCKED", str(error))
except TimeoutError as error:
    emit("TIMEOUT", str(error))
except Exception as error:
    emit("ERROR", type(error).__name__ + ": " + str(error)[:240])
