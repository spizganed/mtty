#!/usr/bin/env python3
"""Minimal standalone mock ACP stdio server for repeatable mtty README/docs screenshots.

Usage: point a temporary ACP harness at `python3 tools/mock-acp.py`.
Zero app/daemon changes, zero private data, emits one scripted showcase turn with:
thinking, Read (ok), Bash (failed), Bash (running w/ timeout), Markdown code + table, and reply.
"""
import json
import sys
import time

def send(obj):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()

def notify(session_id, update):
    send({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": session_id, "update": update}})

def main():
    session_id = "demo-session"
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        msg = json.loads(line)
        mid = msg.get("id")
        method = msg.get("method", "")
        if method == "initialize":
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "protocolVersion": 1,
                "agentCapabilities": {"loadSession": False},
                "agentInfo": {"name": "mtty-demo", "version": "1.0.0"},
            }})
        elif method == "session/new":
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "sessionId": session_id,
                "models": {"currentModelId": "demo/showcase", "availableModels": [
                    {"modelId": "demo/showcase", "name": "Demo Showcase"},
                ]},
            }})
        elif method == "session/prompt":
            notify(session_id, {"sessionUpdate": "agent_thought_chunk", "content": {"type": "text", "text": "Checking TaskClock.kt, running unit tests, and verifying the build on ARM64."}})
            notify(session_id, {"sessionUpdate": "tool_call", "toolCallId": "t1", "title": "Read", "kind": "read", "status": "in_progress", "rawInput": {"file_path": "TaskClock.kt"}})
            time.sleep(0.15)
            notify(session_id, {"sessionUpdate": "tool_call_update", "toolCallId": "t1", "status": "completed", "content": [{"type": "content", "content": {"type": "text", "text": "compactPair() returns 20/30s, 10s/3m, 1m30s/5m."}}]})
            notify(session_id, {"sessionUpdate": "tool_call", "toolCallId": "t2", "title": "Bash", "kind": "execute", "status": "in_progress", "rawInput": {"command": "./gradlew test --old-flag"}})
            time.sleep(0.15)
            notify(session_id, {"sessionUpdate": "tool_call_update", "toolCallId": "t2", "status": "failed", "content": [{"type": "content", "content": {"type": "text", "text": "Unknown command-line option '--old-flag'."}}]})
            notify(session_id, {"sessionUpdate": "tool_call", "toolCallId": "t3", "title": "Bash", "kind": "execute", "status": "in_progress", "rawInput": {"command": "bash ./gradlew :app:testDebugUnitTest", "timeout": "30000"}})
            notify(session_id, {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": (
                "Found the issue — dropped `--old-flag` and compacted the timer pill.\n\n"
                "```kotlin\n"
                "if (t < 60 && e < 60) \"$e/${t}s\"\n"
                "else \"${shortDur(e)}/${shortDur(t)}\"\n"
                "```\n\n"
                "| Elapsed | Total | Output |\n"
                "| --- | --- | --- |\n"
                "| 20 s | 30 s | `20/30s` |\n"
                "| 90 s | 5 min | `1m30s/5m` |\n"
            )}})
            send({"jsonrpc": "2.0", "id": mid, "result": {"stopReason": "end_turn"}})
        elif mid is not None:
            send({"jsonrpc": "2.0", "id": mid, "result": {}})

if __name__ == "__main__":
    main()
