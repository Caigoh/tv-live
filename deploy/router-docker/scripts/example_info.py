"""软路由脚本网关示例：打印环境信息（用于验证 .py 脚本调用链路）"""
import json
import sys

print(json.dumps({
    "source": "mytv-router-agent-script",
    "args": sys.argv[1:],
    "note": "this is a template script, replace with real playlist generators"
}, ensure_ascii=False))
