import asyncio, json, websockets
URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
async def check(label, sess):
    async with websockets.connect(URL) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        for i in range(3):
            try:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=3))
                print(f"[{label} #{i}] type={ev.get('type')} code={ev.get('error',{}).get('code','')} msg={ev.get('error',{}).get('message','')}")
            except asyncio.TimeoutError:
                break
async def main():
    await check("missing_voice", {"modalities": ["audio", "text"], "voice": "nonexistent_xyz"})
    await check("raw_path_blocked", {"modalities": ["audio", "text"], "extra_body": {"ref_audio": "/etc/passwd"}})
    await check("raw_path_top", {"modalities": ["audio", "text"], "ref_audio": "/etc/passwd"})
asyncio.run(main())
