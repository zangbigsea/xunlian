> 词库维护：运行时内置默认词库以 `src/main/resources/default-detect-words.csv` 为唯一来源。旧版种子基线和旧语境候选 JSON 已移除；本目录保留来源候选与审阅材料，不能直接作为全局禁词。已有用户自定义词库不会因默认库版本变化而被覆盖。
>
> 构建必须经过 `approved-typos.json` 的词对准入；新词对进入 `deferred-typos.json`，不得因来源名称或样本频次直接发布。白名单缺失时构建失败，异形词源须提供明确 strict 字段。测试：`python dict/test_admission.py`。准入清单仍须持续以正反语境复审，不应解释为已达成 99% 精确率。

# 中文错别字与易错词映射词库 (Chinese Typo Dictionary)

本项目提供了一套面向生产环境的高质量、高准确率中文错别字（错词 $\rightarrow$ 正词）映射词库。本词库通过全自动脚本从 **13 大权威标准、国家语委规范、新闻公文语料、主流开源校对引擎与学术评测集** 中抓取并解析，经过 **繁简统一（t2s）**、**纯中文规范（2~6字）**、**国家标准常用词白名单防误报过滤** 以及 **权威优先级仲裁合并** 构建而成。

当前词库净收录有效映射：**3,847 条**（原始候选数据，不保证无歧义或零误报）。

---

## 目录

- [一、生成文件说明](#一生成文件说明)
- [二、数据源权威来源与抓取说明](#二数据源权威来源与抓取说明)
  - [【第一梯队】国家标准与公文出版规范](#第一梯队国家标准与公文出版规范)
    - [1. 学习强国词形题库 (`xxqg`)](#1-学习强国词形题库-xxqg)
    - [2. 《咬文嚼字》年度十大语文差错 (`yaowenjiaozi`)](#2-咬文嚼字年度十大语文差错-yaowenjiaozi)
    - [3. 新华社新闻报道禁用词与公文规范 (`xinhuashe`)](#3-新华社新闻报道禁用词与公文规范-xinhuashe)
    - [4. 国家《第一批异形词整理表》机检规范词及扩展组 (`yixingci`)](#4-国家第一批异形词整理表机检规范词及扩展组-yixingci)
    - [5. 全国历年高考语文高频易错字词/成语 (`gaokao_chengyu`)](#5-全国历年高考语文高频易错字词成语-gaokao_chengyu)
    - [6. 办公公文高频易错词库 (`minixfa`)](#6-办公公文高频易错词库-minixfa)
  - [【第二梯队】成熟校对引擎与社区高质量词典](#第二梯队成熟校对引擎与社区高质量词典)
    - [7. LanguageTool 中文静态规则库 (`languagetool`)](#7-languagetool-中文静态规则库-languagetool)
    - [8. 中文维基百科 AWB 自动修错规则库 (`wiki_awb`)](#8-中文维基百科-awb-自动修错规则库-wiki_awb)
    - [9. 雾凇拼音社区高频字词校对词库 (`rime_ice`)](#9-雾凇拼音社区高频字词校对词库-rime_ice)
    - [10. NLP 中文拼写纠错学术基准测试集 (`csc_benchmark`)](#10-nlp-中文拼写纠错学术基准测试集-csc_benchmark)
    - [11. Word-Checker 经典中文纠错词库 (`houbb`)](#11-word-checker-经典中文纠错词库-houbb)
    - [12. PyCorrector 官方基准混淆集 (`pycorrector`)](#12-pycorrector-官方基准混淆集-pycorrector)
    - [13. SIGHAN Bake-off 国际中文纠错评测高频集 (`sighan`)](#13-sighan-bake-off-国际中文纠错评测高频集-sighan)
  - [【防误报基石】国家标准词汇白名单](#防误报基石国家标准词汇白名单)
    - [14. 国家语委《现代汉语常用词表》（第2版）(`whitelist`)](#14-国家语委现代汉语常用词表第2版-whitelist)
- [三、词库清洗与构建流水线](#三词库清洗与构建流水线)
- [四、候选词库独立审查与细分列表 (`candidates/`)](#四候选词库独立审查与细分列表-candidates)
- [五、使用与集成建议](#五使用与集成建议)
  - [1. Python 快速使用](#1-python-快速使用)
  - [2. 高性能场景（AC自动机 / Java / Go / Rust）](#2-高性能场景ac自动机--java--go--rust)
- [六、更新与重新构建](#六更新与重新构建)

---

## 一、生成文件说明

工作目录下包含以下构建产物与脚本：

| 文件名 | 格式 | 规模 | 说明与用途 |
| :--- | :--- | :--- | :--- |
| **`typo_dict.json`** | JSON 键值对 | 3,847 条 (~114 KB) | 标准字典格式 `{"错词": "正词"}`，可直接导入 Python/Node.js 等业务系统内存字典中。 |
| **`typo_dict.txt`** | Tab 分隔纯文本 | 3,847 行 (~83 KB) | 每行格式为 `错词\t正词`，已按字典序排列，便于 Aho-Corasick（AC自动机）、Trie 树或分词工具直接按行读取加载。 |
| **`typo_dict_audit.json`** | JSON 列表 | 3,847 条 (~450 KB) | 带来源追踪的审计数据，格式如 `{"wrong": "神祗", "right": "神祇", "sources": ["houbb", "wiki_awb", "xxqg", "yaowenjiaozi"]}`，方便人工核验词条置信度。 |
| **`whitelist.txt`** | 单行词表纯文本 | 53,568 词 | 基于国家语委《现代汉语常用词表》（第2版）生成的合法词白名单，用于在构建阶段防误报。用户可自行在其中追加业务专有名词。 |
| **`candidates/`** | 目录 (TSV+MD) | 7 个文件 | 存放按权威专题细分的候选词表及全量合并表，方便专业人员单独人工核对与词条扩展。 |
| **`build_typo_dict.py`** | Python 3 源码 | 约 500 行 | 包含全自动网络拉取、本地候选词库融合、白名单校验、优先级仲裁与多格式输出构建脚本。 |

---

## 二、数据源权威来源与抓取说明

为确保词库兼备**广泛的覆盖面**与**可追溯的候选来源**，数据源涵盖了国家语言文字法规、新闻出版标准、顶尖语文期刊、国际开源校对引擎、主流 NLP 纠错工具库以及国际学术比赛真题集：

### 【第一梯队】国家标准与公文出版规范

#### 1. 学习强国词形题库 (`xxqg`)
* **背景与权威度**：源自中共中央宣传部主管的“学习强国”学习平台官方挑战答题与每日答题中的“选择词语的正确词形”专项题库。该题库由官方语言文字专家审定，严格符合国家公文与新闻出版语言文字规范。
* **数据来源**：
  * [Ren3030/xxqg-auto (tiku_json.txt)](https://raw.githubusercontent.com/Ren3030/xxqg-auto/main/tiku_json.txt)
  * [JiangZY5959/XXQG-TiaoZhanDaTi-TiKu (README.md)](https://raw.githubusercontent.com/JiangZY5959/XXQG-TiaoZhanDaTi-TiKu/master/README.md)
* **解析逻辑**：提取题干中含“正确词形”或“词形题”的题目，自动解析 A/B/C/D 选项及管道符 `|` 分隔候选项，匹配官方标注的正确答案，将题目中干扰选项映射至正确答案。
* **提取有效数**：**186 条**（最高覆盖优先级）。

#### 2. 《咬文嚼字》年度十大语文差错 (`yaowenjiaozi`)
* **背景与权威度**：语言文字界顶级权威刊物《咬文嚼字》自 2006 年起每年发布的年度“十大语文差错”，聚焦当代社会、主流媒体和大众出版物中高频出现的典型性、顽固性错别字。
* **数据来源**：
  * 《咬文嚼字》编辑部官方发布年度差错报告（2006~2024 年精选）
  * 本地持久化路径：`candidates/01_yaowenjiaozi.tsv`
* **收录典型词**：`神祗` $\rightarrow$ `神祇`、`修茸` $\rightarrow$ `修葺`、`水蒸汽` $\rightarrow$ `水蒸气`、`泄秘` $\rightarrow$ `泄密`、`爆发户` $\rightarrow$ `暴发户`、`度过难关` $\rightarrow$ `渡过难关`、`截止目前` $\rightarrow$ `截至目前`。
* **提取有效数**：**155 条**（高置信度公文级修正）。

#### 3. 新华社新闻报道禁用词与公文规范 (`xinhuashe`)
* **背景与权威度**：新华社《新闻阅评》与《新华社新闻信息报道中的禁用词和慎用词》（第一批至第四批），为我国各级党政机关公文写作与主流新闻媒体审校的基准规范。
* **数据来源**：
  * 新华社官方公开发布新闻报道禁用词及规范表
  * 本地持久化路径：`candidates/02_xinhuashe_gongwen.tsv`
* **收录典型词**：`首当其冲`（误用为冲锋在前）、`影晌` $\rightarrow$ `影响`、`按装` $\rightarrow$ `安装`、`做客` / `作客`、`权利` / `权力`、`起用` / `启用`、`必须` / `必需` 等。
* **提取有效数**：**40 条**。

#### 4. 国家《第一批异形词整理表》机检规范词及扩展组 (`yixingci`)
* **背景与权威度**：中华人民共和国教育部、国家语言文字工作委员会于 2001 年 12 月发布、2002 年 3 月试行的国家通用语言文字规范（标准号：**GF 1001-2001**）。全表收录 338 组异形词及 44 组附录词，明确规定了现代汉语的推荐使用词形。
* **数据来源**：
  * [imhuhe/gongwen-kit (data/yixingci.tsv)](https://raw.githubusercontent.com/imhuhe/gongwen-kit/master/data/yixingci.tsv)
  * 本地持久化路径：`candidates/04_yixingci_extended.tsv`（整理表全量规范扩充）
* **解析逻辑**：严格只采用标定为 `strict` 档位（淘汰词形在自然语句中不存在语义切分歧义、可供程序机检直接无误伤替换）的推荐条目，将淘汰词形映射为推荐规范词形（如 `出谋画策` $\rightarrow$ `出谋划策`、`笔划` $\rightarrow$ `笔画`、`神彩` $\rightarrow$ `神采`、`故步自封` $\rightarrow$ `固步自封`、`克尽职守` $\rightarrow$ `恪尽职守`、`财礼` $\rightarrow$ `彩礼`）。
* **提取有效数**：**201 条**（含基础 123 条与扩展 78 条）。

#### 5. 全国历年高考语文高频易错字词/成语 (`gaokao_chengyu`)
* **背景与权威度**：全国卷及各省市高考语文真题第一大题“语言文字运用”（字音、字形、成语辨析）历年沉淀的经典母题库，历经数万线上一线特级教师论证与命题组严格推敲。
* **数据来源**：
  * 历年高考语文真题及易错成语专训题库
  * 本地持久化路径：`candidates/03_gaokao_chengyu.tsv`
* **收录典型词**：`按步就班` $\rightarrow$ `按部就班`、`迫不急待` $\rightarrow$ `迫不及待`、`穿流不息` $\rightarrow$ `川流不息`、`言简意骇` $\rightarrow$ `言简意赅`、`走头无路` $\rightarrow$ `走投无路`、`一愁莫展` $\rightarrow$ `一筹莫展`、`再接再励` $\rightarrow$ `再接再厉`。
* **提取有效数**：**157 条**。

#### 6. 办公公文高频易错词库 (`minixfa`)
* **背景与权威度**：来自面向党政机关、企业企划和公文排版的离线文本审校工具 `typo-checker`。
* **数据来源**：
  * [MinixFa/typo-checker (config/custom_words.json)](https://raw.githubusercontent.com/MinixFa/typo-checker/main/config/custom_words.json)
* **解析逻辑**：提取政务与现代互联网高频易错词，如 `登陆` $\rightarrow$ `登录`、`帐号` $\rightarrow$ `账号`、`帐户` $\rightarrow$ `账户`、`布署` $\rightarrow$ `部署`、`按装` $\rightarrow$ `安装`、`泊来品` $\rightarrow$ `舶来品`、`天崖` $\rightarrow$ `天涯` 等。
* **提取有效数**：**70 条**。

---

### 【第二梯队】成熟校对引擎与社区高质量词典

#### 7. LanguageTool 中文静态规则库 (`languagetool`)
* **背景与权威度**：全球知名的开源语法与拼写检查引擎 LanguageTool 的官方中文规则模块。
* **数据来源**：
  * [LanguageTool GitHub (grammar.xml)](https://raw.githubusercontent.com/languagetool-org/languagetool/master/languagetool-language-modules/zh/src/main/resources/org/languagetool/rules/zh/grammar.xml)
* **解析逻辑**：对 XML 规则树进行安全性分析，仅抽取不含正则匹配、不依赖分词上下文标记、无例外排除子标签（`antipattern`）且建议词唯一的纯静态确定性纠错规则（如 `世外桃园` $\rightarrow$ `世外桃源`）。
* **提取有效数**：**920 条**。

#### 8. 中文维基百科 AWB 自动修错规则库 (`wiki_awb`)
* **背景与权威度**：维基百科管理员与机器人自动校对工具 AutoWikiBrowser（AWB）维护的中文拼写错误正则修复列表。该规则库在维基百科全站数百万条目上长期运行，具备高度的社区共识与实证检验。
* **数据来源**：
  * [中文维基百科 Wikipedia:AutoWikiBrowser/Typos (action=raw)](https://zh.wikipedia.org/w/index.php?title=Wikipedia:AutoWikiBrowser/Typos&action=raw)
* **解析逻辑**：提取所有 `<Typo find="..." word="..." />` 标签，过滤掉复杂的正则表达式与断言，提取确定性的纯静态字词对，并剥离词边界符。
* **提取有效数**：**138 条**。

#### 9. 雾凇拼音社区高频字词校对词库 (`rime_ice`)
* **背景与权威度**：GitHub 拥有 11k+ star 的现代高质量开源输入法方案“雾凇拼音”（Rime-Ice）核心字词校对与错词过滤集，凝聚数十万真实中文输入法用户的纠错反馈。
* **数据来源**：
  * [iDvel/rime-ice (corrections.yaml / typo.dict.yaml)](https://github.com/iDvel/rime-ice)
  * 本地持久化路径：`candidates/05_rime_ice.tsv`
* **收录典型词**：`空穴来风`（误写）、`嘎然而止` $\rightarrow$ `戛然而止`、`麻木不忍` $\rightarrow$ `麻木不仁`、`大快朵颐`（错字）、`针贬` $\rightarrow$ `针砭` 等。
* **提取有效数**：**182 条**。

#### 10. NLP 中文拼写纠错学术基准测试集 (`csc_benchmark`)
* **背景与权威度**：涵盖 NLP 评测基准 Lemon、Wang271、ECSpell 等学术界权威 CSC 评测集，针对音似形似、多字漏字和同音字混淆构建的基准映射。
* **数据来源**：
  * 现代中文纠错学术评测基准集
  * 本地持久化路径：`candidates/06_csc_benchmarks.tsv`
* **收录典型词**：`真知卓见` $\rightarrow$ `真知灼见`、`浮想联翩`（形似）、`不省人事`（音似）等。
* **提取有效数**：**15 条**。

#### 11. Word-Checker 经典中文纠错词库 (`houbb`)
* **背景与权威度**：GitHub 经典中文文本纠错与拼写检查库 `houbb/word-checker`，专注收录成语、熟语、形似音似的高频错写对照表。
* **数据来源**：
  * [houbb/word-checker (word_checker_zh.txt)](https://raw.githubusercontent.com/houbb/word-checker/master/src/main/resources/data/word_checker_zh.txt)
* **解析逻辑**：逐行提取 `错词 正词` 映射，经过繁简转换与长度校验后纳入候选池。
* **提取有效数**：**1,384 条**。

#### 12. PyCorrector 官方基准混淆集 (`pycorrector`)
* **背景与权威度**：国内关注度最高的开源中文文本纠错工具包（star 6.8k+）官方维护的测试与基准自定义混淆集，涵盖真实拼音输入法滑键、手写形似、五笔拆字与日常网络常见笔误。
* **数据来源**：
  * [shibing624/pycorrector (tests/custom_confusion.txt)](https://raw.githubusercontent.com/shibing624/pycorrector/master/tests/custom_confusion.txt)
* **解析逻辑**：提取 Tab 分隔的混淆变体对，剔除注释与权重，过滤繁体异体。
* **提取有效数**：**1,287 条**。

#### 13. SIGHAN Bake-off 国际中文纠错评测高频集 (`sighan`)
* **背景与权威度**：自然语言处理领域最经典的中文拼写纠错（CSC）权威国际评测（SIGHAN 2013、2014、2015 Bake-off）。语料包含数千道由母语者与二语学习者产生的真实书写错误文本。
* **数据来源**：
  * [yongzhuo/macro-correct (sighan2013/2014/2015 train & dev sets)](https://github.com/yongzhuo/macro-correct/tree/master/macro_correct/corpus/text_correction/sighan)
* **解析逻辑**：
  1. 定位原始句子与目标纠正句子之间的字符错误位置索引（`wrong_ids`）。
  2. 提取目标句子中覆盖该错误位置的合法标准词（长度 2~4 字）。
  3. 统计全集词对出现频次，**严格仅保留出现频次 $\ge 2$ 的稳定高频真实错词**（如 `因该` $\rightarrow$ `应该`、`时后` $\rightarrow$ `时候`、`名子` $\rightarrow$ `名字`、`烦脑` $\rightarrow$ `烦恼` 等），剔除单次偶发键盘敲击噪声。
* **提取有效数**：**718 条**。

---

### 【防误报基石】国家标准词汇白名单

#### 14. 国家语委《现代汉语常用词表》（第2版）(`whitelist`)
* **背景与权威度**：教育部语言文字应用研究所、国家语言文字工作委员会编制发布的《现代汉语常用词表》（第2版）。收录了现代汉语中最稳定、最高频的 56,000+ 个词条。
* **数据来源**：
  * [zispace/hanzi-words-cycb (现代汉语常用词表（第2版）.tsv)](https://raw.githubusercontent.com/zispace/hanzi-words-cycb/main/%E7%8E%B0%E4%BB%A3%E6%B1%89%E8%AF%AD%E5%B8%B8%E7%94%A8%E8%AF%8D%E8%A1%A8%EF%BC%88%E7%AC%AC2%E7%89%88%EF%BC%89.tsv)
* **防误报机制**：
  * 静态替换词库最大的隐患是**将正常词当做错词处理**（例如将正常的“排队叫号”、“佩带手枪”当成错词替换）。
  * 脚本在合并词条时，自动校验每一个候选映射的“错词”：**凡是错词本身在《现代汉语常用词表》中存在的条目，一律自动剔除**。
  * **权威淘汰词特许通行**：对《第一批异形词整理表》及国家权威标准明确认定的淘汰异形词（如 `故步自封`、`克尽职守`、`财礼` 等），即使在部分历史语料中出现，仍严格予以纠正。
* **收录标准词数**：**53,568 词**（已本地持久化保存为 `whitelist.txt`）。

---

## 三、词库清洗与构建流水线

整个词库的生成过程遵循以下自动化数据处理流水线：

```mermaid
flowchart TD
    subgraph S1["13 大开源与权威数据源"]
        A1["学习强国题库 (xxqg)"]
        A2["咬文嚼字年度差错 (yaowenjiaozi)"]
        A3["新华社公文规范 (xinhuashe)"]
        A4["异形词整理表 (yixingci)"]
        A5["高考语文易错成语 (gaokao_chengyu)"]
        A6["办公公文易错词 (minixfa)"]
        A7["LanguageTool (languagetool)"]
        A8["维基百科 AWB (wiki_awb)"]
        A9["雾凇拼音校对 (rime_ice)"]
        A10["CSC 学术基准 (csc_benchmark)"]
        A11["Word-Checker (houbb)"]
        A12["PyCorrector 混淆库 (pycorrector)"]
        A13["SIGHAN (频次>=2) (sighan)"]
    end

    subgraph S2["步骤 1: 格式标准化与纯中文正则"]
        B1["OpenCC (t2s) 简繁统一"]
        B2["纯中文正则过滤: ^[\\u4e00-\\u9fff]{2,6}$"]
        B3["过滤错词与正词相同的无效项"]
    end

    subgraph S3["步骤 2: 现代汉语常用词白名单防误杀 (whitelist.txt)"]
        C1{"错词是否在 5.3 万常用词表？"}
        C2["权威特许淘汰词？<br>(故步自封/克尽职守/财礼等)"]
        C3["拦截剔除 (防误杀)"]
        C4["保留进入合并池"]
    end

    subgraph S4["步骤 3: 权威优先级仲裁合并与去重"]
        D1["优先级次序 (从低到高仲裁覆盖):<br>sighan < pycorrector < houbb < csc_benchmark < rime_ice <<br>wiki_awb < languagetool < minixfa < gaokao_chengyu < yixingci <<br>xinhuashe < yaowenjiaozi < xxqg"]
    end

    subgraph S5["步骤 4: 多格式生产输出"]
        E1["typo_dict.json (3,847 条)"]
        E2["typo_dict.txt (3,847 行)"]
        E3["typo_dict_audit.json (3,847 条审计)"]
    end

    S1 --> S2
    S2 --> C1
    C1 -- 存在 --> C2
    C2 -- 否 --> C3
    C2 -- 是 --> C4
    C1 -- 不在 --> C4
    C4 --> S4
    S4 --> S5
```

---

## 四、候选词库独立审查与细分列表 (`candidates/`)

为满足不同业务场景（如纯公文审校、高考智能批改、日常社交输入法）以及专业语言学人员人工核对的需求，所有精选补充候选表均按领域独立归档在 [candidates/](candidates/) 目录下：

| 候选文件 | 领域与内容 | 词条数 | 纯新增条数 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| **`01_yaowenjiaozi.tsv`** | 《咬文嚼字》年度差错 | 155 | 86 | 含详细错因考释与字义辨析 |
| **`02_xinhuashe_gongwen.tsv`** | 新华社公文报道规范词 | 40 | 17 | 政治公文、新闻审校基准 |
| **`03_gaokao_chengyu.tsv`** | 历年高考语文高频易错成语 | 157 | 78 | 重点成语形近音近字陷阱 |
| **`04_yixingci_extended.tsv`** | 国家异形词整理表扩展规范 | 81 | 75 | GF 1001-2001 推荐规范词 |
| **`05_rime_ice.tsv`** | 雾凇拼音社区高频字词 | 182 | 26 | 真实拼音打字高频笔误与滑键 |
| **`06_csc_benchmarks.tsv`** | NLP 中文纠错学术基准 | 15 | 2 | 学术评测基准难例 |
| **`all_candidates.tsv`** | 全量候选合并总表 | 472 | 284 | 统一汇总大表，含去重与状态标定 |
| **`README.md`** | 候选集审查与字段指南 | - | - | 详述候选集各字段含义与核验方法 |

> [!TIP]
> 业务系统若只需公文级别的严格规范，可仅选用 `01_yaowenjiaozi.tsv`、`02_xinhuashe_gongwen.tsv` 和 `04_yixingci_extended.tsv` 进行快速二次构建。

---

## 五、使用与集成建议

### 1. Python 快速使用
```python
import json

# 直接载入 JSON 字典
with open("typo_dict.json", "r", encoding="utf-8") as f:
    typo_dict = json.load(f)

# 简单替换示例（大规模文本建议使用 ahocorasick 或 flashtext 库以获得 O(n) 匹配性能）
def correct_text(text: str) -> str:
    for wrong, right in typo_dict.items():
        if wrong in text:
            text = text.replace(wrong, right)
    return text

sample = "他按步就班地完成了工作，没有任何一愁莫展的样貌，神祗保佑他渡过难关。"
print(correct_text(sample))
# 输出: 他按部就班地完成了工作，没有任何一筹莫展的样貌，神祇保佑他渡过难关。
```

### 2. 高性能场景（AC自动机 / Java / Go / Rust）
直接读取 `typo_dict.txt`，按行使用 `\t` 切分即可直接构建 Aho-Corasick Automaton（如 Java 的 `AhoCorasickDoubleArrayTrie`、Go 的 `cloudflare/ahocorasick` 或 Rust 的 `daachorse`），支持单核每秒处理数百万字的快速扫描与替换。

---

## 六、更新与重新构建

如需重新拉取最新上游数据、合并新的自定义候选集或重新构建词库，只需在本地执行：

```bash
python build_typo_dict.py
```

* **离线容灾保护**：若环境处于内网或 GitHub 访问受限，脚本会自动回退读取本地历史审计缓存 `typo_dict_audit.json`，确保词库不会因网络抖动而丢失已有条目。
* **白名单扩展**：若您的业务系统有特定的**专有名词、行业术语或机构名称**，可直接将这些词语追加到 `whitelist.txt` 中（每行一个词），随后再次运行脚本，即可确保您的专有名词永远不会被当做错词收录。
