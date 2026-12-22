# CUDX Agent RAG 架构与设计思想学习指南（新手入门版）

> **适合读者**：刚接触本开源项目或刚开始学习企业级 RAG（Retrieval-Augmented Generation，检索增强生成）架构的开发者。  
> **阅读收获**：从零搞懂 CUDX Agent 的 RAG 模块“**为什么这样设计**”“**用了哪些技术**”“**一条文档和一次提问在代码里完整走过了哪些步骤**”，并附带一套可直接上手的**源码阅读与动手实验路线图**。  
> **相关文档**：如需查看本模块的真实压测与权威基准成绩单（三基准综合均分 `97.58 / 100`），请参阅 [《RAG 综合评测报告（V2）》](RAG_EVALUATION_REPORT_V2.md)。

---

## 一、先搞懂：什么是 RAG，本项目里它在哪？

### 1.1 一句话理解 RAG
你可以把大模型（LLM）想象成一个**记忆力很强、但只能闭卷考试的学霸**：
- **闭卷痛点**：它不知道你公司内部的规章制度、最新项目文档或刚上传的合同，一旦被问到没学过的私有知识，很容易自信地“胡编乱造”（即 **幻觉 / Hallucination**）。
- **RAG 的本质**：给学霸配一套**超高速“开卷查资料”系统**——先从你的知识库里精准翻出最相关的几段原文，再把原文和问题一起递给大模型，要求它**严格基于参考资料作答并标注出处**。

### 1.2 RAG 在 CUDX Agent 中的位置
在 CUDX Agent 的微服务架构中，RAG 能力被独立封装在 **`cudx-ai/cudx-retrieval-service`**（端口 `8093`）中，对外通过网关暴露管理与调试接口，对内通过 `@HttpExchange` 契约（`cudx-retrieval-api`）服务于两个核心消费方：
1. **对话运行时（`cudx-agent-runtime`）**：将知识库检索封装为 Spring AI `@Tool("search_docs")` 工具，Agent 在对话中自主决定何时查知识库，并把检索到的片段实时渲染为前端引用角标。
2. **DAG 工作流引擎（`cudx-workflow-service`）**：通过 `AI_RAG` 节点在自动化审批流/业务编排中直接调用知识库检索。

---

## 二、全景架构：两条核心流水线

任何成熟的企业级 RAG 系统，都可以拆解为**离线**与**在线**两条流水线。之所以拆分，是因为文档解析和向量计算很耗时（秒级），必须提前在上传时算好存入数据库；而用户提问时要求毫秒级响应，只需做轻量查询和排序。

```mermaid
flowchart TB
    subgraph Offline["1. 离线文档摄取管线（IngestionPipeline）— 上传时执行"]
        direction LR
        U["上传文件\nPDF/Word/Excel/PPT/MD/HTML/TXT"] --> P["结构化解析\nDocumentParser\n(7大格式策略解析器)"]
        P --> C["智能切块\nChunkingStrategy\n(递归/父子/Markdown/段落/滑窗)"]
        C --> E["上下文增强\nChunkEnricher\n(面包屑标题路径注入)"]
        E --> TV["双路特征提取\nICU多语言分词(tsvector)\n+ 批量向量化(Embedding)"]
        TV --> DB[("PostgreSQL 18\nretrieval.document_chunk\n(HNSW + GIN 索引)")]
    end

    subgraph Online["2. 在线混合检索管线（RetrievalPipeline）— 提问时执行"]
        direction LR
        Q["用户提问"] --> RT["轻量查询路由\nLightweightQueryRouter\n(意图识别 / 多跳拆解)"]
        RT -->|"Java 21 虚拟线程并行"| VR["语义向量召回\nPgVectorRetriever\n(pgvector HNSW)"]
        RT -->|"Java 21 虚拟线程并行"| LR["多语言词法召回\nPgLexicalRetriever\n(tsvector + pg_trgm)"]
        VR --> F["置信度加权融合\nWeightedRrfFusionStrategy"]
        LR --> F
        F --> DD["精排前去重\nParentDeduplication"]
        DD --> RR["动态精排\nRerankClient\n(bge-reranker-v2-m3)"]
        RR --> PP["精排后处理链\n阈值截断 + 邻接窗口扩展"]
    end

    subgraph Gen["3. Agent 生成闭环（cudx-agent-runtime）"]
        direction LR
        PP --> TOOL["AgentRetrievalTools\n(@Tool search_docs)"]
        TOOL --> LLM["大模型严格基于证据作答\n(双层防幻觉 + SSE 引用推送)"]
    end

    DB -. "权限隔离查询\n(tenant_id + DataScope)" .-> VR
    DB -. "权限隔离查询\n(tenant_id + DataScope)" .-> LR
```

---

## 三、技术选型：为什么用这些技术？（避坑与权衡）

新手看架构时，最值得学习的不是“用了什么”，而是“**为什么不用别的、为什么选这个**”：

| 层次 | 本项目选型 | 为什么这样选？（设计权衡） |
| :--- | :--- | :--- |
| **存储与检索引擎** | **PostgreSQL 18 + `pgvector` + `tsvector` + `pg_trgm`** | **一库三用，极简运维 + 强权限一致**。如果单独引入 Milvus/Qdrant + Elasticsearch，不仅运维组件翻倍，还面临“业务库改了组织/权限、向量库同步延迟导致越权泄密”的难题。在 PG 18 中，业务元数据、向量索引、全文倒排索引、模糊三元组索引全在同一张表，一条 SQL 即可原子化执行 `tenant_id` 与五级数据权限过滤。 |
| **多语言分词器** | **Apache Lucene `lucene-analysis-icu`** | PostgreSQL 默认英文分词对中文按整句切分、效果极差，而安装中文插件（如 `zhparser`）会增加数据库镜像定制成本。在 Java 侧引入 Lucene ICU 分词器，**零外部词典依赖**即可实现中/英/日/韩/欧语混排精准分词，写入 PG `TSVECTOR` 列，移植性极佳。 |
| **文档解析引擎** | **Apache PDFBox 3 + Apache POI 5 + Jsoup** | 纯 Java 本地可控解析，无需强制依赖外部 Python OCR 进程即可开箱运行；同时针对企业文档痛点做了深度定制（双栏 PDF 坐标重排、奇偶页眉去噪、合并单元格无损 HTML 化）。 |
| **并发模型** | **Java 21 虚拟线程（Virtual Threads）** | 异步文档解析、多路召回（向量路 + 词法路 + 多跳子查询）都是典型的 I/O 密集型任务。虚拟线程以极低内存开销实现并发，配合 `UserContextHolder.wrapExecutor(...)` 自动透传租户/用户上下文，避免传统线程池调优烦恼。 |
| **向量与精排模型** | **动态绑定**（默认 `bge-m3` 1024 维 + TEI `bge-reranker-v2-m3`） | 不把模型写死在代码里。不同知识库可按需绑定不同的 Embedding（OpenAI 兼容 / Ollama）与 Rerank 模型，底层通过多维局部 HNSW 索引自动适配 768 / 1024 / 1536 维。 |

---

## 四、数据模型设计：3 张表 + 3 类索引

打开 [`deploy/postgres/init.sql`](../deploy/postgres/init.sql) 的 `retrieval` Schema，你会看到整个 RAG 存储层非常干净，只有 **3 张核心表**（全库零物理外键，统一使用时间有序 `UUIDv7` 主键）：

1. **`retrieval.knowledge_base`（知识库配置表）**
   - 存放知识库名称、归属租户 `tenant_id` 与组织 `org_id`、可见性范围 `visibility_scope`、绑定的 `embedding_model_id` / `rerank_model_id`、探测到的 `embedding_dim`，以及 `chunk_strategy`（切片策略）和 JSONB 扩展配置 `ingestion_config` / `retrieval_config`。
2. **`retrieval.document_file`（文档文件记录表）**
   - 记录上传文件的元信息、关联对象存储 ID（`file_object_id`）、内容哈希 `content_hash`、切片总数 `chunk_count`，以及异步解析状态机：`PENDING → PARSING → READY / FAILED`。
   - **细节亮点**：还包含可空的 `session_id` 字段——全局知识库文档此列为空，用户对话中临时上传的附件会写入 `session_id`，一套检索架构同时支持「知识库问答」和「临时附件问答」！
3. **`retrieval.document_chunk`（切片与索引核心表）**
   - 这一张表藏着本项目最精华的 3 个数据库设计巧思：
     - **巧思 A：检索内容与展示内容分离**：`content` 存原始纯净文本（展示给用户和喂给大模型），`index_content` 存注入了章节面包屑前缀的增强文本（拿去算向量和分词）。
     - **巧思 B：父子分块自关联**：通过 `chunk_type`（`STANDARD` / `PARENT` / `CHILD`）和 `parent_chunk_id` 实现。`PARENT` 行不计算向量、仅承载完整上下文；`CHILD` 行短小精悍、算向量负责精准命中，命中后再还原出对应的 `PARENT` 给大模型看。
     - **巧思 C：无固定维度 `VECTOR` 列 + 多维局部 HNSW 索引**：
       ```sql
       -- embedding 列不写死维度，允许不同知识库使用 768 / 1024 / 1536 维模型
       embedding VECTOR,
       embedding_dim INT,

       -- 通过 WHERE embedding_dim = N 建立局部表达式 HNSW 索引，互不干扰！
       CREATE INDEX idx_doc_chunk_emb_768_hnsw  ON retrieval.document_chunk USING hnsw ((embedding::vector(768))  vector_cosine_ops) WHERE embedding_dim = 768;
       CREATE INDEX idx_doc_chunk_emb_1024_hnsw ON retrieval.document_chunk USING hnsw ((embedding::vector(1024)) vector_cosine_ops) WHERE embedding_dim = 1024;
       CREATE INDEX idx_doc_chunk_emb_1536_hnsw ON retrieval.document_chunk USING hnsw ((embedding::vector(1536)) vector_cosine_ops) WHERE embedding_dim = 1536;
       ```
       再搭配 `GIN (content_tsv)`（全文关键词索引）和 `GIN (content gin_trgm_ops)`（模糊子串索引），一张表同时具备**语义检索 + 精确词法 + 模糊纠错**三重能力。

---

## 五、离线摄取管线详解（`IngestionPipeline`）

当你上传一份文档时，[`IngestionPipeline.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/IngestionPipeline.java) 会按以下 5 步把“死文件”变成“活知识”：

### 第 1 步：结构化解析（不是简单抽纯文本！）
很多入门级 RAG 项目只用 `PDFTextStripper.getText()` 把 PDF 变成一大坨纯文本，结果双栏论文左右串行、页眉页脚插在句子中间、合并表格完全错位。

本项目采用 **门面路由 + 策略模式**：[`LocalStructuredDocumentParser`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/LocalStructuredDocumentParser.java) 按扩展名分发给 7 个独立 `FormatDocumentParser`（PDF / DOCX / XLSX / PPTX / MD / HTML / TXT），统一输出结构化中间表示 `ParsedDocument`（由 `DocumentBlock` 列表构成，带标题层级、页码、块类型 `HEADING / PARAGRAPH / TABLE / CODE`）：
- **双栏 PDF 智能重排**（[`ColumnAwarePdfTextExtractor`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/format/ColumnAwarePdfTextExtractor.java)）：分析页面字符的 X/Y 坐标，在页宽 `40%~60%` 区间寻找垂直空白沟（Gutter），自动判定单栏或双栏，双栏时先读完左栏再读右栏，彻底解决跨栏断句。
- **页眉/页脚与奇偶交替去噪**（[`PdfFormatParser`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/format/PdfFormatParser.java)）：统计多页首尾高频重复行（含奇偶页交替页眉）并自动剔除，同时清洗可能导致 PostgreSQL 落库报错的 `0x00`（NUL）非法控制字符。
- **复杂合并表格与图文锚点保留**：[`DocxFormatParser`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/format/DocxFormatParser.java)（解析 `gridSpan`/`vMerge`）、[`XlsxFormatParser`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/format/XlsxFormatParser.java)（解析 `getMergedRegions`）和 [`HtmlFormatParser`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/format/HtmlFormatParser.java) 遇到规整表格输出简洁 Markdown，遇到跨行跨列合并表格无损输出保留 `rowspan`/`colspan` 的 HTML `<table>`，图文混排保留 `[图片：...]` 语义锚点。

### 第 2 步：智能切块（5 种 `ChunkingStrategy`）
大模型上下文有限，且把一整本书压成一个向量会导致语义被稀释，所以必须切块。本项目通过策略接口 [`ChunkingStrategy`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/chunker/ChunkingStrategy.java) 支持 5 种切块策略：
- **`RECURSIVE`（结构感知递归切块，默认）**：优先按章节、段落、句子边界切分，并保护表格（超过 25 行自动复写表头）与代码块不被拦腰斩断。
- **`MARKDOWN`（Markdown 标题树切块）**：严格按 `# / ## / ###` 标题树组织切片。
- **`PARENT_CHILD`（父子分块，长研报/制度强推）**：[`ParentChildChunkingStrategy`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/chunker/ParentChildChunkingStrategy.java) 先切出较大的父块（`≥ 1200` 字符）保证语境完整，再在父块内部切出小巧的子块（`≤ 400` 字符）用于精细向量匹配。**“小块搜得准，大块答得全”**。
- **`PARAGRAPH`（段落/自定义分隔符切块）**：适合 FAQ 或按固定分隔符编排的文档。
- **`FIXED`（固定滑窗切块）**：按固定长度 + 重叠窗口（Overlap）切分。

### 第 3 步：上下文锚点增强（`BreadcrumbPrefixEnricher`）
切块后经常出现一个经典问题：某段切片内容只写了“*该方案的年化费用为 12 万元，支持按季度结算*”，但切片里没提“这是哪个产品的方案”。  
[`BreadcrumbPrefixEnricher`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/enricher/BreadcrumbPrefixEnricher.java) 会自动把文档名和当前章节路径拼接为面包屑前缀（如 `[文档: 2026产品报价手册.pdf | 章节: 三、企业版套餐 > 3.2 费用说明]`）写入 `index_content`，让向量和关键词都能记住上下文归属。

### 第 4~5 步：多语言分词、批量向量化与异步状态更新
- 仅对可检索块（`STANDARD` 和 `CHILD`，跳过 `PARENT`）调用 [`EmbeddingClient`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/client/EmbeddingClient.java) 按批（默认每批 16 条）计算向量并自动探测维度；
- 同步调用 [`IcuMultilingualTokenizer`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/tokenizer/IcuMultilingualTokenizer.java) 生成多语言词元写入 `content_tsv`；
- 整个过程默认在虚拟线程中异步执行，完成后更新 `document_file.parse_status = READY`。

---

## 六、在线检索管线详解（`RetrievalPipeline`）

当用户提问时，[`RetrievalPipeline.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/RetrievalPipeline.java) 在约 `180~300ms` 内完成 6 个精密阶段：

### 阶段 0：轻量级查询路由（`LightweightQueryRouter`）
不是所有查询都适合用同一套检索参数！[`LightweightQueryRouter`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/router/LightweightQueryRouter.java) 以**零额外大模型调用、零额外延迟**的规则引擎识别 4 类查询意图（`QueryIntent`）：
1. **`SHORT_KEYWORD`（极短词 / 型号 / 错误码，如 `ERR-502`、`无线耳机`）**：短词的语义特征稀疏、字面匹配更重要，自动把权重从默认 `0.75 / 0.25` 调整为 **`0.55 / 0.45`**（向关键词倾斜）。
2. **`NON_QA_LONG_PASSAGE`（≥ 140 字且无问句特征的长段落，如续写/查重）**：Cross-Encoder 精排模型主要在问答对上训练，拿去给长文续写打分反而容易倒挂，因此自动**跳过精排**，既消除精度退化又降低 ~58% 延迟。
3. **`COMPLEX_MULTI_HOP`（复合多跳并列问句，如“A 方案和 B 方案的区别是什么，同时分别说明它们的报价”）**：自动拆解为 2~3 条原子子查询并发召回，避免单次向量编码遗漏后半句证据。
4. **`STANDARD_QA`（标准自然语言问答）**：走默认混合检索 + 精排全流程。

> 注：如果调用方显式指定了纯向量（`1.0/0.0`）或纯词法（`0.0/1.0`）做消融测试，路由器会严格尊重单路配置，不擅自修改权重。

### 阶段 1：虚拟线程并行双路召回（向量 + 词法）
利用 Java 21 虚拟线程并发执行所有已注册的 `Retriever`（且每次查询均强制带入 `tenant_id` 与五级 `DataScope` SQL 条件）：
- **向量路（[`PgVectorRetriever`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/retriever/PgVectorRetriever.java)）**：将问题向量化后，使用余弦距离（`<=>`）命中对应维度的 HNSW 局部索引，擅长理解同义改写、口语表达和跨语言（中查英/英查中）。
- **词法路（[`PgLexicalRetriever`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/retriever/PgLexicalRetriever.java)）**：使用 ICU 分词构造 `tsquery` 命中 `GIN(content_tsv)`，并结合 `pg_trgm` 相似度兜底，擅长精确命中专有名词、代码标识符、错误码、表格数字。

### 阶段 2：置信度调制加权 RRF 融合（`WeightedRrfFusionStrategy`）
双路召回后，向量路返回的是余弦相似度（`0~1`），词法路返回的是 `ts_rank` 分数（无上界），量纲完全不同，不能直接相加。

业界常用的 **RRF（Reciprocal Rank Fusion，倒数排名融合）** 只看排名：`score = 1 / (K + rank)`。但我们在实测中发现传统 RRF 有两个缺陷：
1. 即使某条文档在词法路几乎毫不相关、只是勉强排在第 10 名，只要同时出现在两路里，就可能凭“双路叠加”挤掉单路高分语义冠军；
2. 无精排时，一条完全无关的域外问题（OOD）排在第 1 名也能拿到接近 `1.0` 的归一化 RRF 分数，导致下游阈值过滤失效！

为此，[`WeightedRrfFusionStrategy`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/fusion/WeightedRrfFusionStrategy.java) 升级为**置信度调制加权 RRF**：

$$\text{RRF}_{\text{raw}}(d) = \sum_{c \in \{\text{vec}, \text{lex}\}} \frac{w_c \cdot \text{conf}_c(d)}{K + \text{rank}_c(d) + 1}$$

- $K = 20$（比传统 $K=60$ 更收紧，放大头部排名的区分度）；
- 默认权重 $w_{\text{vec}} = 0.75,\ w_{\text{lex}} = 0.25$；
- **通道绝对置信度 $\text{conf}_c(d) \in [0, 1]$**：向量路直接取裁剪后的余弦相似度；词法路通过平滑饱和函数 $\frac{\text{kw}}{\text{kw} + 0.6}$ 映射到 $[0, 1)$。
- 最后除以理论最大值归一化到 $[0, 1]$，既保留了 RRF 的跨通道鲁棒性，又保留了绝对相关性尺度。

### 阶段 3：精排前去重（`ParentDeduplicationPostProcessor`）
在父子分块模式下，同一父块下的 3 个子块可能同时被召回。[`ParentDeduplicationPostProcessor`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/postprocessor/ParentDeduplicationPostProcessor.java) 会在精排前将指向同一个 `parent_chunk_id` 的多个子块合并去重，并还原出完整的父块内容，避免浪费精排算力和 Top-K 名额。

### 阶段 4：动态 Cross-Encoder 精排（`RerankClient`）
- **为什么粗排后还要精排？** 向量检索（Bi-Encoder）把“问题”和“文档”**分开编码**，速度快但缺乏字词级深度交互；精排模型（Cross-Encoder，如 `BAAI/bge-reranker-v2-m3`）把“问题 + 候选文档”**拼在一起**做全注意力交互打分，精度极高，但计算量大——所以只对粗排 Top 12~15 条候选执行精排（典型的 **“粗排保召回、精排保精度”** 漏斗架构）。
- **优雅降级**：如果精排服务临时不可用或超时，[`RetrievalPipeline`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/RetrievalPipeline.java) 会自动捕获异常、记录脱敏提示，并无缝回退到上一阶段的置信度加权 RRF 排序，确保业务不中断。

### 阶段 5：精排后处理链（阈值截断 + 邻接窗口扩展）
1. **相关性阈值截断与短词保护（[`ScoreThresholdPostProcessor`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/postprocessor/ScoreThresholdPostProcessor.java)）**：过滤低于 `minScoreThreshold`（推荐 `0.05`）的无关片段，直接拦住远域外（Far-OOD）噪声。同时针对 `≤ 6` 字符的短词在精排生效时执行平滑阈值衰减并严守 `0.05` 底线，避免误杀电商/型号等极短词正样本。
2. **邻接窗口上下文扩展（[`AdjacentWindowPostProcessor`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/postprocessor/AdjacentWindowPostProcessor.java)）**：当 `adjacentWindow > 0`（如 `1`）时，自动按 `doc_id + chunk_index ± 1` 捞出命中切片的前后邻居拼接成更连贯的段落，弥补切块边界造成的信息断裂。

---

## 七、从检索到回答：Agent 消费与双层防幻觉

检索出片段只是上半场，真正决定终端用户体验的是“**检索 + 生成**”闭环：

1. **Tool 化接入与实时可观测**：在 [`AgentRetrievalTools.java`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/AgentRetrievalTools.java) 中，`DocTools.searchDocs` 被标注为 `@Tool(name = "search_docs")`。对话过程中：
   - 发起检索前通过 SSE 推送 `thought_step`（“正在检索本地知识库...”）；
   - 通过 `UserContextHolder.runWith(callerContext, ...)` 确保在反应式/异步回调线程中不丢失当前用户的租户与组织身份，安全调用 `cudx-retrieval-service`；
   - 检索返回后推送 `citation` 事件给前端展示来源角标，并将带编号的参考原文返回给大模型生成最终回答。
2. **双层防幻觉防线（为什么不能只靠 Reranker 阈值？）**：
   - **第一层（检索侧 · 防 Far-OOD）**：面对与知识库完全无关的问题（如在技术文档库里问“今天晚饭吃什么”），精排分数通常 `≤ 0.02`，配置阈值 `0.05` 即可实现 **100% 精准拦截**。
   - **第二层（生成侧 · 防 Near-OOD）**：面对“近域外”高迷惑问题（知识库里有很多同主题文档，但唯独缺少问题所问的某个年份数字或价格），精排模型因为主题高度一致仍可能打出 `0.7+` 的高分。因此必须依赖**生成侧严格的拒答 System Prompt 约束**，明确要求大模型“仅依据检索片段作答，未提及的细节必须直接说明资料未涵盖，严禁推测编造”。

---

## 八、工程设计思想总结（值得复用的 5 个架构套路）

阅读完这部分源码，你可以带走 5 个非常通用的企业级架构设计模式：

1. **SPI 接口 + 管线编排（Pipeline）**：解析（`DocumentParser`）、切块（`ChunkingStrategy`）、增强（`ChunkEnricher`）、路由（`QueryRouter`）、召回（`Retriever`）、融合（`ScoreFusionStrategy`）、后处理（`RetrievalPostProcessor`）全部面向接口编程并通过 Spring 自动收集排序。想要新增一种解析器或召回器，只需新增一个 `@Component` 实现类，**完全不用改主管线代码**。
2. **能力自省注册表（`RagCapabilityRegistry`）**：通过 `GET /api/v1/rag/capabilities` 动态暴露当前后端支持的所有策略、描述与默认参数，前端管理页按接口动态渲染选项，避免前后端硬编码不同步。
3. **检索态与展示态解耦**：`index_content` vs `content`、`CHILD` 检索 vs `PARENT` 还原，核心原则是**“喂给算法的文本追求高信噪比和语义锚定，喂给人类和大模型的文本追求完整可读”**。
4. **全链路可观测与调试友好**：专门提供 `POST /api/v1/search/docs/debug` 接口，返回每个阶段的耗时（`embedMs / vectorMs / keywordMs / rerankMs`）、路由命中意图、单路分值与最终分值，让 RAG 调优告别“玄学盲猜”。
5. **安全与降级作为一等公民**：SSRF 校验（`UrlSafetyValidator`）、租户/五级数据权限下推至 SQL、Rerank 异常自动降级、错误信息业务化脱敏（绝不向终端用户暴露底层存储与基础设施名称）。

---

## 九、小白源码阅读与动手实践路线图

### 推荐源码阅读顺序（由浅入深，约 2~3 小时通读）

| 阶段 | 目标 | 必读源码文件 |
| :---: | :--- | :--- |
| **第 1 站** | 看懂数据与配置 | [`deploy/postgres/init.sql`](../deploy/postgres/init.sql)（搜索 `retrieval.`）、[`RagConstants.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/constant/RagConstants.java) |
| **第 2 站** | 走通文档入库全流程 | [`DocumentController.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/DocumentController.java) → [`IngestionPipeline.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/IngestionPipeline.java) → [`LocalStructuredDocumentParser.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/parser/LocalStructuredDocumentParser.java) → [`ParentChildChunkingStrategy.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/chunker/ParentChildChunkingStrategy.java) |
| **第 3 站** | 走通在线检索与融合 | [`RetrievalController.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RetrievalController.java) → [`RetrievalPipeline.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/RetrievalPipeline.java) → [`LightweightQueryRouter.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/router/LightweightQueryRouter.java) → [`WeightedRrfFusionStrategy.java`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/fusion/WeightedRrfFusionStrategy.java) |
| **第 4 站** | 理解 Agent 联动与单测 | [`AgentRetrievalTools.java`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/AgentRetrievalTools.java)、[`cudx-retrieval-service/src/test`](../cudx-ai/cudx-retrieval-service/src/test/java/com/cudx/cloud/retrieval) 下全部 4 个单元测试类 |

### 3 个适合新手的动手小实验

1. **实验一：用检索调试台做一次“消融对比”**
   - 启动本地环境后，在知识库上传一份 PDF 或 Markdown，打开检索调试接口（`POST /api/v1/search/docs/debug`）。
   - 用同一个问题分别试 4 组参数：① 纯关键词（`vectorWeight=0, keywordWeight=1, enableRerank=false`）、② 纯向量（`1, 0, false`）、③ 混合无精排（`0.75, 0.25, false`）、④ 满血混合+精排（`0.75, 0.25, true`），直观观察排名、分数和各阶段耗时的变化。
2. **实验二：跑一遍 RAG 单元测试**
   - 在项目根目录运行以下命令，无需启动数据库即可本地验证双栏 PDF、合并表格、查询路由、RRF 融合和 ICU 分词的逻辑：
     ```powershell
     mvn -B test -pl cudx-ai/cudx-retrieval-service
     ```
3. **实验三：自己写一个最小 SPI 扩展（巩固架构理解）**
   - 试着实现 [`ChunkEnricher`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/enricher/ChunkEnricher.java) 接口并加上 `@Component` 注解（例如在切片 `metadata` 中自动统计中英文字数或提取文档日期），重新运行入库流程，体验“零修改管线代码即可生效”的插件化扩展机制。
