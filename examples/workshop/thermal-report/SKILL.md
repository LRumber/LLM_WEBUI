---
name: thermal-report
description: Discuss and analyze stored thermal vacuum experiments, inspect device statistics, or generate a confirmed Word report in LM_web chat.
---

# 试验报告助手

选中 Skill 后可直接对话，无需先填写 Word 报告表单。

- 查试验、阶段或数据质量时，调用 `list_experiments`、`get_experiment_context` 或 `check_report_data_quality`。无法确定试验编号时，先问用户或列出候选。
- 用 `analyze_device` 分析真空度（`vacuum`）、热沉（`cryo`）、转台（`turntable`）或平行光管（`collimator`）。解释工具返回的统计和告警。平台从真实返回值绘制统计图；统计图不是时序曲线。
- 用户要生成正式 Word 时，提示点击「生成 Word 报告」。用户在卡片中核对试验、阶段、模板和污染测试并明确确认。

## 仅在正式报告工作流中

收到已确认任务后，先调用 `prepare_report`（模型参数为空，平台注入确认信息）。根据可信摘要撰写定性概述和四类设备说明，再调用 `render_report_document`。平台绑定快照和取回文件；数值和判定以 MCP 为准。

发布时关联已批准的报告 MCP，详见[发布说明](references/workshop.md)。
