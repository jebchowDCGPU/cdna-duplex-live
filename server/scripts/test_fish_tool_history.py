"""Regression: deferred clean assistant/tool history must precede a tool reply."""
from types import SimpleNamespace

from vllm_omni.core.sched.hybrid_checkpoint import CHECKPOINT_RESTORE_TAG_KEY
from vllm_omni.model_executor.models.fish_realtime.duplex.plugin import (
    FishRealtimeDuplexAction,
    FishRealtimeDuplexPlugin,
)


def test_tool_reply_drains_deferred_tool_call_history():
    plugin = FishRealtimeDuplexPlugin(lambda *args, **kwargs: "")
    state = plugin.create_session_state()
    fence = SimpleNamespace(session_id="tool-history-regression", turn_id=0, epoch=0)
    plugin._fish_data_plane.bind_session_state(fence.session_id, state)
    state._system_prompt_sent = True
    tool_xml = "<tool_call>\n<function=python_sandbox>\n<parameter=code>\nprint(91)\n</parameter>\n</function>\n</tool_call>"
    history = f"<|im_start|>assistant\n{tool_xml}<|im_end|>\n"
    state._pending_post_turn_actions.append(
        FishRealtimeDuplexAction(
            kind="strip_think_history",
            epoch=0,
            checkpoint_directives={CHECKPOINT_RESTORE_TAG_KEY: "turn"},
            history_text=history,
        )
    )
    runtime = plugin.runtime_config_for_function_output(
        None,
        {"instructions": "Reply concisely."},
        {"call_id": "call_history91", "output": '{"stdout":"91\\n","ok":true}'},
    )
    plan = plugin.plan_append(
        request_id="tool-history-response",
        fence=fence,
        session_config={"conversation": []},
        runtime_config=runtime,
        seq=1,
        turn_seq=0,
        payload={"type": "conversation"},
        final=True,
        sampling_params=None,
    )
    expected = (
        history
        + '<|im_start|>user\n<tool_response>\n{"stdout":"91\\n","ok":true}\n</tool_response><|im_end|>\n'
        + "<|im_start|>assistant\n<think>\n"
    )
    assert plan.prompt["prompt"] == expected, repr(plan.prompt["prompt"])
    assert plan.prompt["model_intermediate_buffer"][CHECKPOINT_RESTORE_TAG_KEY] == "turn"
    assert not state._pending_post_turn_actions


def test_tool_reply_recovers_xml_before_delayed_history_action_arrives():
    plugin = FishRealtimeDuplexPlugin(lambda *args, **kwargs: "")
    state = plugin.create_session_state()
    fence = SimpleNamespace(session_id="late-history-regression", turn_id=0, epoch=0)
    plugin._fish_data_plane.bind_session_state(fence.session_id, state)
    state._system_prompt_sent = True
    state._pending_post_turn_actions.clear()
    xml = "<tool_call>\n<function=web_fetch>\n<parameter=url>\nhttps://en.wikipedia.org/wiki/Artificial_intelligence\n</parameter>\n</function>\n</tool_call>"
    plugin.parse_function_call({"call_id": "call_late_wiki", "tool_call": xml})
    runtime = plugin.runtime_config_for_function_output(
        None,
        {"instructions": "Reply concisely."},
        {"call_id": "call_late_wiki", "output": '{"title":"Artificial intelligence","ok":true}'},
    )
    plan = plugin.plan_append(
        request_id="late-history-response",
        fence=fence,
        session_config={"conversation": []},
        runtime_config=runtime,
        seq=1,
        turn_seq=0,
        payload={"type": "conversation"},
        final=True,
        sampling_params=None,
    )
    prompt = plan.prompt["prompt"]
    assert prompt.startswith(f"<|im_start|>assistant\n{xml}<|im_end|>\n<|im_start|>user\n<tool_response>"), repr(prompt)
    assert prompt.count(xml) == 1, repr(prompt)


if __name__ == "__main__":
    test_tool_reply_drains_deferred_tool_call_history()
    test_tool_reply_recovers_xml_before_delayed_history_action_arrives()
    print("TOOL_HISTORY_REGRESSION_PASSED")
