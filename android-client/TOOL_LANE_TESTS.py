"""Focused lifecycle checks for independent tool state and parsed-call history."""
import json
from types import SimpleNamespace

from vllm_omni.core.sched.hybrid_checkpoint import CHECKPOINT_RESTORE_TAG_KEY
from vllm_omni.model_executor.models.fish_realtime.duplex.output_router import FishRealtimeOutputRouter
from vllm_omni.model_executor.models.fish_realtime.duplex.plugin import FishRealtimeDuplexPlugin, _configured_tool_names


def main() -> None:
    plugin = FishRealtimeDuplexPlugin(lambda *args, **kwargs: "")
    state = plugin.create_session_state()
    raw_a = "<tool_call>\n<function=web_search>\n<parameter=query>OpenAI latest model</parameter>\n</function>\n</tool_call>"
    raw_b = "<tool_call>\n<function=web_search>\n<parameter=query>second source</parameter>\n</function>\n</tool_call>"
    native = plugin.parse_function_call({"tool_call": raw_a, "call_id": "call_native"})
    assert native == {"call_id": "call_native", "name": "web_search", "arguments": '{"query": "OpenAI latest model"}'}, native
    assert plugin.parse_function_call({"tool_call": "<tool_call></tool_call>"}) is None
    state.commit_parsed_tool_history(raw_a)
    state.commit_parsed_tool_history(raw_b)
    state.commit_parsed_tool_history(raw_b)  # No duplicate completion for the same argument block.
    assert len(state._pending_post_turn_actions) == 2
    assert all(action.kind == "strip_think_history" for action in state._pending_post_turn_actions)
    assert all(action.checkpoint_directives[CHECKPOINT_RESTORE_TAG_KEY] == "turn" for action in state._pending_post_turn_actions)
    assert state._pending_post_turn_actions[0].metadata["tool_call_xml"] == raw_a
    assert state._pending_post_turn_actions[1].metadata["tool_call_xml"] == raw_b

    runtime = plugin.note_published_function_call(
        {"instructions": "Use results"}, call_id="call_A", history_len=14, source_id=7
    )
    assert runtime["fish_tool_origins"]["call_A"] == {"history_len": 14, "source_id": 7}
    executing = plugin.runtime_config_for_tool_progress(runtime, call_id="call_A", name="web_search", state="executing")
    assert executing["fish_worker_states"]["call_A"]["state"] == "executing"
    assert plugin.has_pending_tool_followup(executing) is False

    result = plugin.runtime_config_for_function_output(
        None, executing, {"call_id": "call_A", "output": '{"latest":"GPT-5"}'}
    )
    assert "call_A" not in result["fish_worker_states"]
    assert result["fish_tool_pending"][0]["output"] == '{"latest":"GPT-5"}'
    assert plugin.has_pending_tool_followup(result) is True
    tools = [{"type": "function", "function": {"name": "web_search", "parameters": {"type": "object"}}}]
    assert _configured_tool_names(SimpleNamespace(tools=tools, extra_body={})) == {"web_search"}
    assert _configured_tool_names({"extra_body": {"realtime_tools": tools}}) == {"web_search"}

    router = FishRealtimeOutputRouter(starts_in_think=False, direct_tool_names={"web_search"})
    routed_text = ""
    direct_calls = []
    fragments = [
        "I’ll run both searches now.\n<web", "_search>\nquery=\"official Python release notes site:docs.python.org\"\n</web",
        "_search>\n<web_search>\nquery=\"official Kotlin release notes site:github.com JetBrains Kotlin\"\n</web_search>",
    ]
    for fragment in fragments:
        routed = router.feed(fragment)
        routed_text += routed.spoken_delta
        direct_calls.extend(routed.tool_calls)
    flushed = router.feed("", is_final=True)
    routed_text += flushed.spoken_delta
    direct_calls.extend(flushed.tool_calls)
    assert routed_text == "I’ll run both searches now.\n", (routed_text, direct_calls)
    assert len(direct_calls) == 2
    parsed = plugin.parse_function_call({"tool_call": direct_calls[0], "call_id": "call_direct_A"})
    assert parsed["name"] == "web_search"
    assert parsed["call_id"] == "call_direct_A"
    assert json.loads(parsed["arguments"]) == {"query": "official Python release notes site:docs.python.org"}
    parsed_b = plugin.parse_function_call({"tool_call": direct_calls[1], "call_id": "call_direct_B"})
    assert json.loads(parsed_b["arguments"]) == {"query": "official Kotlin release notes site:github.com JetBrains Kotlin"}

    ordinary = FishRealtimeOutputRouter(starts_in_think=False, direct_tool_names={"web_search"})
    html = ordinary.feed("Use <b>bold text</b>, not a tool.", is_final=True)
    assert html.spoken_delta == "Use <b>bold text</b>, not a tool."
    assert not html.tool_calls

    # The original emitted call, not an invented replacement, anchors history.
    state.commit_parsed_tool_history(direct_calls[0])
    assert state._pending_post_turn_actions[-1].metadata["tool_call_xml"] == direct_calls[0]

    # Even if one engine delta contains both completed calls, the projection
    # must publish two call events and two independent history anchors.
    direct_state = plugin.create_session_state()
    direct_state.coordinator.starts_in_think = False
    direct_state.coordinator.output_router.reset(starts_in_think=False)
    direct_state.coordinator.output_router.direct_tool_names = {"web_search"}
    plugin._fish_data_plane._session_states["session"] = direct_state
    request_id = "duplex-s.c2Vzc2lvbg.e.0.r.stage0-turn0"
    combined_raw = "I’ll search now.\n\n" + "\n".join(direct_calls)
    engine_output = SimpleNamespace(
        request_id=request_id,
        stage_id=0,
        outputs=(SimpleNamespace(text=combined_raw, token_ids=[], multimodal_output=None),),
        finished=True,
        is_segment_finished=True,
        multimodal_output=None,
    )
    plan_state = plugin.create_session_state()
    plugin._fish_data_plane._session_states["plan-test"] = plan_state
    plugin.plan_append(
        request_id=request_id,
        fence=SimpleNamespace(session_id="plan-test", epoch=0, turn_id=0),
        session_config={"conversation": [{"role": "user", "content": [{"type": "text", "text": "Search"}]}]},
        runtime_config={"instructions": "", "realtime_tools": tools},
        seq=0,
        turn_seq=0,
        payload={"type": "conversation"},
        final=True,
        sampling_params=None,
    )
    assert plan_state.coordinator.output_router.direct_tool_names == {"web_search"}

    projected = list(plugin.data_plane.project({"data_plane_outputs": [engine_output]}))
    published_calls = [event["tool_call"] for event in projected if event.get("tool_call")]
    assert published_calls == direct_calls, projected
    assert [action.metadata.get("tool_call_xml") for action in direct_state._pending_post_turn_actions] == direct_calls
    assert all(event["text"].strip() == "I’ll search now." for event in projected if event["text"])
    print("TOOL_LANE_LIFECYCLE_PASSED")


if __name__ == "__main__":
    main()
