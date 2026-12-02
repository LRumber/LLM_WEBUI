# 智能工坊与 MCP

## 网页对话如何使用 MCP

1. 发布者在「MCP 工具 → 发布 MCP」填写内网 Streamable HTTP 地址、名称、版本和用途，按服务要求选择无认证或填写 Bearer Key。共享范围可设为「仅自己」「指定团队」或「全员」。指定团队复用团队空间成员关系，发布者可选择多个自己所在的启用团队。已有条目保留原组织范围，发布者可在「我的发布 → 编辑」调整。
2. 发布者在资源详情点击「测试连接并加载工具」。地址通过平台连接规则后，LM_web 使用保存的 Key 检查 MCP 握手和工具列表。发布者保存聊天和智能体工作区工具设置后，范围内的用户即可调用。更换地址会清除旧地址的 Key 和工具设置，需要重新测试并选择工具。
3. 网页对话直接提问。对于普通文字对话，平台只向模型提供该用户获准的工具，由模型决定调用还是直接回答。模型每条消息最多调用 12 次工具；调用前重新检查授权并校验参数。附件、知识库、自定义提示词和显式深度思考继续使用原聊天流程，暂不混用 MCP。
4. 在侧栏「智能体」打开试验报告助手，选择试验后发送「生成报告预览」。确认信息并点击「生成报告预览」，在任务卡中核对正文、表格、曲线和结论。可编辑的小节和补录项直接在预览里填写并保存。有未保存的修改时，先保存或撤销，再点击「确认并导出 Word」。完成后可在同一对话继续追问分析。已有报告保持可查可下载。

其他客户端仍可复制工坊登记的内网地址，并按维护方说明配置 Key，客户端直连权限由维护方管理。

「管理后台 → MCP 管理」配置统一的连接规则，查看最近连接状态和累计失败、超时次数，并可填写原因暂停服务。地址规则支持单个 IPv4/IPv6 地址和 CIDR 网段，例如 `10.12.0.0/16`、`192.168.10.42`。新地址使用 IP 字面量，后端每次请求重新检查网段规则，且不跟随重定向。初始网段列表为空，首次使用前应添加服务所在网段。仍在使用旧固定端点配置的已授权条目可沿用原配置，改用新共享范围前请配置相应网段并保存本条的认证设置。

网页保存的连接按 MCP 资源、登记地址和组织隔离。数据库备份之外，还需单独保留加密主密钥。Docker Compose 将密钥保存在 `workshop_mcp_keys` 卷中；直接运行后端时，默认使用启动目录的 `tmp/mcp-keys/master.key`，也可用 `WORKSHOP_MCP_KEY_FILE` 指定持久路径。多实例需使用同一份主密钥。容器中的 `127.0.0.1` 指向容器自身，跨容器或访问宿主机服务时请登记后端实际可达的地址。

## 报告工作区所需工具

`prepare_report` 的 `structuredContent.data.narrative_placeholder_version` 为整数 `1` 时，表示报告 MCP 支持从本次快照填入以下正文占位符。`render_report_document` 仍接收 `snapshot_id`、`overview` 和 `device_summaries`。MCP 在写入 Word 前替换正文占位符，按实际统计时段填值。缺少统计值时，MCP 将相应的统计句替换为「该项暂无有效记录」。未声明版本的服务接收简短的定性正文。

| 字段 | 正文占位符 |
| --- | --- |
| `overview` | `{{开始日期}}`、`{{结束日期}}`、`{{试验地点}}`、`{{试验名称}}` |
| `device_summaries.vacuum` | `{{真空度统计时段}}`、`{{真空度最大值}}`，数值使用科学计数法 |
| `device_summaries.cryo` | `{{热沉统计时段}}`、`{{热沉最高温度}}` |
| `device_summaries.turntable` | `{{转台统计阶段}}`、`{{转台最低温度}}`、`{{转台最高温度}}`，正文使用 CH1、CH11 |
| `device_summaries.collimator` | `{{光管统计时段}}`、`{{光管最低温度}}`、`{{光管最高温度}}`，正文使用全配置测点 |

数值占位符只填数值，单位由句式提供。正文取值与符合性判定各自依照相应的统计时段和测点配置。

给符合协议的任意 MCP 授权以下六个工具的「允许工作区调用」：`list_experiments`、`get_experiment_context`、`list_report_templates`、`prepare_report`、`render_report_document`、`read_report_artifact`。如需自动对话分析，可以另行勾选 `analyze_device` 等只读工具的聊天权限。文件与生成步骤只开放给工作区。

保存 MCP 后，条目详情会定位到「测试连接并加载工具」。服务提供以上六个工具时，可点「选中试验报告助手所需工具」，再保存工具设置。报告助手里的「重新检查」会刷新当前账号能使用的服务和缺项。已配置聊天工具的服务可先用于数据查询，生成 Word 则需要完整的工作区工具。

在「管理后台 → 智能体管理」设置报告助手的默认模型和可选的配套多模态模型。只配置一个模型时，图片识别取决于该模型是否支持视觉输入。

## 新版报告 MCP 契约

从报告项目根目录运行 `python -m mcp_server.server`。该入口注册 10 个工具；旧的试点适配器不支持快照和分块下载。发布者测试连接时通过实际配置端点运行 `tools/list` 并检查必需工具。若仍只显示五个工具，请核对**实际部署进程**的 MCP 服务地址、反代路由和 Python 启动入口。仅检查工作区配置不能确定容器或远端实例实际连到哪个进程。

- 卡片使用 `list_experiments({})`、`get_experiment_context({experiment_code})` 和 `list_report_templates({})`。阶段缺项直接展示 `stage_readiness.issues`；设备数据检查在确认后的准备阶段执行。模板空 ID 表示内置格式，不等于未选择。
- 模型经现有 AI 网关发出 `prepare_report` 工具调用。LM_web 只接受空参数，注入用户确认的 `experiment_code`、`template_id`，并传入 `include_preview: true`。新版 MCP 在 `data.preview` 返回与 Word 共用的正文、阶段及判定表、污染测试数据和曲线。部署前需将实际登记的报告 MCP 升级到支持该字段的版本。
- 模型下一轮提供兼容旧渲染参数的概述和四类设备说明。LM_web 保存报告服务返回的预览，并在任务卡等待确认。用户确认导出后，才由后端用已保存的同一快照标识调用 `render_report_document`。网页和模型都无法指定快照标识。预览用于核对内容，Word 分页和版式以模板为准。
- 渲染只返回文件元数据。LM_web 私下调用 `read_report_artifact`，核对每个 64 KiB 分块的偏移、长度、终止位置和声明总长，最大文件 16 MiB。校验 DOCX 后入库，历史下载不依赖 MCP 文件保留期。文件标识和 Base64 不进入模型上下文。
- 每次模型请求 30 秒，最多两轮工具选择，正文校验失败可再请求一次修改。报告准备和 Word 渲染默认允许等待 90 秒，可通过 `REPORT_MCP_WORK_TIMEOUT_SECONDS` 调整，最高 120 秒。工坊 MCP 的普通调用保持原有超时，分块下载另有总时限。快照过期或试验阶段、模板、曲线变化时重新预览并确认。

新任务完全不使用 `REPORT_SERVICE_BASE_URL`。老任务仍保留；老任务 Word 的字节原先只在报告服务存储中，如需查询远端旧任务状态或下载旧文件，保留该变量并使原服务和文件可达。关闭旧 HTTP 服务不影响新报告，但不能用它取回未迁移的旧文件。

### 污染测试记录联调

- 报告页通过 `get_experiment_context` 读取 `data.contamination_readiness`，包含 `ready`（布尔值）、`provider`（`internal` 为我方提供，`product` 为产品测试方提供）和 `issues`（具体缺项字符串数组）。缺少此字段、未确认或记录缺项时，LM_web 禁止开始编制。
- LM_web 仅传试验编号和模板等编制参数。`prepare_report` 和 `start_report_preview` 必须支持省略 `contamination`，由 MCP 按试验编号查最新已确认的采集记录并纳入快照。记录缺项或失效时返回 `CONTAMINATION_INCOMPLETE`。
- 完整报告的 `preview.contamination` 必须包含 `provider` 和 `conclusion`。我方提供时同时返回现有 `measurements` 和 `images`，图片为 `media_type`、`content_base64` 和可选 `caption`，仅支持 PNG/JPEG。产品测试方提供时返回总结即可。逐节预览中污染测试小节须正常返回。图片和曲线需控制合计大小，整包 MCP 响应上限仍为 4 MiB。

### 逐节预览与异常补录的联调契约

报告 MCP 已有的逐节接口为 `start_report_preparation`、`get_report_preparation`、`update_report_section` 和 `review_report_anomaly`。对已接入试验报告助手的 MCP，LM_web 在生成预览时自动检测这些接口并优先使用。接口只在报告任务流程中调用，编辑和导出仍校验任务归属、快照版本、MCP 共享范围和连接状态。

- `get_report_preparation` 返回 `needs_review` 时停止自动查询，任务停在「待补充」。根据 `issues.entries` 展示问题卡。用户填写问题、原因和对策后，调用 `update_report_section`，传入 `snapshot_id`、`version`、`section_id: "issues"` 和 `changes: {"issue_id":"…","problem":"…","cause":"…","countermeasure":"…"}`。
- 普通小节编辑根据 MCP 返回的 `editable_fields` 开放。概述须保留试验名称、起止日期和地点。总结返回可编辑的总结正文（`editable_text`）以及自动判定句（`fixed_text`）。编辑文本使用 `changes: {"text":"…"}`，旧版备注接口仍受支持。真空读数另用 `review_report_anomaly`，采集记录及自动判定在预览里只读。
- 保存后后端重新读取完整预览，更新真空度、问题及对策等小节。只有当前快照返回 `export_ready: true` 时才能确认导出，渲染请求使用后端保存的 `snapshot_id` 和最新 `version`。

以下为兼容早期联调的接口。

报告 MCP 发布以下三个工具后，在工坊「测试连接并加载工具」，将三个工具全部设为「允许工作区调用」。LM_web 用新工具替换本次任务的整份预览流程。尚未提供这些工具的服务沿用整份预览。逐节流程中的正式正文和数值由 MCP 直接返回，LM_web 不让模型改写这些内容。

| 工具 | 参数 | 返回 |
| --- | --- | --- |
| `start_report_preview` | `request_id`、`experiment_code`、`template_id` | `data.preview_id`，供后续查询。服务按 `request_id` 去重。 |
| `get_report_preview` | `preview_id` | 下方定义的完整当前状态，包含已完成的各节内容。 |
| `update_report_preview` | `snapshot_id`、`snapshot_version`、`section_id`，以及 `text` 或 `anomaly` | 校验、重算并返回最新状态。修改成功后版本递增。 |
| `render_report_document` | `snapshot_id`、`snapshot_version` | 导出指定已确认版本，继续返回 Word 文件元数据。 |

响应沿用 `ok/data/trace_id/error`。同一任务各次调用的 `trace_id` 保持一致。标识 `preview_id` 和 `snapshot_id` 沿用 64 位小写十六进制字符串，仅由后端使用。

- 当前状态包括 `experiment_code`、`status`（`running` 或 `review`）、`snapshot_version`（从 1 起，每次可见变化递增）、`export_ready`（布尔值）、`sections`、`anomalies` 与 `preview`。进入 `review` 后还需要 `snapshot_id` 和 `expires_in`（正整数秒，最多 3600）。
- `sections` 包含小节的 `section_id`、`status`（`pending`、`running`、`ready`、`needs_review` 或 `skipped`）和可选的 `editable_text`。支持的小节标识为 `overview`、`stages`、`vacuum`、`cryo`、`turntable`、`collimator`、`contamination`、`compliance`、`conclusion`。进入 `review` 时九节都需返回，污染测试小节必须保留。
- `preview` 复用整份预览结构。编制中可以只包含当前已完成的小节。设备曲线沿用 `charts[section_id].png`（PNG Base64）或 `message`（缺图原因）。每个查询返回当前完整视图，曲线原始字节合计上限保持 1 MiB。
- `anomalies` 包含 `anomaly_id`、`section_id`、`status`（`pending` 或 `resolved`）、`blocks_export`、`point`、`started_at`、`ended_at`、`before_value`、`after_value`、`ratio`、`metric_label`、`unit`。补录参数 `anomaly` 包含 `anomaly_id`、`explanation`、十进制或科学计数法字符串 `actual_value`、`basis`。重算后可回显 `explanation`、`actual_value`、`basis`。
- 更新必须校验快照版本，`INVALID_INPUT` 代表校验失败且未写入任何修改。过期或旧版本返回 `STALE_SNAPSHOT`。MCP 保留原始记录和自动统计，重算后返回更新的小节、符合性和总结。存在待核实且阻断导出的异常时，MCP 应拒绝任何入口的正式 Word 导出。

## 复测

配置 `CREDIT_TEST_DB_URL`、`CREDIT_TEST_DB_USER`、`CREDIT_TEST_DB_PASSWORD` 连接测试 PostgreSQL，在 backend 执行：

```powershell
mvn -Dtest=ReportSkillIntegrationTest,WorkshopIntegrationTest test
```

集成测试使用回环 Mock MCP 与 Mock OpenAI 兼容模型，MCP 新任务链路没有配置旧 HTTP 基址。关闭旧报告 HTTP 服务，配置新版 MCP 和支持工具调用的模型，再从聊天执行。用同一 trace ID 核对 MCP 日志里的设备分析、符合性和渲染结果，并打开 Word 核对内容。Mock 成功不代表真实 MCP、模型或报告数据已联调。

本机也可先启动新版 Python MCP 的模拟数据模式，设置 `TEST_PYTHON_REPORT_MCP_URL` 为测试端点，按需设置 `TEST_PYTHON_REPORT_MCP_TOKEN`，再从 backend 执行 `mvn -Dtest=PythonReportMcpSmokeTest test`。此测试使用 LM_web 的实际 Java MCP 客户端，不调用模型，也不读取生产试验数据。
