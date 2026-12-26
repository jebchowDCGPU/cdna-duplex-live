"""Wait until no process is listening on TCP port 8091."""
import time

PORT_HEX = f"{8091:04X}"
deadline = time.monotonic() + 90
while time.monotonic() < deadline:
    listening = False
    for table in ("/proc/net/tcp", "/proc/net/tcp6"):
        try:
            with open(table, encoding="ascii") as stream:
                for line in stream:
                    fields = line.split()
                    if len(fields) > 3 and fields[1].endswith(f":{PORT_HEX}") and fields[3] == "0A":
                        listening = True
        except FileNotFoundError:
            pass
    if not listening:
        print("TCP 8091 is released", flush=True)
        break
    time.sleep(0.25)
else:
    raise SystemExit("Timed out waiting for TCP 8091 to be released")
