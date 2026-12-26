import json
from types import SimpleNamespace

from vllm_omni.model_executor.models.fish_realtime.duplex.plugin import FishRealtimeDuplexPlugin

p = FishRealtimeDuplexPlugin(lambda *a, **k: "")
fence = SimpleNamespace(session_id="sess1", turn_id=0, epoch=0)

# 1. capabilities check
caps = p.capabilities(max_sessions=1)
assert caps.supports_text_only_turn is True, caps
print("OK: supports_text_only_turn=True")

# 2. Text-only user turn (Turn 0, before any audio)
plan_txt = p.plan_append(
    request_id="req1",
    fence=fence,
    session_config={
        "conversation": [
            {"role": "user", "content": [{"type": "text", "text": "What is two plus two?"}]}
        ]
    },
    runtime_config={"instructions": "Be concise."},
    seq=0,
    turn_seq=0,
    payload={"type": "conversation", "_native_explicit_reply": True},
    final=True,
    sampling_params=None,
)
pt = plan_txt.prompt["prompt"]
expected_txt = "<|im_start|>system\nBe concise.<|im_end|>\n<|im_start|>user\nWhat is two plus two?<|im_end|>\n<|im_start|>assistant\n<think>\n"
assert pt == expected_txt, f"TXT MISMATCH:\nGOT: {pt!r}\nEXP: {expected_txt!r}"
print("OK: text-only turn prompt exact match")

# 3. Single tool_response roundtrip
rc = {"instructions": "Be concise."}
rc = p.runtime_config_for_function_output(
    None, rc,
    {"call_id": "call_abc123", "name": "get_weather", "arguments": '{"city":"HK"}', "output": '{"temp_c":24}'},
)
assert p.has_pending_tool_followup(rc) is True
plan_tr = p.plan_append(
    request_id="req1",
    fence=fence,
    session_config={"conversation": []},
    runtime_config=rc,
    seq=1,
    turn_seq=0,
    payload={"type": "conversation"},
    final=True,
    sampling_params=None,
)
pt_tr = plan_tr.prompt["prompt"]
expected_tr = "<|im_start|>user\n<tool_response>\n{\"temp_c\":24}\n</tool_response><|im_end|>\n<|im_start|>assistant\n<think>\n"
assert pt_tr == expected_tr, f"TR MISMATCH:\nGOT: {pt_tr!r}\nEXP: {expected_tr!r}"
assert p.has_pending_tool_followup(rc) is False
assert p.prune_tool_followups(rc, history_source_ids=lambda: set()) is not None
print("OK: single tool_response exact match & marked consumed")

# 4. Batch of 2 tool_responses in one turn
rc2 = {}
rc2 = p.runtime_config_for_function_output(None, rc2, {"call_id": "call_1", "output": "res1"})
rc2 = p.runtime_config_for_function_output(None, rc2, {"call_id": "call_2", "output": "res2"})
plan_batch = p.plan_append(
    request_id="req1",
    fence=fence,
    session_config={"conversation": []},
    runtime_config=rc2,
    seq=2,
    turn_seq=0,
    payload={"type": "conversation"},
    final=True,
    sampling_params=None,
)
expected_batch = "<|im_start|>user\n<tool_response>\nres1\n</tool_response>\n<tool_response>\nres2\n</tool_response><|im_end|>\n<|im_start|>assistant\n<think>\n"
assert plan_batch.prompt["prompt"] == expected_batch, repr(plan_batch.prompt["prompt"])
print("OK: batch tool_response exact match")
print("ALL_TOOLRESP_AND_TEXT_UNIT_TESTS_PASSED")
