# ADMH

**All-Day-Memory Harness**：面向 Android 的个人记忆应用。以本地持续采集与语音转写为基础，将原始对话整理为记忆主题、全天总结和结构化卡片，并通过带工具调用的对话 Agent 按需检索与操作。

应用包含三个主要入口：

- **首页**：与 Agent 对话、控制全天记忆；支持文字输入和按住发送按钮进行语音输入。
- **记忆**：按日期查看「原文」或「主题」，浏览当天总结、检索原始内容。
- **回忆**：管理具有独立保存价值的卡片，包括笔记、待办、物品位置、账目和数值记录。

正式应用 ID 为 `com.locusable.admh`。本仓库由 locusable-studio 维护。

## 技术架构

采用 Kotlin、Jetpack Compose 与 Material 3 构建原生 Android 应用。界面、应用编排、领域规则和数据存储按包组织；录音、模型推理与后台任务具有独立的生命周期，不依赖页面持续显示。

主要技术组件：

- **界面与状态**：Jetpack Compose、Material 3、ViewModel、Kotlin Coroutines / Flow；共用排版、输入框、按钮、列表和页面容器。
- **后台执行**：麦克风前台服务负责采集，WorkManager 负责可恢复的后台处理和周期调度。
- **本地存储**：SQLite 保存原始记忆、主题、卡片、执行记录与向量索引；文件保存待处理音频及分片元数据；偏好设置保存应用配置。
- **语音识别**：sherpa-onnx 2.0.1 + SenseVoice Small INT8，Silero VAD 检测人声，支持自动语言识别。
- **声纹识别**：CAMPPlus 与 Pyannote 分段模型，提供本地声纹登记和身份匹配；功能标记为 Beta，默认关闭。
- **语义向量**：多语言 MiniLM INT8、SentencePiece 与 ONNX Runtime，生成本地 384 维向量；通过 JNI 接入原生推理。
- **大模型接口**：兼容 OpenAI Responses API 的服务，使用原生函数调用与结构化输出；服务地址、模型和密钥由用户配置。
- **对话展示与预算**：`multiplatform-markdown-renderer-m3` 渲染助手 Markdown；`jtokkit` 估算上下文 token 用量。

```mermaid
flowchart TD
    Audio[麦克风采集] --> VAD[人声检测与音频分片]
    VAD --> Pending[本地待处理音频]
    Pending --> ASR[本地转写与时间对齐]
    ASR --> Raw[(原始记忆)]
    ASR --> Speaker[异步声纹匹配]
    Speaker --> Raw
    Raw --> Queue[持久化整理队列]
    Queue --> Topics[(记忆主题)]
    Queue --> Cards[(结构化卡片)]
    Queue --> Daily[(全天总结)]
    Raw --> Index[本地向量索引]
    Cards --> Index
    Chat[(用户与助手对话)] --> Index
    Home[首页对话] --> Agent[Agent 工具循环]
    Agent --> Search[时间范围与混合检索]
    Search --> Raw
    Search --> Topics
    Search --> Cards
    Search --> Chat
    Search --> Index
    Agent --> Changes[校验与事务化变更]
    Changes --> Cards
```

图中的整理队列与 Agent 调用配置的大模型服务；语音识别、声纹识别和向量计算在设备端执行。

## 数据模型与职责

### 原始记忆

原始记忆是带时间信息的转写文本，作为后续检索和内容整理的来源。主题与卡片保存来源 ID，派生内容的修改不替代原始转写。

纯标点结果不作为有效转写保存。「短句屏蔽」是浏览设置，用于隐藏去除标点后只有一个字或同一个字重复的短句，不根据特定词语建立过滤黑名单。

### 记忆主题与全天总结

主题表达值得保留的连续事件或讨论，不要求覆盖所有原文。缺乏独立价值的内容可以只存在于原文视图；同一主题中的短暂插话由模型结合上下文判断。

主题按时间顺序处理，只能延续最后一个主题或开始新主题，不跨越已形成的时间线回填旧主题。不使用固定五分钟间隔强制拆组。尚未结束的主题可以继续补充，结束后生成最终标题与摘要。

全天总结面向已经结束的本地日期，通过后台队列生成。先综合当天全部回忆卡片与主题概览形成整天的主线，再通过 `read_day_topic`、`read_day_card` 和原文工具核对细节，将增量原文融入完整叙述。正文只使用自然段，以时间推进、主线穿插和自然过渡描述整天，不使用二级标题或分章节清单。总结依据实际记忆，不虚构因果或情绪，也不把讨论、设想写成已发生的事实；原文明示的未决安排仍予保留。午夜是日期边界，实际执行时间受 Android 后台调度影响。

### 回忆卡片

卡片保存需要长期保留、查询或执行的信息，而非复刻每一个主题摘要。支持五种结构：

- `note`：值得保留的笔记。
- `todo`：待办及可选的建议提醒时间。
- `item`：物品与存放位置。
- `ledger`：收支记录。
- `measurement`：数值与测量记录。

自动提取只更新同一天、同一事项的适用卡片；跨天新增信息生成当天的新卡片。卡片归属时间来自原始记忆，而不是后台任务执行时间。目前没有跨日卡片之间的独立关联关系。

待办的建议时间与实际提醒分离。自动提取不会自动开启通知；用户通过界面或明确的对话指令设置提醒，也可以取消提醒。自动补充卡片内容保留已设置的实际提醒。

## 音频处理方案

### 持续采集与转写

`AmbientCaptureService` 持有麦克风前台服务，采集 16 kHz 单声道音频。VAD 在自然停顿约 1.2 秒后结束片段，连续讲话最长 60 秒先落盘。这个上限用于限制单片段大小与恢复成本，不等同于固定的记忆时长。

处理链路包括人声检测、音频持久化、本地识别、时间对齐、句子拆分及原文入库。连续讲话的边界保留音频上下文，减少截断词语造成的信息损失。未完成分片保留供恢复处理，损坏分片隔离，避免阻塞其他会话。

转写优先产出文字；开启声纹识别时，后续匹配结果异步补充身份。向量索引另行处理，并在语音任务繁忙时让行。队列分离用于解除任务依赖，并不意味着所有模型同时占满 CPU。

### 声纹与自定义词汇

声纹登记采用应用当前语言的朗读正文，用户手动结束录制，经质量检查后生成本地特征。支持命名、重新登记和标记本人；声纹特征使用 Android Keystore 绑定的密钥加密保存，登记音频不作为声纹档案保留。

识别开关只影响开启之后的音频，不为开启前的记忆补做匹配。声纹用于内容归属，不用于身份认证；短语音、距离、噪声与重叠讲话会影响匹配效果。

「自定义词汇」允许增删改人名、公司名和专业术语，在识别后进行同音纠正；存在多个同音候选时保留原结果。该机制不修改识别模型，也不自动重写历史记忆。

### 首页语音输入

长按发送按钮开始、松手结束，最长 30 秒自动结束。输入期间按停顿和分段增量转写到输入框，由用户检查后发送。该链路与全天采集协调使用麦克风。

## 后台整理与一致性

`MemoryProcessingWorker` 每 **15 分钟**触发一次后台整理。任务先写入 SQLite 持久化队列。主题分组独立按时间顺序消费，完成后将同一队列记录交给全天总结 Worker。后者确认收尾摘要和卡片已就绪，再生成全天总结：

```text
主题划分 → 已结束主题的标题与摘要 → 卡片提取 → 全天总结 → 完成
```

主题划分与卡片提取每批最多 **100 条、20,000 字符**；闭合主题摘要与全天总结采用各自的增量批次上限。模型一次判断一批上下文，不逐句独立判断主题归属。

可靠性约束包括：

- 调度时间槽去重，分组和汇总各自按序执行。重启按固定任务键恢复，保留已登记的 WorkManager 工作，Agent 从已保存的阶段、调用和回执继续。
- 批次先保留来源，再请求模型；产物和完成标记事务化提交。
- 允许有效的空提取结果，不为凑齐输出生成无价值卡片或主题。
- 更新卡片前检查当前内容与版本，避免覆盖并发修改；保留来源和变更记录。
- 输出结构校验失败时修复或重试，未完成任务不删除原始记忆。

WorkManager 是可延迟的后台调度，不保证整点或固定秒数执行。网络、模型配置和系统电量策略会影响处理时间；缺少可用的大模型配置时，已有本地采集和转写链路仍可保存原文，派生整理等待配置恢复。

## 对话 Agent 与检索

### 工具执行

`AgentLoop` 是运行入口工厂，`ReactLoopAgent : Agent` 驱动模型→工具→观察→继续循环。`SessionJournal` 适配持久化会话，所有模型提出的操作先登记调用，再经 `ToolsService` 校验与执行，成功和失败均形成可观察结果。主聊天、交互录入、授权判断、主题分组、主题摘要、回忆提取、全天总结共用该运行时。

命名及职责逐项对照 dsh 源码固定版本 `ca33fd6843b205e279c7ccb6cb73a472c78f5760`：

- `agent/AgentLoop`、`agent/ReactLoopAgent`、`agent/Agent` 对应上游 [运行入口](https://github.com/deepseek-ai/deepseek-harness/blob/ca33fd6843b205e279c7ccb6cb73a472c78f5760/packages/core/agent-loop/src/index.ts)和[循环实现](https://github.com/deepseek-ai/deepseek-harness/blob/ca33fd6843b205e279c7ccb6cb73a472c78f5760/packages/core/agent-loop/src/agent.ts)。Android 使用协程取消和 WorkManager 续跑。
- `tools/ToolsService`、`tools/ToolDefinition` 对应上游 [工具注册与分派](https://github.com/deepseek-ai/deepseek-harness/blob/ca33fd6843b205e279c7ccb6cb73a472c78f5760/packages/core/tools/src/index.ts)。每次运行有独立注册范围，拒绝未知工具与不合法参数；批次按模型顺序串行执行，终止后剩余调用不执行。
- `skill/SkillRegistry`、`skill/SkillDefinition` 对应上游 [Skill 注册](https://github.com/deepseek-ai/deepseek-harness/blob/ca33fd6843b205e279c7ccb6cb73a472c78f5760/packages/skill/skill/src/index.ts)。Skill 是任务指引，目录只展示简介；模型通过 `skill` 加载全文，加载结果保留在工具历史中，执行代码位于工具与业务层。
- `data/session` 保存会话、调用结果和后台任务检查点；对应上游 [Session 恢复](https://github.com/deepseek-ai/deepseek-harness/blob/ca33fd6843b205e279c7ccb6cb73a472c78f5760/packages/core/session/src/repair.ts)的调用/结果一致性原则。应用的本地写入可通过数据库事务与回执确认；结果不确定的外部副作用不可套用本地事务的重放规则。

业务包按能力归属：`application/conversation` 负责聊天，`application/intake` 负责交互录入，`application/authorization` 解释授权回复，`application/card` 管理卡片工作空间与变更，`application/memory` 组装后台任务。`ai` 仅保留模型配置、Responses 传输和输出解析；`domain` 保留业务数据与规则，`data` 保留存储与查询。后台转写与声纹均由 WorkManager 执行，应用启动只将磁盘上的待办重新入队。

后台的 `partition_topics`、`summarize_topic`、`extract_memories`、`summarize_day` 都使用共享 Agent 循环。任务固定的 Skill 在请求前通过注册表加载。模型明确调用业务提交工具后，工具校验并事务保存，回执成功即结束；校验失败可由模型修正。需要补查时，模型仍可调用任务开放的只读工具。主题分组按连续交流判断边界，已确认关闭的主题独立调度生成最终主题名和详情。

主聊天的工具结果与卡片变更在同一事务记录。后台 `agent_task_session` 的提交回执与对应业务变更也在同一事务写入；进程在提交后、记录工具结果前退出时，可从回执补回结果而不重复写入。按应用策略每次 agent 执行最多 50 轮，达到上限直接结束，不自动续跑；显式生命周期策略要求暂停时进入 PAUSED 并续跑，协程取消保留待执行步骤；录入恢复保存检索候选、草稿、修订和已提交状态。工具普通错误返回模型修正，传输错误保留日志交给调度重试。

这是 dsh 执行契约在 Android 本地业务上的适配，未嵌入 Cordis/Node 插件宿主、PTC、终端工具或文件系统 Skill 发现。模型连接测试、音频识别、向量计算和用户直接操作的系统设置是确定性基础设施，不增加 LLM 决策步骤；它们不绕过业务工具的权限和版本约束。

对模型公开的工具按职责分为：

- **记忆**：`memory_overview`、`search_memory`、`read_memory`、`read_memory_context`。
- **主题**：`search_topics`、`read_topic`。
- **卡片**：`search_notes`、`read_note`、`apply_changes`、`undo_changes`、`list_changes`。
- **对话**：`recall_conversation`、`ask_user`。

任务进度与结束状态由 Harness 内部维护。写入依赖实际读取的内容和版本，批量变更按事务提交；撤销检查后续冲突，避免覆盖用户之后的编辑。环境对话和检索结果作为数据处理，不作为执行操作的授权。

### 检索策略

页面搜索与 Agent 检索有不同用途：

- **记忆、回忆页面**采用字符串匹配和关键词高亮，结果受当前日期与筛选条件约束。
- **Agent 原文、卡片、历史对话检索**结合关键词和本地向量，以排名融合综合结果；模型不可用时降级为关键词检索。
- **主题检索**匹配标题、摘要与组内原文，目前没有独立的主题向量索引。

向量以模型版本区分，存储于 SQLite，按查询范围扫描计算相似度，没有引入独立向量数据库或近似最近邻索引。对话向量关联原始事件，检索结果保留用户／助手角色和时间，助手历史回答不等同于已核实事实。

时间范围由统一规则解析：默认昨天本地零点到本次提问时刻；「这几天」为含今天的 3 天，「这几周」为含今天的 21 天；本周、上周及最近 N 天／周使用对应日历范围。明确时间优先，分页沿用范围，不因无结果自动扩大到全部历史。

### 上下文管理

历史上下文使用约 **15,000 token** 的预算，优先保留近期消息和工具结果，较早内容使用规则摘录；不宣称摘录是 AI 总结。任务状态纳入预算，系统提示词、工具定义与模型输出另行计算。

记忆和卡片通过工具按需读取，不将全部数据库内容塞入每次请求。token 计算是本地估算，与不同服务端模型的精确计费可能存在差异。

## 存储、隐私与恢复

原始记忆、派生产物、执行日志和版本化向量索引各自存储，来源 ID 用于追溯；SQLite 事务保证关键批次提交的一致性。

语音、声纹和向量模型在设备端运行。主题、卡片、全天总结与 Agent 会将相关文本提交给用户配置的大模型服务，因此应用并非完全离线。Responses 请求设置 `store=false`，服务端实际数据处理政策由所配置的提供方决定。

全部文件访问、录音和不限制电池使用均为必需权限。引导和设置共用权限列表，三项必需权限排在通知、精确提醒等可选权限前。首页授权提醒、引导完成、录音入口与“已准备就绪”统一检查这三项；从系统设置返回时刷新，权限被收回后重新提示授权。全天记忆开启后可在锁屏和切换应用时运行。设备重启后通过恢复通知引导用户进入应用恢复采集，不在开机广播中静默启动麦克风。

临时音频按处理生命周期清理，不提供永久音频档案。队列容量与可用空间有保护阈值；应用保留未完成处理用于恢复，但系统强制停止、权限撤销和设备资源限制仍可能中断采集。

## 工程目录

Kotlin 源码位于 `app/src/main/java/com/locusable/admh/`：

```text
ui/             Compose 页面、共享组件、主题与页面状态
application/    对话编排、工具执行、内容变更与摘要用例
domain/        领域模型、时间规则、分批与校验逻辑
data/          SQLite、仓储、偏好配置、向量索引与执行日志
agent/         工具上下文、任务模型、时间范围与 token 预算
ai/            Responses 客户端、模型配置、提示词与输出协议
capture/       前台采集、转写任务、主题与周期整理队列
speech/        VAD、语音识别、音频对齐、词汇纠正与模型管理
speaker/       声纹登记、加密存储、异步识别与模型管理
symbols/       本地嵌入推理、物品图标匹配与模型管理
reminders/     提醒调度与通知
```

其他目录：

- `app/src/main/cpp/`：JNI 与原生推理实现。
- `app/src/test/`：领域规则、任务与协议等本地单元测试。
- `app/src/androidTest/`：设备侧测试源码。
- `third_party/`：原生依赖与许可资料。
- `tools/symbols/`：图标向量索引生成工具。

当前是单应用模块下的职责分包，尚未拆成独立 Gradle 业务模块。少数文件仍使用历史名称，例如 `HourlySummaryWorker.kt`；实际整理周期以 `MemoryProcessingWorker` 为准。

## 开发与构建

构建配置以 `app/build.gradle.kts` 为准：

- Android Studio 及其内置 JBR，使用仓库提供的 Gradle Wrapper。
- Android SDK 37；最低 Android 11 / API 30。
- NDK `28.2.13676358`、CMake `3.22.1`。
- 当前原生 ABI：`arm64-v8a`。

```bash
git clone https://github.com/locusable-studio/ADMH.git
cd ADMH
./gradlew assembleDebug
```

也可以在 Android Studio 中打开项目并同步 Gradle。SDK 路径写入不纳入版本控制的 `local.properties`。Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

语音、声纹和向量模型均提供可选的预加载开关，默认关闭。开启后提前加载并保留模型，关闭后恢复空闲释放；内存压力下仍可释放模型资源。

首次引导依次准备语音模型、向量模型、声纹模型，再配置并验证 AI 模型。下载完成不等于开启声纹识别；该开关默认关闭。语音、声纹和向量模型通过应用下载，模型文件不随 APK 打包。

AI 服务需要兼容 Responses API 与函数调用；仅填写提供方名称或通过模型列表请求不代表兼容。配置页通过实际请求验证连接。

本地验证：

```bash
./gradlew testDebugUnitTest
./gradlew lintRelease
./gradlew assembleRelease
```

单元测试和编译验证不能替代真实设备上的识别质量、连续采集与功耗测试。

### Release 签名

签名材料保存在仓库之外。构建脚本使用环境变量 `ADMH_SIGNING_DIR`，指向包含 `keystore.properties` 的目录：

```properties
storeFile=/absolute/path/to/release.jks
storePassword=<local-secret>
keyAlias=<key-alias>
keyPassword=<local-secret>
```

```bash
ADMH_SIGNING_DIR="/path/to/private-signing" ./gradlew assembleRelease
```

Debug 与 Release 使用同一应用 ID。覆盖安装必须使用相同签名；不要通过卸载已有应用解决签名不一致，以免删除用户数据。未配置签名时生成的 Release 产物需要另行签名。

不提交密钥、签名文件、个人 API 配置、模型文件或构建产物。项目提交约定要求递增 `app/build.gradle.kts` 中的 `versionCode`。

## 第三方资源

原生依赖、模型来源与许可证见 [third_party/README.md](third_party/README.md)，图标索引工具见 [tools/symbols/README.md](tools/symbols/README.md)。应用打包的许可证位于 [app/src/main/assets/licenses/](app/src/main/assets/licenses/)。依赖文档中的历史测试数据仅代表对应环境；当前运行行为以源码为准。

### 共享数据目录

应用需要「所有文件访问」权限，引导权限页将其列为第一项、必需项；未授权时不启动数据处理。
持久数据保存在共享存储根目录 `ADMH/`，卸载应用不会删除该目录：

- `models/speech`、`models/embedding`、`models/speaker`：下载的模型及校验标记。
- `memory/admh.db`：卡片、回忆、主题、全天总结、对话、声纹及向量索引；SQLite 日志与数据库同目录。
- `recordings/cards`、`recordings/ambient`、`recordings/drafts`：卡片音频、全天采集片段及录音草稿。
- `tasks/speaker`：待处理声纹任务文件；其他任务检查点保存在数据库中。
- `settings`：普通偏好设置，使用原子文件保存。

API 凭据继续保存在应用私有目录并由 Android Keystore 加密，卸载后需要重新配置。
系统调度器自身的 WorkManager 数据仍由 Android 管理，内容任务状态保存在上述数据库中。
本次存储路径调整不自动迁移旧私有目录；已有数据可在设备上手动复制，应用不执行迁移。

当前应用只使用现行数据库和协议，不导入旧文件、不升级历史数据库、不注册旧 Worker 或旧工具入口。不支持的数据库版本会明确报错并保留原文件。
