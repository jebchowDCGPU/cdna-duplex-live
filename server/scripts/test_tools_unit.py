import json
from pathlib import Path
from jinja2 import Environment
from vllm_omni.model_executor.models.fish_realtime.duplex.plugin import (
    FishRealtimeDuplexPlugin,
    _format_tools_system_prompt,
)

tools = [
    {
        "type": "function",
        "function": {
            "name": "get_weather",
            "description": "Get current weather for a city",
            "parameters": {
                "type": "object",
                "properties": {"city": {"type": "string"}},
                "required": ["city"],
            },
        },
    }
]

# 1. Exact character-for-character match with chat_template.jinja:45-60
tpl_text = Path("/staging/models/realtime1-mini-thinker-mxfp4-moe/chat_template.jinja").read_text(encoding="utf-8")
env = Environment()
env.filters["tojson"] = lambda v: json.dumps(v, ensure_ascii=False)
rendered = env.from_string(tpl_text).render(
    messages=[{"role": "system", "content": "Be concise."}, {"role": "user", "content": "hi"}],
    tools=tools,
    add_generation_prompt=True,
)
expected_sys = rendered.split("<|im_start|>system\n", 1)[1].split("<|im_end|>\n", 1)[0]
got_sys = _format_tools_system_prompt("Be concise.", tools)
assert got_sys == expected_sys, f"MISMATCH!\nEXPECTED:\n{expected_sys!r}\nGOT:\n{got_sys!r}"
print("OK: byte-for-byte match with chat_template.jinja")

# 2. Empty tools / tool_choice="none" leaves instructions untouched
assert _format_tools_system_prompt("Be concise.", None) == "Be concise."
assert _format_tools_system_prompt("Be concise.", []) == "Be concise."
assert _format_tools_system_prompt("Be concise.", tools, tool_choice="none") == "Be concise."
print("OK: empty tools & tool_choice=none")

# 3. Unique call_id generation across consecutive parses
p = object.__new__(FishRealtimeDuplexPlugin)
xml_call = "<tool_call>\n<function=get_weather>\n<parameter=city>\nHong Kong\n</parameter>\n</function>\n</tool_call>"
c1 = p.parse_function_call({"tool_call": xml_call})
c2 = p.parse_function_call({"tool_call": xml_call})
assert c1 is not None and c2 is not None
assert c1["name"] == "get_weather"
assert json.loads(c1["arguments"]) == {"city": "Hong Kong"}
assert c1["call_id"].startswith("call_") and len(c1["call_id"]) == 17
assert c1["call_id"] != c2["call_id"], f"duplicate call_id: {c1} vs {c2}"
c3 = p.parse_function_call({"tool_call": xml_call, "call_id": "call_custom_9"})
assert c3["call_id"] == "call_custom_9"
print("OK: unique call_ids:", c1["call_id"], c2["call_id"], c3["call_id"])

# 4. JSON fallback also generates unique call_id when omitted
jcall = '<tool_call>{"name": "ping", "arguments": {"n": 2}}</tool_call>'
j1 = p.parse_function_call({"tool_call": jcall})
j2 = p.parse_function_call({"tool_call": jcall})
assert j1["call_id"] != j2["call_id"] and j1["name"] == "ping"
print("OK: JSON fallback unique call_ids:", j1["call_id"], j2["call_id"])
print("ALL_TOOLS_UNIT_TESTS_PASSED")
