#!/usr/bin/env python3
"""
Fallback OpenCode-compatible CLI runner for architectures (such as linux/riscv64)
where prebuilt upstream Bun single-file binaries are not yet published.

Honors the exact same CLI flags (`--version`, `run --pure --auto --format json -m ...`),
`opencode.json` OpenAI-compatible provider config, `.opencode/skills/<slug>/SKILL.md`
discovery, tool-calling loop (`skill`, `bash`, `read`, `write`), and NDJSON event stream.
"""
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.request
import uuid


def now_ms() -> int:
    return int(time.time() * 1000)


def emit(event: dict) -> None:
    sys.stdout.write(json.dumps(event, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def load_provider_config(cwd: pathlib.Path, model_arg: str):
    cfg_path = cwd / "opencode.json"
    cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
    provider_id, model_id = model_arg.split("/", 1) if "/" in model_arg else ("openrouter", model_arg)
    p_cfg = cfg.get("provider", {}).get(provider_id, {}).get("options", {})
    base_url = p_cfg.get("baseURL", "").rstrip("/")
    api_key = p_cfg.get("apiKey", "")
    return base_url, api_key, model_id


def call_chat(base_url: str, api_key: str, model_id: str, messages: list, tools: list) -> dict:
    payload = json.dumps({
        "model": model_id,
        "stream": False,
        "messages": messages,
        "tools": tools,
    }).encode("utf-8")
    req = urllib.request.Request(
        f"{base_url}/chat/completions",
        data=payload,
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=90) as resp:
        return json.loads(resp.read().decode("utf-8"))


def execute_tool(cwd: pathlib.Path, name: str, args: dict) -> tuple[str, str]:
    cwd_real = cwd.resolve()
    if name == "skill":
        skill_name = str(args.get("name", "")).strip()
        if not skill_name or "/" in skill_name or "\\" in skill_name or skill_name in (".", ".."):
            return "error", f"Skill '{skill_name}' not found"
        skills_root = (cwd_real / ".opencode" / "skills").resolve()
        skill_file = (skills_root / skill_name / "SKILL.md").resolve()
        if not skill_file.is_relative_to(skills_root) or not skill_file.is_file():
            return "error", f"Skill '{skill_name}' not found"
        return "completed", skill_file.read_text(encoding="utf-8", errors="replace")
    if name == "read":
        raw_path = str(args.get("filePath", "")).strip()
        if not raw_path:
            return "error", "File not found or outside workspace"
        target = (cwd_real / raw_path).resolve()
        if not target.is_relative_to(cwd_real) or target == cwd_real or not target.is_file():
            return "error", "File not found or outside workspace"
        return "completed", target.read_text(encoding="utf-8", errors="replace")[:65536]
    if name == "write":
        raw_path = str(args.get("filePath", "")).strip()
        if not raw_path:
            return "error", "Target path outside workspace"
        target = (cwd_real / raw_path).resolve()
        if not target.is_relative_to(cwd_real) or target == cwd_real:
            return "error", "Target path outside workspace"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(str(args.get("content", "")), encoding="utf-8")
        return "completed", "ok"
    if name == "bash":
        cmd = str(args.get("command", ""))
        proc = subprocess.run(
            ["/bin/bash", "-lc", cmd],
            cwd=str(cwd),
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=30,
        )
        out = (proc.stdout or "") + (proc.stderr or "")
        return ("completed" if proc.returncode == 0 else "error"), out[:65536]
    return "error", f"Unsupported tool: {name}"


def main() -> int:
    argv = sys.argv[1:]
    if not argv or "--version" in argv or "-v" in argv:
        print("1.19.6-shim")
        return 0
    if argv[0] != "run":
        sys.stderr.write("Unsupported command\n")
        return 2

    model_arg = ""
    cwd = pathlib.Path.cwd()
    prompt_parts = []
    idx = 1
    while idx < len(argv):
        tok = argv[idx]
        if tok in ("-m", "--model") and idx + 1 < len(argv):
            model_arg = argv[idx + 1]
            idx += 2
        elif tok == "--dir" and idx + 1 < len(argv):
            cwd = pathlib.Path(argv[idx + 1])
            idx += 2
        elif tok in ("--format", "--log-level", "--agent", "--title", "--variant", "--port") and idx + 1 < len(argv):
            idx += 2
        elif tok.startswith("-"):
            idx += 1
        else:
            prompt_parts.append(tok)
            idx += 1

    prompt = " ".join(prompt_parts).strip()
    base_url, api_key, model_id = load_provider_config(cwd, model_arg)
    session_id = "ses_" + uuid.uuid4().hex[:16]

    tools = [
        {
            "type": "function",
            "function": {
                "name": "skill",
                "description": "Load a project skill SKILL.md by name",
                "parameters": {
                    "type": "object",
                    "properties": {"name": {"type": "string"}},
                    "required": ["name"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "bash",
                "description": "Execute a shell command in workspace",
                "parameters": {
                    "type": "object",
                    "properties": {"command": {"type": "string"}},
                    "required": ["command"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "read",
                "description": "Read a file in workspace",
                "parameters": {
                    "type": "object",
                    "properties": {"filePath": {"type": "string"}},
                    "required": ["filePath"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "write",
                "description": "Write a file in workspace",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "filePath": {"type": "string"},
                        "content": {"type": "string"},
                    },
                    "required": ["filePath", "content"],
                },
            },
        },
    ]

    messages = [{"role": "user", "content": prompt}]
    for _ in range(8):
        msg_id = "msg_" + uuid.uuid4().hex[:12]
        emit({"type": "step_start", "timestamp": now_ms(), "sessionID": session_id, "part": {"type": "step-start", "messageID": msg_id}})
        resp = call_chat(base_url, api_key, model_id, messages, tools)
        choice = (resp.get("choices") or [{}])[0]
        msg = choice.get("message") or {}
        tool_calls = msg.get("tool_calls") or []
        if tool_calls:
            messages.append(msg)
            for tc in tool_calls:
                fn = tc.get("function") or {}
                t_name = fn.get("name", "")
                try:
                    t_args = json.loads(fn.get("arguments") or "{}")
                except ValueError:
                    t_args = {}
                t0 = now_ms()
                status, output = execute_tool(cwd, t_name, t_args)
                t1 = now_ms()
                state = {"status": status, "input": t_args, "time": {"start": t0, "end": t1}}
                if status == "completed":
                    state["output"] = output
                else:
                    state["error"] = output
                emit({
                    "type": "tool_use",
                    "timestamp": t1,
                    "sessionID": session_id,
                    "part": {
                        "type": "tool",
                        "tool": t_name,
                        "callID": tc.get("id", "call_1"),
                        "messageID": msg_id,
                        "state": state,
                    },
                })
                messages.append({
                    "role": "tool",
                    "tool_call_id": tc.get("id", "call_1"),
                    "content": output,
                })
            emit({"type": "step_finish", "timestamp": now_ms(), "sessionID": session_id, "part": {"type": "step-finish", "reason": "tool-calls", "messageID": msg_id}})
            continue

        content = msg.get("content") or ""
        emit({
            "type": "text",
            "timestamp": now_ms(),
            "sessionID": session_id,
            "part": {"type": "text", "text": content, "messageID": msg_id},
        })
        emit({"type": "step_finish", "timestamp": now_ms(), "sessionID": session_id, "part": {"type": "step-finish", "reason": "stop", "messageID": msg_id}})
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
