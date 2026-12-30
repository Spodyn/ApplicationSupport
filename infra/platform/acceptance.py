#!/usr/bin/env python3
"""Uses one environment without a pause while the owner updates it, and reports every failed request.

  acceptance.py --state DIR SLUG        then press Update (or Return) in the console within two minutes

It signs in as a separate test administrator, reads and writes through the entrance like a browser, keeps asking for a
file of the version it opened, and checks at the end that the session survived and every acknowledged write is there.
"""
import argparse
import http.cookiejar
import json
from pathlib import Path
import re
import secrets
import sys
import threading
import time
import urllib.error
import urllib.request

from agent import Agent


class Visitor:
    def __init__(self, base):
        self.base = base
        self.cookies = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cookies))

    def send(self, method, path, body=None):
        headers = {"Content-Type": "application/json"}
        token = next((cookie.value for cookie in self.cookies if cookie.name == "XSRF-TOKEN"), None)
        if token:
            headers["X-XSRF-TOKEN"] = token
        request = urllib.request.Request(self.base + path, method=method, headers=headers,
                                         data=None if body is None else json.dumps(body).encode())
        try:
            with self.opener.open(request, timeout=20) as response:
                return response.status, response.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode("utf-8", "replace")
        except OSError as error:
            return 0, type(error).__name__


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("slug")
    arguments = parser.parse_args()
    environment = Agent(arguments.state.resolve()).environment(arguments.slug)
    before = environment.load()
    base = f"http://127.0.0.1:{before['port']}"
    email = "acceptance@example.test"
    password = secrets.token_urlsafe(24)
    invited = environment.request(before["active"], "/api/v1/provisioning/admins", {"email": email, "fullName": "Acceptance"})
    visitor = Visitor(base)
    visitor.send("GET", "/api/v1/auth/me")
    if environment_known(visitor, email, password, invited["token"]) != 200:
        sys.exit("The test administrator could not sign in; an earlier run already activated it.")
    asset = re.search(r'/_next/static/[^"]+\.js', visitor.send("GET", "/login")[1]).group()

    failures, counts, slowest, stop, acknowledged = [], {}, {}, threading.Event(), []

    def repeat(name, call, expected):
        while not stop.is_set():
            started = time.monotonic()
            status, body = call()
            took = time.monotonic() - started
            counts[name] = counts.get(name, 0) + 1
            slowest[name] = max(slowest.get(name, 0), took)
            if status not in expected:
                failures.append((round(time.time() - origin, 1), name, status, body[:120]))
            time.sleep(0.5 if name == "write" else 0.1)

    def write():
        text = f"note {len(acknowledged)}"
        status, body = visitor.send("POST", "/api/v1/saved-replies", {"name": f"Test {time.time_ns()}", "body": text, "scope": "PERSONAL"})
        if status in (200, 201):
            acknowledged.append(json.loads(body)["id"])
        return status, body

    origin = time.time()
    calls = [("page", lambda: visitor.send("GET", "/login"), {200}), ("session", lambda: visitor.send("GET", "/api/v1/auth/me"), {200}),
             ("cases", lambda: visitor.send("GET", "/api/v1/cases"), {200}), ("write", write, {200, 201}),
             ("old file", lambda: visitor.send("GET", asset), {200})]
    threads = [threading.Thread(target=repeat, args=call, daemon=True) for call in calls]
    for thread in threads:
        thread.start()
    print("In use; press Update now.", flush=True)
    limit = time.monotonic() + 300
    while environment.load()["release"] == before["release"] and time.monotonic() < limit:
        time.sleep(1)
    changed = environment.load()["release"]
    time.sleep(25)  # the previous version closes and hands over background work in this time
    stop.set()
    for thread in threads:
        thread.join(25)
    kept = {entry["id"] for entry in json.loads(visitor.send("GET", "/api/v1/saved-replies")[1])["replies"]} if acknowledged else set()
    print(json.dumps({"from": before["release"], "to": changed, "requests": counts, "slowestSeconds": {name: round(value, 2) for name, value in slowest.items()},
                      "failures": failures[:20], "failed": len(failures), "writes": len(acknowledged), "lostWrites": len(set(acknowledged) - kept)}, indent=2))
    sys.exit(0 if changed != before["release"] and not failures and set(acknowledged) <= kept else 1)


def environment_known(visitor, email, password, token):
    visitor.send("POST", "/api/v1/auth/credentials/complete", {"token": token, "password": password})
    return visitor.send("POST", "/api/v1/auth/login", {"email": email, "password": password})[0]


if __name__ == "__main__":
    main()
