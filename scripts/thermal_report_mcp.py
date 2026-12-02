import argparse
import os
import sys
from pathlib import Path
from typing import Literal
from uuid import uuid4


def create_server(project: Path):
    project = project.resolve(strict=True)
    if not (project / 'mcp_server' / 'tools.py').is_file():
        raise ValueError('请指定 thermal-report-assistant 项目目录')
    os.environ['APP_MODE'] = 'mock'
    sys.path.insert(0, str(project))

    from fastmcp import FastMCP
    from app.contamination import calculate_contamination as calculate
    from app.data_sources import MockDataSource
    from app.templates import list_templates
    from mcp_server.tools import ReportTools

    source = MockDataSource()
    tools = ReportTools(source)
    server = FastMCP('thermal-report-demo')

    def trace():
        return f'WORKSHOP-DEMO-{uuid4().hex}'

    @server.tool()
    def list_experiments() -> dict:
        """列出模拟试验编号及时间。"""
        return {**tools.list_experiments(), 'data_mode': 'mock'}

    @server.tool()
    def get_experiment_context(experiment_code: str) -> dict:
        """按模拟试验编号读取试验信息与阶段。"""
        return {**tools.get_experiment_context(experiment_code, trace()), 'data_mode': 'mock'}

    @server.tool()
    def check_report_data_quality(experiment_code: str) -> dict:
        """检查指定模拟试验的数据可用性。"""
        trace_id = trace()
        context = tools.get_experiment_context(experiment_code, trace_id)['data']
        return {**tools.check_report_data_quality(context, trace_id), 'data_mode': 'mock'}

    @server.tool()
    def analyze_device(experiment_code: str, kind: Literal['vacuum', 'cryo', 'turntable', 'collimator']) -> dict:
        """分析模拟设备数据，仅返回统计，不提供服务器文件路径。"""
        source.get_context(experiment_code)
        return {'ok': True, 'data_mode': 'mock', 'data': {'metrics': source.metrics[kind]}}

    @server.tool()
    def evaluate_compliance(experiment_code: str) -> dict:
        """按模拟指标演练判定；结果不可用于正式验收。"""
        source.get_context(experiment_code)
        analyses = {kind: {'data': {'metrics': metrics}} for kind, metrics in source.metrics.items()}
        return {**tools.evaluate_compliance(analyses, trace()), 'data_mode': 'mock'}

    @server.tool()
    def calculate_contamination(record: dict) -> dict:
        """据实填入污染检测记录。试点请使用模拟输入。"""
        return {'ok': True, 'data_mode': 'mock', 'data': calculate(record)}

    @server.tool()
    def list_report_templates() -> dict:
        """列出报告项目维护的模板编号和占位符。"""
        fields = ('id', 'name', 'sha256', 'placeholders')
        return {'ok': True, 'data_mode': 'mock', 'data': [
            {key: item[key] for key in fields if key in item} for item in list_templates()
        ]}

    return server


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='试验报告工坊模拟接入')
    parser.add_argument('--project', type=Path, required=True)
    parser.add_argument('--port', type=int, default=3333)
    args = parser.parse_args()
    create_server(args.project).run(transport='http', host='127.0.0.1', port=args.port, path='/mcp')
