"""Synthetic personal Teams bridge: logs commands, answers them and emits the lines a test appends to events.jsonl."""
import base64
import json
import pathlib
import sys
import threading
import time

root = pathlib.Path(sys.argv[1])
lock = threading.Lock()
sys.stdin.reconfigure(encoding="utf-8")
sys.stdout.reconfigure(encoding="utf-8")


def emit(value):
    with lock:
        print(json.dumps(value), flush=True)


def events():
    offset = 0
    path = root / "events.jsonl"
    while True:
        lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
        for line in lines[offset:]:
            emit(json.loads(line))
        offset = len(lines)
        time.sleep(0.05)


PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
SESSION = {"refreshToken": "test-only-refresh-token", "tenantId": "t", "mri": "8:live:.cid.support",
           "displayName": "Wsparcie", "endpointId": "e"}
threading.Thread(target=events, daemon=True).start()
for line in sys.stdin:
    command = json.loads(line)
    with (root / "commands.jsonl").open("a", encoding="utf-8") as log:
        log.write(json.dumps(command) + "\n")
    answer = {"id": command["id"], "ok": True}
    name = command["cmd"]
    if name == "login":
        emit({"event": "state", "state": "WAIT_CODE", "code": "ABCD1234", "url": "https://www.microsoft.com/link",
              "expiresAt": "2030-01-01T00:00:00Z"})
    elif name == "connect":
        emit({"event": "state", "state": "READY"})
    elif name == "chats":
        answer["count"] = 2
    elif name == "send":
        text = command["text"]
        if text.startswith("FAIL "):
            answer = {"id": command["id"], "ok": False, "error": text[5:]}
        elif text == "SILENT":
            sys.exit(0)
        elif any(not pathlib.Path(file["path"]).read_bytes().startswith(b"\x89PNG") for file in command.get("files", [])):
            answer = {"id": command["id"], "ok": False, "error": "UPLOAD_FAILED"}
        else:
            answer["messageId"] = "17000000009" + ("88" if command.get("files") else "99")
            answer["messageIds"] = [answer["messageId"]] + (["1700000000989"] if any(not file["type"].startswith("image/") for file in command.get("files", [])) else [])
    elif name == "fetch":
        if "missing" in command["image"]:
            answer = {"id": command["id"], "ok": False, "error": "NOT_FOUND"}
        else:
            pathlib.Path(command["path"]).write_bytes(PNG if "picture" in command["image"] else b"<html>not an image</html>")
    emit(answer)
    if name == "login" and (root / "signed-in").exists():
        account = (root / "signed-in").read_text(encoding="utf-8")
        emit({"event": "session", "session": dict(SESSION, mri=account)})
        emit({"event": "state", "state": "READY"})
