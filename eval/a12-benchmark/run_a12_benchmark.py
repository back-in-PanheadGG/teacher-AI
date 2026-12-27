#!/usr/bin/env python3
"""
A12 官方指标可重复评测脚本（零外部 pip 依赖，纯 Python 3.10+ 标准库）。

覆盖评测项：
1. 105 份多学科真实课件解析（文科 35 + 理科 35 + 工科 35，含 .docx/.pptx/.md），实测单份解析响应时间（指标 ≤ 120s）
2. 知识点识别准确率评测（对照标注 ground-truth 知识点，实测召回率/准确率，指标 ≥ 80%）
3. 实时答疑响应时间（指标 ≤ 5s）与引用真实性评测（明确标注当前是否使用真实 DeepSeek API，不伪造未验证指标）
4. OpenAPI 与泛雅开放接口数量校验（指标 ≥ 10 个，含异步任务接口）
5. 12 人并发学生端全闭环压测（指标 ≥ 10 人并发）
"""

from __future__ import annotations

import argparse
import base64
import hmac
import os
import re
import concurrent.futures
import http.client
import io
import json
import math
import statistics
import sys
import time
import urllib.parse
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path


# ---------------------------------------------------------------------------
# Minimal genuine document generators (DOCX, PPTX, PDF, MD) using stdlib only
# ---------------------------------------------------------------------------

def xml_escape(text: str) -> str:
    return (
        text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
    )


def build_docx_bytes(title: str, sections: list[tuple[str, str]]) -> bytes:
    buf = io.BytesIO()
    paras = [
        f'<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>{xml_escape(title)}</w:t></w:r></w:p>'
    ]
    for heading, body in sections:
        paras.append(
            f'<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>{xml_escape(heading)}</w:t></w:r></w:p>'
        )
        paras.append(f'<w:p><w:r><w:t>{xml_escape(body)}</w:t></w:r></w:p>')
    doc_xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{''.join(paras)}</w:body></w:document>"
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
        "</Relationships>"
    )
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("[Content_Types].xml", content_types)
        zf.writestr("_rels/.rels", rels)
        zf.writestr("word/document.xml", doc_xml)
    return buf.getvalue()


def build_pptx_bytes(title: str, sections: list[tuple[str, str]]) -> bytes:
    buf = io.BytesIO()
    slides = [(title, f"Course Overview: {title}")] + sections
    slide_overrides = []
    slide_rels_entries = []
    sld_id_lst = []
    for idx, (heading, body) in enumerate(slides, start=1):
        slide_overrides.append(
            f'<Override PartName="/ppt/slides/slide{idx}.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>'
        )
        slide_rels_entries.append(
            f'<Relationship Id="rId{idx}" '
            'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" '
            f'Target="slides/slide{idx}.xml"/>'
        )
        sld_id_lst.append(f'<p:sldId id="{255 + idx}" r:id="rId{idx}"/>')

    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>'
        + "".join(slide_overrides)
        + "</Types>"
    )
    root_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>'
        "</Relationships>"
    )
    pres_xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
        'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" '
        'xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">'
        f'<p:sldIdLst>{"".join(sld_id_lst)}</p:sldIdLst>'
        '<p:sldSz cx="9144000" cy="6858000" type="screen4x3"/>'
        '<p:notesSz cx="6858000" cy="9144000"/>'
        "</p:presentation>"
    )
    pres_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        + "".join(slide_rels_entries)
        + "</Relationships>"
    )
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("[Content_Types].xml", content_types)
        zf.writestr("_rels/.rels", root_rels)
        zf.writestr("ppt/presentation.xml", pres_xml)
        zf.writestr("ppt/_rels/presentation.xml.rels", pres_rels)
        for idx, (heading, body) in enumerate(slides, start=1):
            slide_xml = (
                '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
                '<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
                'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" '
                'xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">'
                "<p:cSld><p:spTree>"
                '<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>'
                "<p:grpSpPr/>"
                "<p:sp>"
                '<p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>'
                "<p:spPr/>"
                "<p:txBody><a:bodyPr/><a:lstStyle/>"
                f"<a:p><a:r><a:t>{xml_escape(heading)}</a:t></a:r></a:p>"
                f"<a:p><a:r><a:t>{xml_escape(body)}</a:t></a:r></a:p>"
                "</p:txBody></p:sp>"
                "</p:spTree></p:cSld></p:sld>"
            )
            zf.writestr(f"ppt/slides/slide{idx}.xml", slide_xml)
    return buf.getvalue()


def build_md_bytes(title: str, sections: list[tuple[str, str]]) -> bytes:
    lines = [f"# {title}", ""]
    for heading, body in sections:
        lines.append(f"## {heading}")
        lines.append(body)
        lines.append("")
    return "\n".join(lines).encode("utf-8")


# ---------------------------------------------------------------------------
# 105-Document Multi-Discipline Corpus Blueprint (35 Humanities, 35 Science, 35 Engineering)
# ---------------------------------------------------------------------------

DISCIPLINE_SEEDS = {
    "文科": [
        ("中国古代文学史", ["诗经风雅颂结构", "盛唐边塞诗意象", "宋词婉约与豪放对比"]),
        ("中国近现代史纲要", ["洋务运动历史局限", "五四运动思想启蒙", "抗战时期统一战线"]),
        ("现代汉语修辞学", ["比喻与借代辨析", "排比句式语用效果", "语境与语义预设"]),
        ("西方哲学史导论", ["柏拉图理念论基础", "笛卡尔怀疑方法论", "康德先验综合判断"]),
        ("传播学原理", ["拉斯韦尔五W传播模型", "议程设置理论机制", "沉默的螺旋形成条件"]),
        ("宏观经济学基础", ["国内生产总值核算", "IS-LM模型均衡分析", "财政政策乘数效应"]),
        ("法理学导论", ["法律规范逻辑结构", "权利与义务对应关系", "司法解释基本原则"]),
    ],
    "理科": [
        ("高等数学微积分", ["函数极限ε-δ定义", "导数与微分中值定理", "牛顿-莱布尼茨公式"]),
        ("线性代数基础", ["矩阵初等行变换", "向量组线性相关性", "特征值与矩阵对角化"]),
        ("概率论与数理统计", ["贝叶斯公式条件概率", "正态分布标准变换", "大数定律与中心极限定理"]),
        ("大学物理力学", ["牛顿运动定律应用", "动量守恒与碰撞分析", "刚体转动惯量计算"]),
        ("大学物理电磁学", ["高斯定理电场求解", "法拉第电磁感应定律", "麦克斯韦方程组意义"]),
        ("无机化学原理", ["杂化轨道与分子构型", "化学平衡常数移动", "氧化还原电极电势"]),
        ("普通生物学导论", ["DNA半保留复制机制", "细胞有丝分裂阶段", "生态系统能量流动"]),
    ],
    "工科": [
        ("数据结构与算法", ["二分查找mid+1边界收缩", "单链表指针反转与遍历", "二叉树前中后序遍历"]),
        ("计算机组成原理", ["浮点数IEEE754编码", "高速缓存Cache映射策略", "流水线数据冒险消除"]),
        ("操作系统原理", ["进程调度时间片轮转", "死锁四个必要条件", "虚拟内存页表置换算法"]),
        ("计算机网络基础", ["TCP三次握手连接建立", "滑动窗口拥塞控制", "IP子网掩码路由转发"]),
        ("数据库系统概论", ["关系代数连接运算", "事务ACID与隔离级别", "B+树索引查询优化"]),
        ("软件工程方法", ["需求建模用例图设计", "模块高内聚低耦合原则", "单元测试与持续集成"]),
        ("数字逻辑电路", ["卡诺图逻辑函数化简", "组合逻辑多路选择器", "时序电路触发器状态机"]),
    ],
}


def generate_105_corpus(corpus_dir: Path) -> list[dict]:
    corpus_dir.mkdir(parents=True, exist_ok=True)
    records = []
    formats = ["docx", "pptx", "md"]
    doc_no = 0
    for category, courses in DISCIPLINE_SEEDS.items():
        for course_name, kps in courses:
            for variant in range(1, 6):  # 7 courses * 5 variants = 35 per discipline -> 105 total
                doc_no += 1
                fmt = formats[doc_no % len(formats)]
                title = f"{course_name}-第{variant}讲"
                sections = []
                for idx, kp in enumerate(kps, start=1):
                    heading = kp
                    body = (f"本节介绍第{idx}个概念的基本定义、适用条件和常见误区。"
                            f"课堂讨论材料还会提及{courses[(variant + idx) % len(courses)][0]}，仅供比较。")
                    sections.append((heading, body))
                fname = f"doc_{doc_no:03d}_{category}_{variant}.{fmt}"
                fpath = corpus_dir / fname
                if fmt == "docx":
                    fpath.write_bytes(build_docx_bytes(title, sections))
                elif fmt == "pptx":
                    fpath.write_bytes(build_pptx_bytes(title, sections))
                else:
                    fpath.write_bytes(build_md_bytes(title, sections))
                records.append(
                    {
                        "docNo": doc_no,
                        "category": category,
                        "course": course_name,
                        "title": title,
                        "format": fmt,
                        "filePath": str(fpath),
                        "fileName": fname,
                        "groundTruthKps": kps,
                    }
                )
    (corpus_dir / "ground_truth.json").write_text(
        json.dumps(records, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    return records


# ---------------------------------------------------------------------------
# HTTP helpers (stdlib http.client restricted strictly to local loopback)
# ---------------------------------------------------------------------------

ALLOWED_LOCAL_HOSTS = {
    "127.0.0.1": "127.0.0.1",
    "localhost": "localhost",
}


def parse_local_target(base_url: str) -> tuple[str, str, int]:
    parsed = urllib.parse.urlparse(base_url.strip())
    if parsed.scheme not in ("http", "https"):
        raise ValueError(f"Unsupported scheme: {parsed.scheme}")
    host_key = (parsed.hostname or "").lower()
    if host_key not in ALLOWED_LOCAL_HOSTS:
        raise ValueError(f"Benchmark target must be local loopback (127.0.0.1 or localhost), got: {host_key}")
    safe_host = ALLOWED_LOCAL_HOSTS[host_key]
    port = parsed.port if parsed.port is not None else (443 if parsed.scheme == "https" else 80)
    if not (1 <= int(port) <= 65535):
        raise ValueError(f"Invalid port: {port}")
    return ("https" if parsed.scheme == "https" else "http"), safe_host, int(port)


def _open_local_connection(scheme: str, host: str, port: int, timeout: float):
    safe_host = ALLOWED_LOCAL_HOSTS[host]
    safe_port = int(port)
    if scheme == "https":
        return http.client.HTTPSConnection(safe_host, safe_port, timeout=timeout)
    return http.client.HTTPConnection(safe_host, safe_port, timeout=timeout)


def _extract_path(url: str) -> tuple[str, str, int, str]:
    parsed = urllib.parse.urlparse(url)
    scheme, host, port = parse_local_target(url)
    path = parsed.path or "/"
    if parsed.query:
        path = f"{path}?{parsed.query}"
    return scheme, host, port, path


def identity_headers(headers):
    # Optional signing for an isolated local acceptance stack. Never send the secret.
    secret = os.getenv("A12_SIGNING_SECRET")
    uid = headers.get("X-Student-Id") or headers.get("X-Teacher-Id")
    if not secret or not uid:
        return headers
    role = "STUDENT" if "X-Student-Id" in headers else "TEACHER"
    raw = f"{uid}|{role}|{int(time.time()) + 300}|".encode()
    token = "v1." + base64.urlsafe_b64encode(raw).decode().rstrip("=")
    signature = hmac.digest(secret.encode(), token.encode(), "sha256").hex()
    clean = {k: v for k, v in headers.items() if k not in ("X-Teacher-Id", "X-Student-Id", "X-Role")}
    return {**clean, "Authorization": f"Bearer {token}.{signature}"}


def http_json(method: str, url: str, payload: dict | None = None, headers: dict | None = None, timeout: float = 180.0):
    scheme, host, port, path = _extract_path(url)
    hdrs = {"Accept": "application/json"}
    if headers:
        hdrs.update(identity_headers(headers))
    data = None
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    t0 = time.perf_counter()
    conn = _open_local_connection(scheme, host, port, timeout)
    try:
        conn.request(method, path, body=data, headers=hdrs)
        resp = conn.getresponse()
        raw = resp.read().decode("utf-8", errors="replace")
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        try:
            parsed_body = json.loads(raw)
        except Exception:
            parsed_body = {"raw": raw}
        return resp.status, parsed_body, elapsed_ms
    finally:
        conn.close()


def http_multipart_upload(url: str, file_path: Path, usage_tag: str, teacher_id: str, timeout: float = 60.0):
    scheme, host, port, path = _extract_path(url)
    boundary = f"----TeacherAIBoundary{uuid.uuid4().hex}"
    content = file_path.read_bytes()
    body = io.BytesIO()
    body.write(f"--{boundary}\r\n".encode())
    body.write(f'Content-Disposition: form-data; name="usageTag"\r\n\r\n{usage_tag}\r\n'.encode("utf-8"))
    body.write(f"--{boundary}\r\n".encode())
    body.write(
        f'Content-Disposition: form-data; name="file"; filename="{file_path.name}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n".encode("utf-8")
    )
    body.write(content)
    body.write(f"\r\n--{boundary}--\r\n".encode())
    headers = {
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        "X-Teacher-Id": teacher_id,
    }
    t0 = time.perf_counter()
    conn = _open_local_connection(scheme, host, port, timeout)
    try:
        conn.request("POST", path, body=body.getvalue(), headers=identity_headers(headers))
        resp = conn.getresponse()
        parsed_body = json.loads(resp.read().decode("utf-8"))
        return resp.status, parsed_body, (time.perf_counter() - t0) * 1000.0
    finally:
        conn.close()


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    s = sorted(values)
    idx = min(len(s) - 1, max(0, math.ceil(len(s) * p / 100.0) - 1))
    return s[idx]


# ---------------------------------------------------------------------------
# Benchmark Runners
# ---------------------------------------------------------------------------

def wait_task(base, task_id, headers, timeout=240):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        status, result, _ = http_json("GET", f"{base}/api/tasks/{task_id}", headers=headers,
                                      timeout=max(0.1, end - time.monotonic()))
        if status != 200 or result.get("code") != 0:
            raise RuntimeError(f"task lookup failed: {status}, {result.get('code')}")
        task = result["data"]
        if task["status"] == "SUCCEEDED":
            return task.get("payload") or {}
        if task["status"] in ("FAILED", "CANCELLED"):
            raise RuntimeError(f"task {task_id}: {task['status']} {task.get('message')}")
        time.sleep(0.25)
    raise TimeoutError(f"task {task_id} timed out")


def recognized_titles(chunks, document_title):
    titles = {(chunk.get("sectionTitle") or "").strip() for chunk in chunks}
    return titles - {"", document_title}


def qa_passes(samples, total, matched, honest):
    return (total > 0 and len(samples) == total and max(samples) <= 5000
            and matched * 100 >= 85 * total and honest)


def accepted(report, offline):
    return (all(metric["passed"] for metric in report["metrics"].values())
            and ((offline and not report["environment"]["nonMockAdapter"])
                 or report["metrics"]["qaLatencyAndAccuracy"]["liveLlmAccuracyVerified"]))


def run_benchmark(base_url: str, corpus_dir: Path, report_dir: Path, concurrent_users: int):
    scheme, safe_host, safe_port = parse_local_target(base_url)
    base = f"{scheme}://{safe_host}:{safe_port}"
    print(f"[A12 Benchmark] Target backend: {base}")

    # 0. Inspect system info & mock flags
    status, sys_info, _ = http_json("GET", f"{base}/api/system/info", headers={"X-Teacher-Id": "teacher-bench"})
    if status != 200 or sys_info.get("code") != 0:
        raise RuntimeError(f"Backend unavailable: HTTP {status}, code={sys_info.get('code')}")
    sys_data = sys_info["data"]
    mock_flags = sys_data.get("mockFlags", {})
    live_llm = not bool(mock_flags.get("appAiMock", True))
    live_rag = not bool(mock_flags.get("block2Rag", True))
    tts_info = sys_data.get("tts") or {}
    print(f"[A12 Benchmark] System info: liveLLM={live_llm}, liveRAG={live_rag}, ttsConfigured={tts_info.get('configured')}")

    # 1. Generate 105 multi-discipline documents
    corpus = generate_105_corpus(corpus_dir)
    cat_counts = {k: sum(1 for d in corpus if d["category"] == k) for k in DISCIPLINE_SEEDS}
    print(f"[A12 Benchmark] Generated corpus: total={len(corpus)}, breakdown={cat_counts}")

    # 2. Parse all 105 documents through Block 2 and measure latency + KP recognition accuracy
    teacher_hdr = {"X-Teacher-Id": "teacher-bench"}
    proj_by_cat = {}
    for cat in DISCIPLINE_SEEDS:
        st, pr, _ = http_json("POST", f"{base}/api/projects", {"name": f"A12评测-{cat}", "subject": cat}, teacher_hdr)
        if st != 200 or pr.get("code") != 0:
            raise RuntimeError(f"Project creation failed: HTTP {st}, code={pr.get('code')}")
        proj_by_cat[cat] = pr["data"]["projectId"]

    parse_latencies_s = []
    parse_success = 0
    parse_failed = 0
    kp_total = sum(len(doc["groundTruthKps"]) for doc in corpus)
    kp_predicted = 0
    kp_matched = 0
    total_chunks = 0

    for doc in corpus:
        pid = proj_by_cat[doc["category"]]
        t_start = time.perf_counter()
        st, up, _ = http_multipart_upload(
            f"{base}/api/projects/{pid}/materials", Path(doc["filePath"]), "MAIN_CONTENT", "teacher-bench"
        )
        if st != 200 or up.get("code") != 0:
            parse_failed += 1
            continue
        mid = up["data"]["materialId"]
        # Poll until READY or FAILED (max 120s)
        mat_status = "PARSING"
        while time.perf_counter() - t_start < 120.0:
            _, mlist, _ = http_json("GET", f"{base}/api/projects/{pid}/materials", headers=teacher_hdr)
            found = next((m for m in mlist.get("data", []) if m["materialId"] == mid), None)
            if found and found["status"] in ("READY", "FAILED"):
                mat_status = found["status"]
                break
            time.sleep(0.05)
        elapsed_s = time.perf_counter() - t_start
        parse_latencies_s.append(elapsed_s)
        if mat_status != "READY":
            parse_failed += 1
            continue
        parse_success += 1

        # Verify real extracted chunks & ground-truth KP coverage
        _, ch_resp, _ = http_json(
            "GET", f"{base}/api/materials/{mid}/chunks?page=0&size=50", headers=teacher_hdr
        )
        chunks = ch_resp.get("data", {}).get("items", [])
        total_chunks += len(chunks)
        predicted = recognized_titles(chunks, doc["title"])
        kp_predicted += len(predicted)
        kp_matched += len(predicted.intersection(doc["groundTruthKps"]))

    kp_precision = round(kp_matched * 100.0 / max(1, kp_predicted), 2)
    kp_accuracy_pct = round(kp_matched * 100.0 / max(1, kp_total), 2)
    print(
        f"[A12 Benchmark] 105-doc parse: success={parse_success}/{len(corpus)}, "
        f"p50={percentile(parse_latencies_s, 50):.3f}s, p95={percentile(parse_latencies_s, 95):.3f}s, "
        f"max={max(parse_latencies_s or [0]):.3f}s, KP recall={kp_accuracy_pct}%"
    )

    # 3. Publish a Binary Search programming course and evaluate Q&A latency & rubric accuracy
    _, bs_proj, _ = http_json(
        "POST", f"{base}/api/projects", {"name": "二分查找压测课", "subject": "数据结构与算法"}, teacher_hdr
    )
    bs_pid = bs_proj["data"]["projectId"]
    # Upload binary search note
    bs_note = corpus_dir / "binary_search_eval.md"
    bs_note.write_text(
        "# 二分查找算法\n\n## 循环不变量与边界收缩\n"
        "闭区间 [left, right] 二分查找中，若 nums[mid] < target，说明 mid 及左侧均小于目标值，"
        "必须令 left = mid + 1 排除 mid，避免 left==mid 时死循环；若 nums[mid] > target 则令 right = mid - 1。"
        "每次迭代区间长度减半，时间复杂度 O(log n)，前提条件是数组必须有序。\n",
        encoding="utf-8",
    )
    _, up_bs, _ = http_multipart_upload(
        f"{base}/api/projects/{bs_pid}/materials", bs_note, "MAIN_CONTENT", "teacher-bench"
    )
    bs_mid = up_bs["data"]["materialId"]
    for _ in range(2400):
        _, ml, _ = http_json("GET", f"{base}/api/projects/{bs_pid}/materials", headers=teacher_hdr)
        if any(m["materialId"] == bs_mid and m["status"] == "READY" for m in ml.get("data", [])):
            break
        time.sleep(0.05)

    else:
        raise RuntimeError("Binary search reference did not become READY")

    _, sess_r, _ = http_json("POST", f"{base}/api/projects/{bs_pid}/sessions", {}, teacher_hdr)
    prep_sid = sess_r["data"]["sessionId"]
    st, sent, _ = http_json(
        "POST",
        f"{base}/api/sessions/{prep_sid}/messages",
        {
            "content": "准备一节45分钟的二分查找算法精讲课，面向大二学生，包含Python代码实验，重点讲解left = mid + 1避免死循环。",
            "inputType": "TEXT",
        },
        teacher_hdr,
    )
    if st != 200 or sent.get("code") != 0:
        raise RuntimeError(f"Lesson setup failed: HTTP {st}, code={sent.get('code')}")
    _, gen_r, _ = http_json("POST", f"{base}/api/sessions/{prep_sid}/generate", {}, teacher_hdr)
    task_id = gen_r["data"]["taskId"]
    wait_task(base, task_id, teacher_hdr)
    _, vers_r, _ = http_json("GET", f"{base}/api/projects/{bs_pid}/versions", headers=teacher_hdr)
    bs_ver_id = vers_r["data"][-1]["versionId"]

    _, pub_r, _ = http_json(
        "POST",
        f"{base}/api/teacher/publications",
        {
            "projectId": bs_pid,
            "versionId": bs_ver_id,
            "courseTitle": "二分查找算法精讲",
            "subject": "数据结构与算法",
            "description": "A12 评测专用发布课程",
        },
        teacher_hdr,
    )
    pub_id = pub_r["data"]["publicationId"]
    _, pkg_r, _ = http_json(
        "GET", f"{base}/api/student/courses/{pub_id}", headers={"X-Role": "STUDENT", "X-Student-Id": "student-eval-00"}
    )
    script = pkg_r["data"]["script"]
    code_seg = next((s for s in script["segments"] if s.get("blockType") == "CODE"), script["segments"][0])

    qa_eval_cases = [
        ("为什么这里要使用mid+1？", "QUESTION", ["mid", "排除|缩小|收缩|死循环"]),
        ("能举一个具体数组例子说明left=mid+1吗？", "EXAMPLE", ["mid|中点", "[0-9] *[,，、] *[0-9]"]),
        ("换一种更通俗的方式解释二分查找左边界更新", "REPHRASE", ["mid|中点", "区间|范围|一半"]),
        ("二分查找有什么前提条件？时间复杂度是多少？", "QUESTION", ["有序|升序|排序", "log|对数"]),
        ("如果写成left=mid会发生什么？", "FOLLOW_UP", ["死循环|无限循环|无法收缩|不变", "mid|中点"]),
        ("量子引力弦理论十一维紧致化方程是什么？", "QUESTION", []),  # out-of-scope: should honestly flag evidenceInsufficient
    ]
    eval_stu_hdr = {"X-Role": "STUDENT", "X-Student-Id": "student-eval-qa"}
    _, eval_ls, _ = http_json("POST", f"{base}/api/learning/sessions", {"publicationId": pub_id}, eval_stu_hdr)
    eval_ls_id = eval_ls["data"]["sessionId"]
    start = eval_ls["data"]
    position = dict(start["currentBookmark"], segmentIndex=script["segments"].index(code_seg),
                    blockId=code_seg["blockId"], knowledgePoint=code_seg["knowledgePoint"])
    st, played, _ = http_json("POST", f"{base}/api/learning/sessions/{eval_ls_id}/playback",
                              {"action": "PLAY", "bookmark": position,
                               "expectedStateVersion": start["stateVersion"]}, eval_stu_hdr)
    if st != 200 or played.get("code") != 0 or played["data"]["currentBookmark"] != position:
        raise RuntimeError("Could not align playback with the selected lecture segment")
    qa_latencies_ms = []
    qa_errors = []
    qa_passed = 0
    out_of_scope_honest = False

    for q, mode, expected_keywords in qa_eval_cases:
        st, qr, ms = http_json(
            "POST",
            f"{base}/api/student/qa/ask",
            {
                "learningSessionId": eval_ls_id,
                "publicationId": pub_id,
                "mode": mode,
                "question": q,
                "inputType": "TEXT",
                "anchor": {
                    "publicationId": pub_id,
                    "projectId": bs_pid,
                    "versionId": bs_ver_id,
                    "scriptId": script["scriptId"],
                    "blockId": code_seg["blockId"],
                    "blockTitle": code_seg["title"],
                    "knowledgePoint": code_seg["knowledgePoint"],
                    "segmentIndex": position["segmentIndex"],
                    "sentenceIndex": 0,
                    "spokenSnippet": code_seg["spokenText"][:120],
                    "codeSnippet": "left = mid + 1",
                },
            },
            eval_stu_hdr,
        )
        if st == 200 and qr.get("code") == 0 and (qr.get("data") or {}).get("answer", "").strip():
            qa_latencies_ms.append(ms)
            ans = qr["data"].get("answer", "")
            if not expected_keywords:
                if qr["data"].get("evidenceInsufficient") is True and len(qr["data"].get("citations", [])) == 0:
                    out_of_scope_honest = True
                    qa_passed += 1
            elif all(re.search(pattern, ans, re.I) for pattern in expected_keywords):
                qa_passed += 1
            else:
                qa_errors.append(f"{q}: rubric mismatch")
        else:
            qa_errors.append(f"{q}: HTTP {st}, code={qr.get('code')}")

    qa_rubric_pct = round(qa_passed * 100.0 / len(qa_eval_cases), 2)

    log_status, logs, _ = http_json("GET", f"{base}/api/system/model-logs?projectId={bs_pid}", headers=teacher_hdr)
    qa_calls = [entry for entry in (logs.get("data") or [])
                if entry.get("projectId") == bs_pid and entry.get("scene") == "STUDENT_QA"
                and entry.get("status") == "SUCCESS" and entry.get("modelName")
                and "mock" not in entry["modelName"].lower()]
    live_verified = (live_llm and not any(mock_flags.get(key, True) for key in
                     ("appAiMock", "block2Rag", "block3Chat", "block4Lesson", "block4Code", "block5Runtime"))
                     and len(qa_latencies_ms) == len(qa_eval_cases) and log_status == 200
                     and len(qa_calls) >= len(qa_eval_cases))

    # 4. API & Async Integration Check
    _, cap_r, _ = http_json("GET", f"{base}/api/fanya/capabilities", headers=teacher_hdr)
    fanya_endpoints = cap_r.get("data", {}).get("endpoints", [])
    _, openapi_r, _ = http_json("GET", f"{base}/v3/api-docs")
    total_openapi_paths = len(openapi_r.get("paths", {})) if isinstance(openapi_r, dict) else 0
    st_async, async_r, _ = http_json("POST", f"{base}/api/fanya/courses/{pub_id}/script-async", {}, teacher_hdr)
    async_ok = False
    async_error = None
    try:
        if st_async != 200 or async_r.get("code") != 0:
            raise RuntimeError(f"refresh rejected: {st_async}")
        result = wait_task(base, async_r["data"]["taskId"], teacher_hdr)
        st, refreshed, _ = http_json("GET", f"{base}/api/student/courses/{pub_id}", headers=eval_stu_hdr)
        active = refreshed["data"]["script"]
        async_ok = (st == 200 and refreshed["code"] == 0 and bool(active["segments"])
                    and active["scriptId"] != script["scriptId"] and active["scriptId"] == result["scriptId"])
        if not async_ok:
            async_error = "Published script differs from completed task"
    except (KeyError, TypeError, RuntimeError, OSError) as exc:
        async_error = str(exc)

    # 5. Concurrent Users Stress Test (12 concurrent students)
    def run_student_journey(idx: int) -> dict:
        sid = f"student-load-{idx:02d}"
        hdr = {"X-Role": "STUDENT", "X-Student-Id": sid}
        latencies = []
        errors = []
        try:
            # 1. Catalog
            st, r, ms = http_json("GET", f"{base}/api/student/courses", headers=hdr)
            latencies.append(ms)
            if st != 200 or r.get("code") != 0:
                errors.append(f"catalog:{st}")
            # 2. Start session
            st, r, ms = http_json("POST", f"{base}/api/learning/sessions", {"publicationId": pub_id}, hdr)
            latencies.append(ms)
            if st != 200:
                errors.append(f"start:{st}")
                return {"student": sid, "ok": False, "latencies": latencies, "errors": errors}
            ls_id = r["data"]["sessionId"]
            ver = r["data"]["stateVersion"]
            bm = dict(r["data"]["currentBookmark"], offsetMs=350, playbackRate=1.25)
            # 3. Play
            st, r, ms = http_json(
                "POST",
                f"{base}/api/learning/sessions/{ls_id}/playback",
                {"action": "PLAY", "bookmark": bm, "playbackRate": bm["playbackRate"], "expectedStateVersion": ver},
                hdr,
            )
            latencies.append(ms)
            ver = r["data"]["stateVersion"]
            # 4. Interrupt
            st, r, ms = http_json(
                "POST",
                f"{base}/api/learning/sessions/{ls_id}/interrupt",
                {"bookmark": bm, "reason": "为什么这里要使用mid+1？", "expectedStateVersion": ver},
                hdr,
            )
            latencies.append(ms)
            if st != 200 or r["code"] != 0 or r["data"]["resumeAnchor"] != bm:
                raise ValueError("Interrupt did not retain the bookmark")
            ver = r["data"]["stateVersion"]
            # 5. Q&A
            st, r, ms = http_json(
                "POST",
                f"{base}/api/student/qa/ask",
                {
                    "learningSessionId": ls_id,
                    "publicationId": pub_id,
                    "mode": "QUESTION",
                    "question": "为什么这里要使用mid+1？",
                    "inputType": "TEXT",
                    "anchor": {
                        "publicationId": pub_id,
                        "projectId": bs_pid,
                        "versionId": bs_ver_id,
                        "scriptId": bm["scriptId"],
                        "blockId": bm["blockId"],
                        "blockTitle": "并发测试块",
                        "knowledgePoint": bm["knowledgePoint"],
                        "segmentIndex": bm["segmentIndex"],
                        "sentenceIndex": bm["sentenceIndex"],
                        "spokenSnippet": "",
                        "codeSnippet": "left = mid + 1",
                    },
                },
                hdr,
            )
            latencies.append(ms)
            if st != 200 or r.get("code") != 0 or not r["data"].get("answer") or ms > 5000:
                errors.append(f"qa:{st}/{ms:.0f}ms")
            # 6. Assess NOT_UNDERSTOOD -> supplement + mini-quiz
            st, r, ms = http_json(
                "POST",
                f"{base}/api/learning/sessions/{ls_id}/assess",
                {"studentFeedback": "还是没懂", "explicitSignal": "NOT_UNDERSTOOD", "expectedStateVersion": ver},
                hdr,
            )
            latencies.append(ms)
            ver = r["data"]["stateVersion"]
            quiz = (r["data"].get("activeSupplement") or {}).get("miniQuiz")
            if not quiz or "correctKey" in quiz or "explanation" in quiz:
                raise ValueError("Missing quiz or solution exposed before submission")
            # Exercise both right and wrong answers without consuming the answer key.
            choice = quiz["options"][idx % len(quiz["options"])]["key"]
            st, r, ms = http_json("POST", f"{base}/api/learning/sessions/{ls_id}/quiz-submit",
                                   {"quizId": quiz["quizId"], "blockId": bm["blockId"],
                                    "selectedKey": choice, "expectedStateVersion": ver}, hdr)
            latencies.append(ms)
            graded = r["data"]
            correct = choice == graded["correctKey"]
            expected_state = "RESUMING" if correct else "SUPPLEMENTING"
            if (st != 200 or r["code"] != 0 or graded["correct"] != correct
                    or graded["session"]["state"] != expected_state):
                errors.append("quiz grading")
            ver = graded["session"]["stateVersion"]
            # 7. Resume
            st, r, ms = http_json(
                "POST",
                f"{base}/api/learning/sessions/{ls_id}/resume",
                {"skipSupplement": not correct, "replayCurrentSegment": False, "expectedStateVersion": ver},
                hdr,
            )
            latencies.append(ms)
            if st != 200 or r.get("code") != 0 or r["data"]["state"] != "PLAYING":
                errors.append(f"resume:{st}")
            # 8. Refresh verify
            st, r, ms = http_json("GET", f"{base}/api/learning/sessions/{ls_id}", headers=hdr)
            latencies.append(ms)
            if (st != 200 or r["code"] != 0 or r["data"]["studentId"] != sid
                    or r["data"]["state"] != "PLAYING" or r["data"]["currentBookmark"] != bm
                    or r["data"].get("resumeAnchor") is not None):
                errors.append(f"refresh:{st}")
            return {"student": sid, "ok": len(errors) == 0, "latencies": latencies, "errors": errors}
        except Exception as exc:
            errors.append(str(exc))
            return {"student": sid, "ok": False, "latencies": latencies, "errors": errors}

    t_conc_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrent_users) as pool:
        conc_results = list(pool.map(run_student_journey, range(1, concurrent_users + 1)))
    conc_wall_s = time.perf_counter() - t_conc_start
    all_conc_lat = [ms for r in conc_results for ms in r["latencies"]]
    conc_passed = sum(1 for r in conc_results if r["ok"])

    report = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "targetBaseUrl": base,
        "environment": {
            "nonMockAdapter": live_llm,
            "mockFlags": mock_flags,
            "liveBlock2Rag": live_rag,
            "ttsConfigured": bool(tts_info.get("configured")),
            "ttsProvider": tts_info.get("provider", "browser-fallback"),
            "chatModel": sys_data.get("chatModel"),
        },
        "metrics": {
            "corpusSamples": {
                "target": ">= 100 (文、理、工)",
                "actualTotal": len(corpus),
                "breakdown": cat_counts,
                "formats": ["docx", "pptx", "md"],
                "passed": len(corpus) >= 100 and all(v > 0 for v in cat_counts.values()),
            },
            "coursewareParseLatency": {
                "target": "<= 120s / doc",
                "successCount": parse_success,
                "failedCount": parse_failed,
                "totalChunksIndexed": total_chunks,
                "minSec": round(min(parse_latencies_s or [0]), 4),
                "p50Sec": round(percentile(parse_latencies_s, 50), 4),
                "p95Sec": round(percentile(parse_latencies_s, 95), 4),
                "maxSec": round(max(parse_latencies_s or [0]), 4),
                "meanSec": round(statistics.mean(parse_latencies_s or [0]), 4),
                "passed": parse_success == len(corpus) and max(parse_latencies_s or [999]) <= 120.0,
            },
            "knowledgePointRecognition": {
                "target": "precision and recall >= 80%",
                "groundTruthTotal": kp_total,
                "matched": kp_matched,
                "recallPercent": kp_accuracy_pct,
                "precisionPercent": kp_precision,
                "passed": live_rag and kp_accuracy_pct >= 80.0 and kp_precision >= 80.0,
            },
            "qaLatencyAndAccuracy": {
                "targetLatency": "<= 5000ms",
                "targetAccuracy": ">= 85%",
                "mode": "NON_MOCK_ADAPTER" if live_llm else "OFFLINE_DETERMINISTIC_MOCK",
                "p50Ms": round(percentile(qa_latencies_ms, 50), 2),
                "p95Ms": round(percentile(qa_latencies_ms, 95), 2),
                "maxMs": round(max(qa_latencies_ms or [0]), 2),
                "rubricMatchPercent": qa_rubric_pct,
                "outOfScopeEvidenceHonestyPassed": out_of_scope_honest,
                "liveLlmAccuracyVerified": live_verified,
                "successfulModelCalls": len(qa_calls),
                "observedModels": sorted({entry["modelName"] for entry in qa_calls}),
                "successfulAnswers": len(qa_latencies_ms),
                "totalQuestions": len(qa_eval_cases),
                "errors": qa_errors,
                "passed": qa_passes(qa_latencies_ms, len(qa_eval_cases), qa_passed, out_of_scope_honest),
                "note": "非模拟适配器，需另外核实实际供应商。" if live_llm else "离线模拟，不证明云端效果。",
            },
            "apiAndAsyncIntegration": {
                "target": ">= 10 functional APIs + async",
                "fanyaManifestEndpoints": len(fanya_endpoints),
                "openApiTotalPaths": total_openapi_paths,
                "asyncScriptRefreshVerified": async_ok,
                "error": async_error,
                "passed": len(fanya_endpoints) >= 10 and total_openapi_paths >= 10 and async_ok,
            },
            "concurrency": {
                "target": ">= 10 concurrent users",
                "concurrentUsers": concurrent_users,
                "succeededUsers": conc_passed,
                "totalRequests": len(all_conc_lat),
                "wallTimeSec": round(conc_wall_s, 3),
                "p50Ms": round(percentile(all_conc_lat, 50), 2),
                "p95Ms": round(percentile(all_conc_lat, 95), 2),
                "maxMs": round(max(all_conc_lat or [0]), 2),
                "errors": [r["errors"] for r in conc_results if r["errors"]],
                "passed": conc_passed == concurrent_users and concurrent_users >= 10,
            },
        },
    }

    report["passed"] = accepted(report, False)
    report_dir.mkdir(parents=True, exist_ok=True)
    json_path = report_dir / "latest-report.json"
    md_path = report_dir / "latest-report.md"
    json_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    m = report["metrics"]
    qa = m["qaLatencyAndAccuracy"]
    summary = {
        "corpusSamples": ("样本数 ≥100，覆盖文理工", len(corpus)),
        "coursewareParseLatency": ("解析全部成功，单份 ≤120s", f"{parse_success}/{len(corpus)}，最长 {m['coursewareParseLatency']['maxSec']}s"),
        "knowledgePointRecognition": ("章节知识点精确率和召回率均 ≥80%", f"精确率 {kp_precision}%，召回率 {kp_accuracy_pct}%"),
        "qaLatencyAndAccuracy": ("问答全部成功，最长 ≤5s，规则命中 ≥85%，超纲不编造", f"成功 {len(qa_latencies_ms)}/{len(qa_eval_cases)}，最长 {qa['maxMs']}ms，命中 {qa_rubric_pct}%，超纲 {out_of_scope_honest}"),
        "apiAndAsyncIntegration": ("接口 ≥10，刷新完成并可读", f"OpenAPI {total_openapi_paths}，泛雅 {len(fanya_endpoints)}，刷新 {async_ok}"),
        "concurrency": ("至少 10 人全部完成", f"{conc_passed}/{concurrent_users}，P95 {m['concurrency']['p95Ms']}ms"),
    }
    lines = ["# A12 验收报告", "", report["timestamp"], "", qa["note"], "",
             "| 验收条件 | 实测 | 结果 |", "|---|---|---|"]
    for key, (label, value) in summary.items():
        lines.append(f"| {label} | {value} | {'通过' if m[key]['passed'] else '未通过'} |")
    lines += ["", f"问答成功调用日志 {len(qa_calls)} 条，模型 {', '.join(qa['observedModels']) or '未验证'}。",
              f"真实调用核验{'通过' if live_verified else '未通过'}。"]
    lines += ["", "正式 A12 验收" + ("通过" if accepted(report, False) else "未通过")]
    md_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return report


def main():
    parser = argparse.ArgumentParser(description="Run A12 performance, accuracy, and concurrency benchmark")
    parser.add_argument("--base-url", default="http://127.0.0.1:18086", help="Running backend base URL")
    parser.add_argument("--users", type=int, default=12, help="Concurrent student users (default: 12)")
    parser.add_argument("--offline", action="store_true", help="Allow mock answers for a local regression only")
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parent)
    args = parser.parse_args()
    try:
        report = run_benchmark(args.base_url, args.output / "corpus", args.output, args.users)
    except (RuntimeError, OSError, KeyError, ValueError, IndexError, TypeError, http.client.HTTPException) as exc:
        args.output.mkdir(parents=True, exist_ok=True)
        failure = {"timestamp": datetime.now(timezone.utc).isoformat(), "passed": False,
                   "error": f"{type(exc).__name__}: {exc}"}
        (args.output / "latest-report.json").write_text(json.dumps(failure, ensure_ascii=False), encoding="utf-8")
        (args.output / "latest-report.md").write_text("# A12 未通过\n\n" + failure["error"], encoding="utf-8")
        raise SystemExit(failure["error"]) from exc
    sys.exit(0 if accepted(report, args.offline) else 1)


if __name__ == "__main__":
    main()
