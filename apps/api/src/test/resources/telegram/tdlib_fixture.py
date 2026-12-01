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
file_directory = None
document = {
    "id": 504, "chat_id": 700, "date": 1700000000, "sender_id": {"@type": "messageSenderUser", "user_id": 700},
    "content": {"@type": "messageDocument", "document": {"file_name": "sample.txt", "mime_type": "text/plain",
                 "document": {"id": 801, "remote": {"unique_id": "synthetic-provider-file"}}},
                "caption": {"text": "synthetic document"}},
}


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
                if update["kind"] == "finishCode":
                    reply = session / "pending-code"
                    emit("ok", **{"@extra": reply.read_text(encoding="ascii")})
                    reply.unlink()
                    authorization("authorizationStateWaitPassword")
                else:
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
        file_directory = Path(request["files_directory"])
        (session / "application-id").write_text(str(request["api_id"]), encoding="ascii")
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
    elif name == "setAuthenticationPhoneNumber":
        emit("ok", **extra)
        authorization("authorizationStateWaitCode", code_info={
            "type": {"@type": "authenticationCodeTypeTelegramMessage", "length": 5},
            "next_type": {"@type": "authenticationCodeTypeSms", "length": 5}, "timeout": 0,
        })
    elif name == "checkAuthenticationCode":
        # A controlled test event releases the pending reply without a timing dependency.
        if request["code"] == "12345":
            (session / "pending-code").write_text(extra["@extra"], encoding="ascii")
        else:
            emit("error", code=400, message="PHONE_CODE_INVALID", **extra)
    elif name == "resendAuthenticationCode":
        emit("ok", **extra)
        authorization("authorizationStateWaitCode", code_info={
            "type": {"@type": "authenticationCodeTypeSms", "length": 5},
        })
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
                    "chat_lists": [],
                    "type": {"@type": "chatTypePrivate", "user_id": 700},
                    "last_message": {"content": "discovery must not save this"},
                })
            emit("ok", **extra)
    elif name == "getChats":
        ids = [700] if request["chat_list"]["@type"] == "chatListMain" else []
        emit("chats", total_count=len(ids), chat_ids=ids, **extra)
    elif name == "getMessage":
        if request["message_id"] == 202:
            emit("message", id=202, chat_id=700, date=1700000000, edit_date=1700000001, is_outgoing=True,
                 content={"@type": "messageDocument", "caption": {"text": "Caption changed in Telegram"},
                          "document": {"file_name": "outgoing.txt", "mime_type": "text/plain",
                                       "document": {"id": 802, "remote": {"unique_id": "synthetic-own-file"}}}}, **extra)
        elif request["message_id"] == 504:
            emit("message", **document, **extra)
        else:
            emit("error", code=404, **extra)
    elif name == "downloadFile":
        assert request["file_id"] == 801
        file_directory.mkdir(parents=True, exist_ok=True)
        target = file_directory / "sample.txt"
        target.write_bytes(b"fixture bytes")
        emit("file", id=801, size=13, local={"path": str(target), "is_downloading_completed": True}, **extra)
    elif name == "deleteFile":
        (file_directory / "sample.txt").unlink(missing_ok=True)
        emit("ok", **extra)
    elif name == "sendMessage":
        content = request["input_message_content"]
        if content["@type"] == "inputMessageDocument":
            assert Path(content["document"]["document"]["path"]).read_bytes() == b"synthetic outbound"
        counter += 1
        pending = {"chat_id": request["chat_id"], "id": counter, "is_outgoing": True}
        emit("message", sending_state={"@type": "messageSendingStatePending"}, **pending, **extra)
        emit("updateMessageSendSucceeded", old_message_id=counter, message={**pending, "id": counter + 100})
    elif name == "logOut":
        reject = session / "reject-logout"
        if reject.exists():
            reject.unlink()
            emit("error", code=429, **extra)
            continue
        (session / "authorized").unlink(missing_ok=True)
        emit("ok", **extra)
        authorization("authorizationStateClosed")
        break
    elif name == "getMessageProperties":
        emit("messageProperties", can_be_edited=True, can_be_deleted_for_all_users=True, **extra)
    elif name == "editMessageText":
        assert request["chat_id"] == 700 and request["message_id"] == 201
        assert request["input_message_content"]["text"]["text"] == "Edited synthetic text"
        emit("ok", **extra)
    elif name == "getOption":
        assert request["name"] == "message_caption_length_max"
        emit("optionValueInteger", value=1024, **extra)
    elif name == "editMessageCaption":
        assert request["chat_id"] == 700 and request["message_id"] == 202
        assert request["caption"]["text"] == "Edited synthetic caption"
        emit("ok", **extra)
    elif name == "deleteMessages":
        assert request["chat_id"] == 700 and request["message_ids"] in ([201], [202]) and request["revoke"]
        emit("ok", **extra)
    else:
        emit("error", code=400, **extra)
closed.set()
