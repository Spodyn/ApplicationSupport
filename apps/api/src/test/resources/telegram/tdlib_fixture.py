"""Synthetic TDLib server process. It never uses the network."""
import json
from pathlib import Path
import sys
import threading

session = Path(sys.argv[2])
session.mkdir(parents=True, exist_ok=True)
lock = threading.Lock()
closed = threading.Event()
counter = 100
loaded = set()


def emit(kind, **fields):
    with lock:
        print(json.dumps({"@type": kind, **fields}), flush=True)


def authorization(state, **fields):
    emit("updateAuthorizationState", authorization_state={"@type": state, **fields})


def consume_events():
    while not closed.wait(0.03):
        file = session / "events.json"
        if file.is_file():
            pending = session / "claimed.json"
            file.rename(pending)
            updates = json.loads(pending.read_text(encoding="utf-8"))
            pending.unlink()
            for update in updates:
                emit(**update)


def ready():
    authorization("authorizationStateReady")
    emit("updateConnectionState", state={"@type": "connectionStateReady"})


threading.Thread(target=consume_events, daemon=True).start()
authorization("authorizationStateWaitTdlibParameters")
for line in sys.stdin:
    request = json.loads(line)
    name = request["@type"]
    extra = {"@extra": request["@extra"]}
    if name == "setTdlibParameters":
        assert request["use_test_dc"]
        for flag in ("use_message_database", "use_chat_info_database", "use_file_database", "use_secret_chats"):
            assert request[flag] is False
        emit("ok", **extra)
        if (session / "authorized").exists():
            ready()
        else:
            authorization("authorizationStateWaitPhoneNumber")
    elif name == "requestQrCodeAuthentication":
        emit("ok", **extra)
        authorization("authorizationStateWaitOtherDeviceConfirmation", link="tg://login?token=synthetic-fixture")
        authorization("authorizationStateWaitPassword")
    elif name == "checkAuthenticationPassword":
        assert request["password"] == "synthetic-passphrase"
        (session / "authorized").touch()
        emit("ok", **extra)
        ready()
    elif name == "getMe":
        emit("user", id=901, **extra)
    elif name == "loadChats":
        kind = request["chat_list"]["@type"]
        if kind in loaded:
            emit("error", code=404, **extra)
        else:
            loaded.add(kind)
            if kind == "chatListMain":
                emit("updateNewChat", chat={
                    "id": 700, "title": "Synthetic support",
                    "chat_lists": [{"@type": kind}],
                    "type": {"@type": "chatTypePrivate", "user_id": 700},
                    "last_message": {"content": "discovery must not save this"},
                })
            emit("ok", **extra)
    elif name == "sendMessage":
        counter += 1
        pending = {"chat_id": request["chat_id"], "id": counter, "is_outgoing": True}
        emit("message", sending_state={"@type": "messageSendingStatePending"}, **pending, **extra)
        emit("updateMessageSendSucceeded", old_message_id=counter, message={**pending, "id": counter + 100})
    elif name == "logOut":
        (session / "authorized").unlink(missing_ok=True)
        emit("ok", **extra)
        authorization("authorizationStateClosed")
        break
    elif name == "getMessageProperties":
        emit("messageProperties", can_be_edited=True, can_be_deleted_for_all_users=True, **extra)
    elif name in ("deleteMessages", "editMessageText"):
        emit("ok", **extra)
    else:
        emit("error", code=400, **extra)
closed.set()
