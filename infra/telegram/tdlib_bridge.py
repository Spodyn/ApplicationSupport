"""Run one official TDLib client over private inherited stdio."""
import ctypes
import fcntl
import json
import os
from pathlib import Path
import selectors
import sys


def main():
    os.umask(0o077)
    directory = Path(sys.argv[2])
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    if directory.is_symlink() or directory.stat().st_uid != os.getuid() or directory.stat().st_mode & 0o077:
        raise RuntimeError("Invalid TDLib session directory")
    with (directory / "worker.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        run_client(sys.argv[1])


def run_client(library):
    td = ctypes.CDLL(library)
    td.td_create_client_id.restype = ctypes.c_int
    td.td_receive.argtypes = [ctypes.c_double]
    td.td_receive.restype = ctypes.c_char_p
    td.td_send.argtypes = [ctypes.c_int, ctypes.c_char_p]
    td.td_execute.argtypes = [ctypes.c_char_p]
    td.td_execute.restype = ctypes.c_char_p
    # Native errors and requests can contain personal data.
    td.td_execute(b'{"@type":"setLogStream","log_stream":{"@type":"logStreamEmpty"}}')
    td.td_execute(b'{"@type":"setLogVerbosityLevel","new_verbosity_level":0}')
    client = td.td_create_client_id()
    td.td_send(client, b'{"@type":"getAuthorizationState"}')
    disconnection = False
    pending = b""
    with selectors.DefaultSelector() as selector:
        selector.register(sys.stdin.fileno(), selectors.EVENT_READ)
        while True:
            if not disconnection and selector.select(timeout=0):
                chunk = os.read(sys.stdin.fileno(), 65536)
                if not chunk:
                    disconnection = True
                    td.td_send(client, b'{"@type":"close"}')
                else:
                    pending += chunk
                    while b"\n" in pending:
                        request, pending = pending.split(b"\n", 1)
                        td.td_send(client, request)
                    if len(pending) > 1024 * 1024:
                        raise RuntimeError("TDLib command is too large")
            raw = td.td_receive(0.1)
            if raw is None:
                continue
            response = json.loads(raw)
            kind = response.get("@type")
            authorization = response.get("authorization_state", {}).get("@type")
            # A dialog can contain last-message and draft bodies even during discovery.
            if kind == "updateNewChat":
                chat = response["chat"]
                response["chat"] = {key: chat[key] for key in
                                    ("id", "type", "title", "chat_lists", "positions",
                                     "message_auto_delete_time", "has_protected_content") if key in chat}
            if kind == "updateChatLastMessage":
                response.pop("last_message", None)
            if kind == "updateUser":
                user = response["user"]
                response["user"] = {key: user[key] for key in ("id", "first_name", "last_name", "type") if key in user}
            if kind == "updateSupergroup":
                group = response["supergroup"]
                response["supergroup"] = {key: group[key] for key in
                                           ("id", "status", "is_forum", "is_channel", "is_broadcast_group",
                                             "is_direct_messages_group") if key in group}
            if "@extra" in response or kind in {
                "updateAuthorizationState", "updateConnectionState", "updateNewChat", "updateChatTitle",
                "updateChatAddedToList", "updateChatRemovedFromList", "updateChatPosition", "updateChatLastMessage", "updateChatMessageAutoDeleteTime",
                "updateChatHasProtectedContent", "updateSupergroup", "updateBasicGroup", "updateUser", "updateNewMessage",
                "updateMessageEdited", "updateDeleteMessages", "updateMessageSendSucceeded", "updateMessageSendFailed",
            }:
                if not disconnection:
                    try:
                        print(json.dumps(response, ensure_ascii=True, separators=(",", ":")), flush=True)
                    except BrokenPipeError:
                        disconnection = True
                        td.td_send(client, b'{"@type":"close"}')
            if authorization == "authorizationStateClosed":
                return


if __name__ == "__main__":
    try:
        main()
    except Exception:
        # Keep exceptions, path names, payloads and native diagnostics out of service logs.
        sys.exit(1)
