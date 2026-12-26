from pathlib import Path

path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py")
src = path.read_text(encoding="utf-8")

bak = path.with_suffix(".py.bak_pre_tools")
if not bak.exists():
    bak.write_text(src, encoding="utf-8")

assert "_format_tools_system_prompt" not in src, "plugin.py already patched"

# 1. Add import uuid
anchor_imp = "import os\nimport time\n"
assert anchor_imp in src, "anchor import missing"
src = src.replace(anchor_imp, "import os\nimport time\nimport uuid\n", 1)

# 2. Add _format_tools_system_prompt helper matching chat_template.jinja:47-60 verbatim
anchor_re = '_XML_PARAM_RE = re.compile(r"<parameter=([^>\\s]+)>([\\s\\S]*?)</parameter>")\n'
helper = '''_XML_PARAM_RE = re.compile(r"<parameter=([^>\\s]+)>([\\s\\S]*?)</parameter>")


def _format_tools_system_prompt(instructions: str, tools: object, *, tool_choice: object = None) -> str:
    """Format ``session.tools`` + ``instructions`` matching ``chat_template.jinja:47-60`` verbatim."""
    inst = (instructions or "").strip()
    if tool_choice == "none" or not isinstance(tools, list) or not tools:
        return inst
    lines = [
        "# Tools",
        "",
        "You have access to the following functions:",
        "",
        "<tools>",
    ]
    for tool in tools:
        lines.append(json.dumps(tool, ensure_ascii=False))
    lines.extend(
        [
            "</tools>",
            "",
            "If you choose to call a function ONLY reply in the following format with NO suffix:",
            "",
            "<tool_call>",
            "<function=example_function_name>",
            "<parameter=example_parameter_1>",
            "value_1",
            "</parameter>",
            "<parameter=example_parameter_2>",
            "This is the value for the second parameter",
            "that can span",
            "multiple lines",
            "</parameter>",
            "</function>",
            "</tool_call>",
            "",
            "<IMPORTANT>",
            "Reminder:",
            "- Function calls MUST follow the specified format: an inner <function=...></function> block must be nested within <tool_call></tool_call> XML tags",
            "- Required parameters MUST be specified",
            "- You may provide optional reasoning for your function call in natural language BEFORE the function call, but NOT after",
            "- If there is no function call available, answer the question like normal with your current knowledge and do not tell the user about function calls",
            "</IMPORTANT>",
        ]
    )
    tools_block = "\\n".join(lines)
    return f"{tools_block}\\n\\n{inst}" if inst else tools_block
'''
assert anchor_re in src, "anchor regex missing"
src = src.replace(anchor_re, helper, 1)

# 3. Sync realtime_tools & realtime_tool_choice into cfg inside _apply_voice_and_thinking_to_cfg
anchor_think = """        if "enable_thinking" in extra and isinstance(extra["enable_thinking"], bool):
            cfg["enable_thinking"] = bool(extra["enable_thinking"])
        else:
            cfg.setdefault("enable_thinking", default_enable_thinking)"""
new_think = """        if "enable_thinking" in extra and isinstance(extra["enable_thinking"], bool):
            cfg["enable_thinking"] = bool(extra["enable_thinking"])
        else:
            cfg.setdefault("enable_thinking", default_enable_thinking)

        tools = extra.get("realtime_tools")
        if isinstance(tools, list) and tools:
            cfg["realtime_tools"] = list(tools)
        else:
            cfg.pop("realtime_tools", None)
        tool_choice = extra.get("realtime_tool_choice")
        if isinstance(tool_choice, (str, Mapping)):
            cfg["realtime_tool_choice"] = tool_choice
        else:
            cfg.pop("realtime_tool_choice", None)"""
assert anchor_think in src, "anchor enable_thinking missing"
src = src.replace(anchor_think, new_think, 1)

# 4. Inject formatted tools block into system prompt in plan_append
anchor_inst = '        instructions = str(runtime_config.get("instructions") or "").strip()'
new_inst = '''        instructions = _format_tools_system_prompt(
            str(runtime_config.get("instructions") or ""),
            runtime_config.get("realtime_tools"),
            tool_choice=runtime_config.get("realtime_tool_choice"),
        )'''
assert anchor_inst in src, "anchor instructions missing"
src = src.replace(anchor_inst, new_inst, 1)

# 5. Unique call_id generation in parse_function_call (XML & JSON fallback)
anchor_cid_xml = """            return {
                "call_id": "call_0",
                "name": func_name,
                "arguments": json.dumps(parsed_args, ensure_ascii=False),
            }"""
new_cid_xml = """            raw_cid = model_result.get("call_id")
            call_id = str(raw_cid).strip() if isinstance(raw_cid, str) and raw_cid.strip() else f"call_{uuid.uuid4().hex[:12]}"
            return {
                "call_id": call_id,
                "name": func_name,
                "arguments": json.dumps(parsed_args, ensure_ascii=False),
            }"""
assert anchor_cid_xml in src, "anchor call_id xml missing"
src = src.replace(anchor_cid_xml, new_cid_xml, 1)

anchor_cid_json = '            "call_id": str(doc.get("id") or doc.get("call_id") or "call_0"),'
new_cid_json = '            "call_id": str(doc.get("id") or doc.get("call_id") or model_result.get("call_id") or f"call_{uuid.uuid4().hex[:12]}"),'
assert anchor_cid_json in src, "anchor call_id json missing"
src = src.replace(anchor_cid_json, new_cid_json, 1)

path.write_text(src, encoding="utf-8")
print("PATCHED plugin.py")
