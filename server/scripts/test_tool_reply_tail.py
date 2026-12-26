"""Regression for a function result arriving while append_tasks is non-empty."""
import asyncio
from types import SimpleNamespace

from vllm_omni.engine.duplex.session.runner import DuplexSessionRunner


class Plugin:
    def has_pending_tool_followup(self, runtime):
        return True

    def prune_tool_followups(self, runtime, *, history_source_ids):
        return None


async def main():
    runner = object.__new__(DuplexSessionRunner)
    runner.session = SimpleNamespace(
        session_id="tail-race",
        runtime_config={"fish_tool_pending": [{"call_id": "call_tail", "output": "real-page"}]},
        active_response_id=None,
        active_request_id=None,
        history_source_ids=lambda: set(),
        capabilities=SimpleNamespace(supports_text_only_turn=True),
        replace_runtime_config=lambda runtime: None,
    )
    runner.model_state = SimpleNamespace()
    runner.tasks = SimpleNamespace(append_tasks=[object()])
    runner.plugin = Plugin()
    waited = 0
    payloads = []

    async def wait_tail():
        nonlocal waited
        waited += 1
        runner.tasks.append_tasks.clear()
        return True

    async def start_append(payload, *, final, precreate_response):
        payloads.append((payload, final, precreate_response))

    runner._wait_for_append_tail = wait_tail
    runner._start_append = start_append
    await runner._start_response_from_committed_audio(event_id="tail-race-create")
    assert waited == 1, "The result must wait for the in-flight append tail"
    assert payloads == [({"type": "conversation"}, True, True)], payloads
    print("TOOL_APPEND_TAIL_REGRESSION_PASSED")


if __name__ == "__main__":
    asyncio.run(main())
