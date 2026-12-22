"""Score the repository's course fixtures with the project reranker."""
import argparse
import json
import math
import statistics
import subprocess
import time
from pathlib import Path

CORPUS = (Path(__file__).resolve().parents[1] / "rag-mvp-elasticsearch"
          / "server/src/main/resources/corpus")
CASES = {
    "course-lab:0": [
        "2026 秋季迟交实验报告最多几分？", "新版实验报告还能补交多久？",
        "课程平台故障导致交不了报告，怎样保留证据？", "软件工程实验补交通道在哪？",
    ],
    "course-lab:1": [
        "软件工程实验报告 PDF 怎么命名？", "实验提交备注里还需要写什么？",
        "实验的 PDF 和自测结果要分开交吗？", "Git 已经提交成功后还要上传实验报告吗？",
    ],
    "course-lab:2": [
        "实验成绩有争议，几天内可以复核？", "助教多久会确认受理实验复核？",
        "实验报告复核表需要什么证据？", "正在复核的实验怎么补材料？",
    ],
    "gpu-lab:0": [
        "计算中心 GPU 机时最长能预约几个小时？", "预约 GPU 是否要提交容器镜像标签？",
        "GPU 实验机提前多久预约？", "可以同时有两个排队中的 GPU 预约吗？",
    ],
    "gpu-lab:1": [
        "GPU 容器销毁后结果目录保留几天？", "GPU 实验结果要保存在哪个挂载路径？",
        "怎么释放实验机结果占用的存储配额？", "销毁实验容器会删除结果吗？",
    ],
    "lab-safety:0": [
        "软件实验室周内几点关门？", "进入软件实验室要刷什么？",
        "普通实验工位需要登记吗？", "要使用外接显示器的实验工位怎么办？",
    ],
    "lab-safety:1": [
        "实验室账号无法登录在哪里报修？", "实验室账号故障单需附哪些材料？",
        "实验室账号密码到哪里重置？", "忘记实验室账号密码可以自己处理吗？",
    ],
    "library:0": [
        "图书馆研讨室开始后多久内要签到？", "研讨室申请至少登记几名成员？",
        "图书馆的研讨室提前多少天开放预约？", "图书馆研讨室单次能用多久？",
    ],
    "library:1": [
        "图书馆研讨室取消要提前多久？", "研讨室候补确认窗口多长？",
        "研讨室被取消后谁会收到通知？", "候补成功后还要准时签到吗？",
    ],
    "library:2": [
        "自习座位临时离开可以保留多久？", "自习座位怎么签到？",
        "预约个人自习座位是否要登记同伴？", "回到图书馆自习座位后需要重新签到吗？",
    ],
    "project-rubric:0": [
        "小组项目答辩的教师提问有几分钟？", "小组项目答辩总共多久？",
        "线上课程答辩要提前提交什么？", "项目答辩的系统演示和设计说明时长？",
    ],
    "project-rubric:1": [
        "课程项目测试与交付证据占评分多少？", "功能工程实现占项目总成绩的多少？",
        "项目测试证据需要记录哪些复现信息？", "项目答辩交流在评分里占比多少？",
    ],
    None: [
        "显卡的 CUDA 核心如何调度？", "忘记银行卡密码怎样重置？",
        "普通图书借阅期限多少天？", "学校周末校车发车时间是什么？",
        "2027 年夏季课程什么时候报名？", "研讨室能借用投影仪吗？",
        "实验机支持哪种 NVIDIA 显卡？", "答辩复核是否收取费用？",
        "打印课程报告需要付多少打印费？", "图书馆有几层？",
        "实验室能报名做志愿者吗？", "Git 托管服务套件的许可证？",
        "怎样重新获得学生证？", "实验成绩使用了贝叶斯分布吗？",
        "项目中怎么挑选关系型数据库？", "校园卡怎样充值？",
    ],
}


def documents():
    records = []
    for path in sorted(CORPUS.glob("*.md")):
        title, *sections = path.read_text().split("\n## ")
        records.extend((f"{path.stem}:{index}", title.strip() + "\n" + section.strip())
                       for index, section in enumerate(sections))
    return records


def call(config, model, query, evidence):
    message = {"model": model, "input": {"query": query, "documents": evidence},
               "parameters": {"top_n": len(evidence), "return_documents": False}}
    start = time.monotonic()
    response = subprocess.run(
        ["curl", "--config", str(config), "--silent", "--fail", "--max-time", "30",
         "--header", "Content-Type: application/json", "--data-binary", "@-"],
        input=json.dumps(message), text=True, capture_output=True, check=False,
    )
    if response.returncode:
        raise RuntimeError(f"rerank transport failed (curl status {response.returncode})")
    payload = json.loads(response.stdout)
    if "output" not in payload:
        raise RuntimeError("rerank response has no output")
    scores = {str(item["index"]): item["relevance_score"] for item in payload["output"]["results"]}
    if set(scores) != set(map(str, range(len(evidence)))) or any(
        not math.isfinite(score) or not 0 <= score <= 1 for score in scores.values()
    ):
        raise RuntimeError("rerank response has incomplete or invalid scores")
    return {
        "elapsedMs": round((time.monotonic() - start) * 1000),
        "scores": scores,
        "tokens": payload.get("usage", {}).get("total_tokens"),
    }


def summary(rows, threshold):
    positive = [row for row in rows if row["expected"] is not None]
    negative = [row for row in rows if row["expected"] is None]
    admitted = []
    for row in positive:
        ranked = sorted(row["scores"], key=row["scores"].get, reverse=True)
        admitted.append(str(row["expected"]) in [index for index in ranked[:4]
                                                  if row["scores"][index] >= threshold])
    return sum(admitted), sum(max(row["scores"].values()) >= threshold for row in negative)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--curl-config", type=Path)
    parser.add_argument("--model", default="qwen3.7-text-rerank")
    parser.add_argument("--trace", type=Path, required=True)
    args = parser.parse_args()
    if args.curl_config:
        records = documents()
        indices = {name: index for index, (name, _) in enumerate(records)}
        evidence = [text for _, text in records]
        call(args.curl_config, args.model, "图书馆研讨室在哪里预约？", evidence)
        rows = []
        failures = 0
        for key, queries in CASES.items():
            for index, query in enumerate(queries):
                try:
                    row = call(args.curl_config, args.model, query, evidence)
                except (RuntimeError, json.JSONDecodeError):
                    failures += 1
                    continue
                rows.append(dict(row, expected=indices.get(key), holdout=index % 2 == 1))
        report = {"model": args.model, "warmup": 1, "failures": failures, "rows": rows}
        args.trace.write_text(json.dumps(report, indent=2) + "\n")
    else:
        report = json.loads(args.trace.read_text())
        rows = report["rows"]
    print(f'model={report["model"]} warmup={report["warmup"]} failures={report["failures"]}')
    if any(sum(row["holdout"] == holdout for row in rows) < 30 for holdout in (True, False)):
        raise SystemExit("Each partition needs at least 30 valid measurements.")
    times = [row["elapsedMs"] for row in rows]
    print(f"n={len(rows)} client p50={statistics.median(times)}ms "
          f"p95={statistics.quantiles(times, n=100, method='inclusive')[94]:.0f}ms")
    for holdout in (False, True):
        group = [row for row in rows if row["holdout"] == holdout]
        positive = sum(row["expected"] is not None for row in group)
        print(f"holdout={holdout} positive={positive} no_answer={len(group) - positive}")
    print("threshold calibration_recall calibration_false_admits holdout_recall holdout_false_admits")
    for threshold in (0.0, 0.10, 0.20, 0.30, 0.40, 0.45, 0.50, 0.55, 0.60, 0.70, 0.80, 0.90):
        calibration = summary([row for row in rows if not row["holdout"]], threshold)
        holdout = summary([row for row in rows if row["holdout"]], threshold)
        print(f"{threshold:.2f}", *calibration, *holdout)


if __name__ == "__main__":
    main()
