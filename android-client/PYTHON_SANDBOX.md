# Python sandbox

## What it is

`python_sandbox` is an on-device tool for the full-duplex agent. It executes short **Python 3.10** scripts supplied by the model or typed manually in **Tools → Python sandbox**.

Use `calculator` for routine arithmetic. Use Python for multi-step calculations, text/JSON parsing, regexes, data shaping, comprehensions, functions/classes, or algorithmic transformations that do not need a remote service.

No package download or cloud Python execution is required.

## Runtime and libraries

Runtime: **Chaquopy 17.2.0**, bundled for `arm64-v8a` and `x86_64`.

Pre-imported basic modules:

| Area | Modules |
|---|---|
| Math/data | `math`, `statistics`, `decimal`, `fractions`, `random`, `operator` |
| Text/data | `json`, `re`, `string`, `textwrap`, `base64`, `hashlib` |
| Sequences | `collections`, `itertools`, `functools`, `heapq`, `bisect` |
| Time/encoding | `datetime`, `time`, `io` |

`json`, `re`, `math`, `statistics`, `random`, `datetime`, `time`, `string`, `textwrap`, `base64`, `hashlib`, `collections`, `itertools`, `functools`, `operator`, `heapq`, `bisect`, `decimal`, `fractions`, `io` are available directly by name.

Helper namespace:

```python
sandbox.dumps(value)        # compact safe JSON
sandbox.loads(text)         # bounded JSON input
sandbox.now()               # UTC ISO timestamp
sandbox.sha256(text)
sandbox.read_text(name)     # simple workspace filename, max 32 KiB
sandbox.write_text(name, text)  # max 16 KiB
```

Convenience aliases `now()` and `sha256(text)` are also available.

## Example

```python
values = [1, 2, 3, 4]
result = {
    "sum": sum(values),
    "mean": statistics.mean(values),
    "timestamp": now(),
}
print(sandbox.dumps(result))
```

The result contains `ok`, `stdout`, `stderr`, `duration_ms`, and error information when applicable. Ask the model to print machine-readable JSON when useful.

## Limits and policy

- Python source is capped at **64 KiB** per request.
- A dedicated Android service process runs the interpreter, not the main Android activity. It shares the application UID because Chaquopy needs SharedPreferences, so this is not an isolated-process security boundary.
- The service has a **10-second watchdog**. An infinite Python loop does not keep the UI or voice transport alive. Independent requests create a fresh binding/process lifecycle.
- Standard-library `resource` limits additionally request **6 CPU seconds** and small file/core limits where supported by the Android runtime. Unsupported resource settings are ignored; watchdog termination remains the outer guard. There is no artificial address-space cap, because Chaquopy's native mappings can make that limit incompatible with Android thread creation.
- `stdout` and `stderr` are bounded at **12,000 characters each**.
- No network: `socket`, `ssl`, `http`, `urllib`, `requests`, `ftplib`, `socketserver`, `webbrowser`, and `asyncio` are not exposed.
- No OS shell or native/process escape: `os`, `subprocess`, `ctypes`, `multiprocessing`, `threading`, `concurrent`, and `asyncio` are not exposed.
- File access is limited to simple workspace filenames through the bounded helpers. `pathlib`, `shutil`, `importlib`, and other environment bridges are excluded.
- Arbitrary Python syntax is allowed within these limits; `eval`/`exec` does not silently turn into arbitrary remote execution.

This is an **application-policy sandbox**, not a guarantee against a deliberately hostile native/CPython exploit or denial-of-service payload. Resource caps, watchdog termination, and module restrictions are defense in depth—not cryptographic containment. Do not execute downloaded scripts you do not trust, and keep sensitive data out of generated code.

## Failure behavior

The tool returns structured failure output rather than pretending a result existed. `response_create_without_input` is unrelated to the sandbox itself; that continuation constraint belongs to the Fish duplex tool-flow layer. Normal tool results are returned with their matching `call_id`.

To use the tool from the full-duplex model, enable `python_sandbox` on the Tools page and start a new call after changing tool settings.

## Verification

The native instrumentation suite checks arithmetic and pre-imported libraries, blocked network imports, CPU termination of an infinite loop, and successful execution in a replacement interpreter process:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.example.omnilive.sandbox.PythonSandboxClientTest"
```

With the Fish server reachable and microphone permission granted, the optional LAN probe replays `python_prompt_16k.wav`, requires an actual model-requested `python_sandbox` call returning `91`, and requires an assistant continuation without protocol errors:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.example.omnilive.LivePythonSandboxProbeTest" "-Pandroid.testInstrumentationRunnerArguments.liveProbe=1"
```
