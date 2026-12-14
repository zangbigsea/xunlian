# -*- coding: utf-8 -*-
"""
中文错别字与易错词映射词库全自动构建脚本 (Chinese Typo Dictionary Builder)
整合 8 大线上权威开源数据源与 6 大精选候选词表，经繁简统一、白名单防误报校验、权威优先级裁决合并后导出。
"""

import html
import csv
import io
import json
import os
import re
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from pathlib import Path

import requests
from opencc import OpenCC

# 如果本地访问外网需要代理，填写代理地址；直连则保持 None
PROXIES = None
# PROXIES = {"http": "http://127.0.0.1:7890", "https": "http://127.0.0.1:7890"}

HEADERS = {
    "User-Agent": "ChineseTypoDictBuilder/2.0 (local-audit-tool)"
}

# 现代汉语合法词白名单文件路径（若不存在则自动拉取国家语委《现代汉语常用词表》）
WHITELIST_PATH = "whitelist.txt"
AUDIT_PATH = "typo_dict_audit.json"
CANDIDATES_DIR = Path("candidates")

CN_WORD_RE = re.compile(r"^[\u4e00-\u9fff]{2,6}$")
cc = OpenCC("t2s")


def http_get(url: str, timeout: int = 25) -> str:
    resp = requests.get(url, headers=HEADERS, proxies=PROXIES, timeout=timeout)
    resp.raise_for_status()
    resp.encoding = resp.apparent_encoding or "utf-8"
    return resp.text.lstrip("\ufeff")


def normalize_pair(wrong: str, right: str):
    """繁简统一 + 严格过滤：只保留 2~6 字纯中文且转化后不同的映射"""
    w = cc.convert(wrong.strip())
    r = cc.convert(right.strip())
    if w == r:
        return None
    if not (CN_WORD_RE.match(w) and CN_WORD_RE.match(r)):
        return None
    return w, r


# ================= 候选词表加载 (candidates/) =================
def load_candidate_tsv(path: Path) -> dict:
    """加载本地精选候选 TSV 文件 (错词 \t 正词 \t ...)"""
    result = {}
    if not path.exists():
        return result
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("错词"):
                continue
            parts = line.split("\t")
            if len(parts) >= 2:
                pair = normalize_pair(parts[0], parts[1])
                if pair:
                    result[pair[0]] = pair[1]
    return result


# ================= 数据源 1: 维基百科 AWB =================
def fetch_wiki_awb() -> dict:
    """拉取中文维基百科 AutoWikiBrowser 自动修错规则库"""
    url = "https://zh.wikipedia.org/w/index.php?title=Wikipedia:AutoWikiBrowser/Typos&action=raw"
    text = http_get(url)
    result = {}

    for tag in re.findall(r"<Typo\b[^>]*>", text):
        find_m = re.search(r'find="([^"]+)"', tag)
        word_m = re.search(r'word="([^"]+)"', tag)
        if not (find_m and word_m):
            continue

        raw_find = html.unescape(find_m.group(1)).strip()
        raw_word = html.unescape(word_m.group(1)).strip()
        raw_find = re.sub(r"^\\b|\\b$", "", raw_find)

        m_group = re.fullmatch(r"\(\?:([\u4e00-\u9fff|]+)\)", raw_find)
        if m_group:
            candidates = m_group.group(1).split("|")
        elif re.fullmatch(r"[\u4e00-\u9fff|]+", raw_find):
            candidates = raw_find.split("|")
        else:
            continue

        for cand in candidates:
            pair = normalize_pair(cand, raw_word)
            if pair:
                result[pair[0]] = pair[1]

    print(f"[线上源: 维基百科 AWB] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 2: LanguageTool =================
def fetch_languagetool_zh() -> dict:
    """拉取 LanguageTool 中文静态纠错规则"""
    url = (
        "https://raw.githubusercontent.com/languagetool-org/languagetool/master/"
        "languagetool-language-modules/zh/src/main/resources/org/languagetool/rules/zh/grammar.xml"
    )
    xml_text = http_get(url)
    root = ET.fromstring(xml_text)
    result = {}

    for rule in root.iter("rule"):
        if rule.find("antipattern") is not None:
            continue
        pattern = rule.find("pattern")
        message = rule.find("message")
        if pattern is None or message is None:
            continue
        if pattern.find("marker") is not None:
            continue

        tokens = list(pattern)
        if not tokens or any(t.tag != "token" for t in tokens):
            continue

        unsafe = False
        parts = []
        for t in tokens:
            if (
                t.attrib.get("regexp") == "yes"
                or "postag" in t.attrib
                or "skip" in t.attrib
                or "min" in t.attrib
                or "max" in t.attrib
                or t.attrib.get("negate") == "yes"
                or len(list(t)) > 0
                or not (t.text and t.text.strip())
            ):
                unsafe = True
                break
            parts.append(t.text.strip())

        if unsafe:
            continue

        suggestions = [
            s.text.strip() for s in message.findall("suggestion") if s.text and s.text.strip()
        ]
        if len(suggestions) != 1:
            continue

        pair = normalize_pair("".join(parts), suggestions[0])
        if pair:
            result[pair[0]] = pair[1]

    print(f"[线上源: LanguageTool] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 3: 学习强国词形题库 =================
def parse_cixing_block(text_block: str, answer_hint: str = "") -> dict:
    """从单道学习强国“选择词语的正确词形”题目中提取 错词->正词"""
    options = dict(re.findall(r"([A-D])[.、．\s]+([\u4e00-\u9fff]{2,6})", text_block))
    right_word = None

    if len(options) >= 2:
        ans = answer_hint.strip()
        if not ans:
            m_ans = re.search(r"(?:答案|正确)[：:\s]*([A-D]|[\u4e00-\u9fff]{2,6})", text_block)
            if m_ans:
                ans = m_ans.group(1).strip()

        if ans in options:
            right_word = options[ans]
        else:
            m = re.search(r"[\u4e00-\u9fff]{2,6}", ans)
            if m and m.group(0) in options.values():
                right_word = m.group(0)
        words = list(options.values())
    else:
        m_pipe = re.search(r'题目\s*\"[^\"]*(?:正确词形|词形)[^\"]*?\|([^\"]+)\"', text_block)
        if m_pipe:
            words = [w.strip() for w in m_pipe.group(1).split("|") if w.strip()]
        else:
            words = []

        m_ans = re.search(r'(?:正确答案|答案)[：:\"\'\s]*([\u4e00-\u9fff]{2,6})', answer_hint or text_block)
        if m_ans and m_ans.group(1) in words:
            right_word = m_ans.group(1)

    if not right_word or len(words) < 2:
        return {}

    pairs = {}
    for word in words:
        pair = normalize_pair(word, right_word)
        if pair:
            pairs[pair[0]] = pair[1]
    return pairs


def fetch_xxqg_cixing() -> dict:
    """拉取学习强国词形题库（JSON + Markdown）"""
    result = {}

    url_json = "https://raw.githubusercontent.com/Ren3030/xxqg-auto/main/tiku_json.txt"
    try:
        raw = http_get(url_json)
        data = json.loads(raw)
        if isinstance(data, dict):
            for q, ans in data.items():
                if "正确词形" in str(q) or "词形" in str(q):
                    ans_hint = ans[1] if isinstance(ans, list) and len(ans) > 1 else str(ans)
                    block = f"{q} {ans}"
                    result.update(parse_cixing_block(block, ans_hint))
    except Exception as e:
        print(f"[学习强国 JSON] 跳过（{e}）")

    url_md = "https://raw.githubusercontent.com/JiangZY5959/XXQG-TiaoZhanDaTi-TiKu/master/README.md"
    try:
        md_text = http_get(url_md)
        blocks = re.split(r"\n(?=\s*(?:序号|\d+[.、]|\*|-))", md_text)
        for blk in blocks:
            if "正确词形" in blk or "词形" in blk:
                result.update(parse_cixing_block(blk))
    except Exception as e:
        print(f"[学习强国 MD] 跳过（{e}）")

    print(f"[线上源: 学习强国词形题] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 4: Word-Checker 中文词库 =================
def fetch_houbb_word_checker() -> dict:
    """拉取 houbb/word-checker 经典中文拼写纠错库"""
    url = "https://raw.githubusercontent.com/houbb/word-checker/master/src/main/resources/data/word_checker_zh.txt"
    text = http_get(url)
    result = {}
    for line in text.splitlines():
        parts = line.strip().split()
        if len(parts) == 2:
            pair = normalize_pair(parts[0], parts[1])
            if pair:
                result[pair[0]] = pair[1]
    print(f"[线上源: Word-Checker 词库] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 5: PyCorrector 官方混淆库 =================
def fetch_pycorrector_confusion() -> dict:
    """拉取 shibing624/pycorrector 自定义混淆集基准词典"""
    url = "https://raw.githubusercontent.com/shibing624/pycorrector/master/tests/custom_confusion.txt"
    text = http_get(url)
    result = {}
    for line in text.splitlines():
        if line.startswith("#") or not line.strip():
            continue
        parts = line.strip().split("\t")
        if len(parts) >= 2:
            pair = normalize_pair(parts[0], parts[1])
            if pair:
                result[pair[0]] = pair[1]
    print(f"[线上源: PyCorrector 混淆库] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 6: MinixFa 公文办公高频错词 =================
def fetch_minixfa_office() -> dict:
    """拉取 MinixFa/typo-checker 公文及办公高频错别字表"""
    url = "https://raw.githubusercontent.com/MinixFa/typo-checker/main/config/custom_words.json"
    text = http_get(url)
    data = json.loads(text)
    result = {}
    for item in data.get("replacements", []):
        w = item.get("wrong", "")
        r = item.get("correct", "")
        pair = normalize_pair(w, r)
        if pair:
            result[pair[0]] = pair[1]
    print(f"[线上源: 办公公文高频错词] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 7: 国家第一批异形词规范词表 =================
def fetch_gongwen_yixingci() -> dict:
    """拉取教育部/国家语委《第一批异形词整理表》（机检 strict 级规范词）"""
    url = "https://raw.githubusercontent.com/imhuhe/gongwen-kit/master/data/yixingci.tsv"
    text = http_get(url)
    result = {}
    rows = csv.DictReader(io.StringIO(text), delimiter="\t")
    fields = set(rows.fieldnames or [])
    level = next((f for f in ("level", "mode", "tier", "strictness", "等级") if f in fields), None)
    norm = next((f for f in ("norm", "preferred", "recommended", "规范词", "推荐词") if f in fields), None)
    variants = next((f for f in ("variants", "variant", "wrongs", "异形词", "非推荐词") if f in fields), None)
    if not all((level, norm, variants)):
        raise ValueError("异形词源字段不兼容，不能证明 strict 等级，拒绝自动导入")
    for row in rows:
        if row[level].strip().lower() != "strict":
            continue
        for wrong in row[variants].split("|"):
            pair = normalize_pair(wrong, row[norm])
            if pair:
                result[pair[0]] = pair[1]
    print(f"[线上源: 异形词整理表规范词] 提取有效词条: {len(result)}")
    return result


# ================= 数据源 8: SIGHAN Bake-off 评测集 =================
def fetch_sighan_bakeoff(whitelist: set) -> dict:
    """从 SIGHAN 2013/2014/2015 官方多轮评测集中提取高频真实拼写错词 (频次 >= 2)"""
    urls = [
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2013.train.json",
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2013.dev.json",
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2014.train.json",
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2014.dev.json",
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2015.train.json",
        "https://raw.githubusercontent.com/yongzhuo/macro-correct/master/macro_correct/corpus/text_correction/sighan/sighan2015.dev.json",
    ]
    pair_counts = Counter()
    for u in urls:
        try:
            data = json.loads(http_get(u))
            for item in data:
                orig = item.get("original_text", "")
                corr = item.get("correct_text", "")
                wrong_ids = set(item.get("wrong_ids", []))
                if not wrong_ids or len(orig) != len(corr):
                    continue
                for i in range(len(corr)):
                    for length in (2, 3, 4):
                        if i + length <= len(corr):
                            candidate_right = corr[i : i + length]
                            if candidate_right in whitelist:
                                word_indices = set(range(i, i + length))
                                if word_indices & wrong_ids:
                                    candidate_wrong = orig[i : i + length]
                                    pair = normalize_pair(candidate_wrong, candidate_right)
                                    if pair and pair[0] not in whitelist:
                                        pair_counts[pair] += 1
        except Exception as e:
            print(f"[SIGHAN] 拉取跳过: {e}")

    result = {p[0]: p[1] for p, count in pair_counts.items() if count >= 2}
    print(f"[线上源: SIGHAN 高频错词] 提取有效词条 (频次>=2): {len(result)}")
    return result


# ================= 白名单管理（防误报） =================
def load_or_fetch_whitelist(path: str) -> set:
    """加载或自动拉取《现代汉语常用词表》（第2版，国家语委标准 56,000+ 词）"""
    p = Path(path)
    if not p.exists():
        print("[白名单] 本地未发现 whitelist.txt，正在从国家语委《现代汉语常用词表》自动拉取构建...")
        url = "https://raw.githubusercontent.com/zispace/hanzi-words-cycb/main/%E7%8E%B0%E4%BB%A3%E6%B1%89%E8%AF%AD%E5%B8%B8%E7%94%A8%E8%AF%8D%E8%A1%A8%EF%BC%88%E7%AC%AC2%E7%89%88%EF%BC%89.tsv"
        try:
            tsv_text = http_get(url)
            words = []
            for line in tsv_text.splitlines()[1:]:
                parts = line.split("\t")
                if len(parts) > 1:
                    w = parts[1].strip()
                    if len(w) >= 2:
                        words.append(w)
            words = sorted(set(words))
            with open(p, "w", encoding="utf-8") as f:
                f.write("\n".join(words) + "\n")
            print(f"[白名单] 成功写入本地白名单: {len(words)} 词")
            return set(words)
        except Exception as e:
            raise RuntimeError("白名单缺失，禁止跳过质量检查发布词库") from e

    with open(p, "r", encoding="utf-8") as f:
        words = {line.strip().split()[0] for line in f if line.strip()}
    print(f"[白名单] 已加载本地合法词白名单: {len(words)} 词")
    return words


def main():
    print("====== 1. 初始化标准白名单 ======")
    whitelist = load_or_fetch_whitelist(WHITELIST_PATH)

    print("\n====== 2. 开始多源拉取错别字词库 ======")
    sources = defaultdict(dict)

    # 尝试从本地历史审计文件还原（保证离线环境构建时数据完整性）
    audit_file = Path(AUDIT_PATH)
    if audit_file.exists():
        try:
            with open(audit_file, "r", encoding="utf-8") as f:
                audit_records = json.load(f)
            for item in audit_records:
                w, r = item["wrong"], item["right"]
                for s in item.get("sources", []):
                    sources[s][w] = r
            print(f"[本地缓存] 已从 {AUDIT_PATH} 载入既有词源基准数据")
        except Exception as e:
            print(f"[本地缓存] 载入审计历史失败（{e}），将仅从线上及候选集构建")

    # 线上数据源拉取
    fetchers = [
        ("sighan", lambda: fetch_sighan_bakeoff(whitelist)),
        ("pycorrector", fetch_pycorrector_confusion),
        ("houbb", fetch_houbb_word_checker),
        ("wiki_awb", fetch_wiki_awb),
        ("languagetool", fetch_languagetool_zh),
        ("minixfa", fetch_minixfa_office),
        ("yixingci", fetch_gongwen_yixingci),
        ("xxqg", fetch_xxqg_cixing),
    ]

    for name, fn in fetchers:
        try:
            pulled = fn()
            if pulled:
                sources[name].update(pulled)
        except Exception as e:
            print(f"[{name}] 线上拉取失败或离线跳过（{e}），使用已有缓存数据: {len(sources[name])} 条")

    # 本地精选候选词表加载 (candidates/)
    cand_files = [
        ("yaowenjiaozi", CANDIDATES_DIR / "01_yaowenjiaozi.tsv", "《咬文嚼字》年度十大语文差错"),
        ("xinhuashe", CANDIDATES_DIR / "02_xinhuashe_gongwen.tsv", "新华社公文报道与第一批禁用词"),
        ("gaokao_chengyu", CANDIDATES_DIR / "03_gaokao_chengyu.tsv", "高考语文高频易错成语"),
        ("yixingci", CANDIDATES_DIR / "04_yixingci_extended.tsv", "国家第一批异形词整理表扩展组"),
        ("rime_ice", CANDIDATES_DIR / "05_rime_ice.tsv", "雾凇拼音社区高频校对错词"),
        ("csc_benchmark", CANDIDATES_DIR / "06_csc_benchmarks.tsv", "NLP中文拼写纠错学术基准"),
    ]

    print("\n====== 3. 加载本地精选候选词库 ======")
    for src_name, path, desc in cand_files:
        items = load_candidate_tsv(path)
        sources[src_name].update(items)
        print(f"[候选源: {desc} ({src_name})] 有效条目: {len(items)}")

    print("\n====== 4. 权威优先级合并与防误报过滤 ======")
    # 优先级次序（后处理覆盖前处理）：
    # sighan < pycorrector < houbb < csc_benchmark < rime_ice < wiki_awb < languagetool < minixfa < gaokao_chengyu < yixingci < xinhuashe < yaowenjiaozi < xxqg
    priority_order = [
        "sighan",
        "pycorrector",
        "houbb",
        "csc_benchmark",
        "rime_ice",
        "wiki_awb",
        "languagetool",
        "minixfa",
        "gaokao_chengyu",
        "yixingci",
        "xinhuashe",
        "yaowenjiaozi",
        "xxqg",
    ]

    # 特许白名单异形词/淘汰词（国家权威机构认定淘汰但偶见于旧语料词表）
    ALLOWED_WHITELIST_WRONGS = {"故步自封", "克尽职守", "财礼"}

    merged = {}
    meta = defaultdict(list)
    filtered_out_count = 0

    for src_name in priority_order:
        for wrong, right in sources[src_name].items():
            # 防误报过滤：错词若本身即为现代汉语常用合法词且非权威特许淘汰词，予以剔除
            if (
                wrong in whitelist
                and wrong not in ALLOWED_WHITELIST_WRONGS
            ):
                filtered_out_count += 1
                continue
            merged[wrong] = right
            if src_name not in meta[wrong]:
                meta[wrong].append(src_name)

    # 词源只用于追溯；新样本必须经过明确准入，不能因出现频次或来源名称自动发布。
    from admission import admit
    merged, deferred = admit(merged, meta, Path("approved-typos.json"))
    Path("deferred-typos.json").write_text(
        json.dumps(deferred, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"白名单剔除歧义/合法词误报: {filtered_out_count} 次")
    print(f"最终去重合并有效映射数: {len(merged)} 条")

    print("\n====== 5. 导出词库文件 ======")
    # 导出 1: 标准 JSON
    with open("typo_dict.json", "w", encoding="utf-8") as f:
        json.dump(merged, f, ensure_ascii=False, indent=2)

    # 导出 2: Tab 分隔 TXT
    with open("typo_dict.txt", "w", encoding="utf-8") as f:
        for wrong, right in sorted(merged.items()):
            f.write(f"{wrong}\t{right}\n")

    # 导出 3: 带来源标注的审计 JSON
    audit_data = [
        {"wrong": w, "right": r, "sources": sorted(set(meta[w]))}
        for w, r in sorted(merged.items())
    ]
    with open("typo_dict_audit.json", "w", encoding="utf-8") as f:
        json.dump(audit_data, f, ensure_ascii=False, indent=2)

    print(f"导出成功: typo_dict.json ({len(merged)} 条)")
    print(f"导出成功: typo_dict.txt ({len(merged)} 行)")
    print(f"导出成功: typo_dict_audit.json ({len(audit_data)} 条审计)")
    print("====== 清洗构建全部完成 ======\n")


if __name__ == "__main__":
    main()
