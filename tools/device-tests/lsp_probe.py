"""Asks a language server for the suggestions at one place in a file, without the app.

    lsp_probe.py <file> <offset> <language id> <expected> <server command...>
"""
import json
import os
import subprocess
import sys
import threading
import time

path, offset, language, expected = os.path.abspath(sys.argv[1]), int(sys.argv[2]), sys.argv[3], sys.argv[4]
text = open(path).read()
before = text[:offset]
uri, root = "file://" + path, "file://" + os.getcwd()
server = subprocess.Popen(sys.argv[5:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
answers = {}
settings = json.loads(os.environ.get("LSP_SETTINGS") or "{}")


def send(message):
    data = json.dumps({"jsonrpc": "2.0", **message}).encode()
    server.stdin.write(b"Content-Length: %d\r\n\r\n" % len(data) + data)
    server.stdin.flush()


def listen():
    while True:
        length = 0
        while True:
            line = server.stdout.readline()
            if not line:
                return
            if line.lower().startswith(b"content-length:"):
                length = int(line.split(b":")[1])
            if line == b"\r\n":
                break
        message = json.loads(server.stdout.read(length))
        if "method" in message and "id" in message:
            items = (message.get("params") or {}).get("items") or []
            send({"id": message["id"], "result": [settings.get(i.get("section")) for i in items] if message["method"] == "workspace/configuration" else None})
        elif "id" in message:
            answers[message["id"]] = message


def ask(number, method, params, patience):
    send({"id": number, "method": method, "params": params})
    end = time.time() + patience
    while number not in answers and time.time() < end and server.poll() is None:
        time.sleep(0.1)
    return answers.get(number)


threading.Thread(target=listen, daemon=True).start()
completion = {"completionItem": {"snippetSupport": True}, "contextSupport": True}
if not ask(1, "initialize", {"processId": os.getpid(), "rootUri": root, "workspaceFolders": [{"uri": root, "name": "work"}],
                             "capabilities": {"workspace": {"workspaceFolders": True, "configuration": bool(settings)}, "textDocument": {"completion": completion}}}, 60):
    sys.exit(f"the server did not start (exit code {server.poll()})")
send({"method": "initialized", "params": {}})
send({"method": "textDocument/didOpen", "params": {"textDocument": {"uri": uri, "languageId": language, "version": 1, "text": text}}})
place = {"line": before.count("\n"), "character": len(before) - before.rfind("\n") - 1}
labels = []
end = time.time() + 120
number = 2
while time.time() < end and server.poll() is None:
    reply = ask(number, "textDocument/completion", {"textDocument": {"uri": uri}, "position": place, "context": {"triggerKind": 1}}, 20)
    number += 1
    result = (reply or {}).get("result") or []
    labels = [i["label"].strip().lstrip("\u2022").strip() for i in (result.get("items", []) if isinstance(result, dict) else result)]
    if any(l.startswith(e) for e in expected.split("|") for l in labels):
        print("SUGGESTED", expected)
        server.kill()
        sys.exit(0)
    time.sleep(2)
code = server.poll()
server.kill()
sys.exit(f"no {expected} among {len(labels)} suggestions {labels[:8]} (exit code {code})")
