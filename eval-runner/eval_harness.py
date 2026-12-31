#!/usr/bin/env python3
"""
In-container evaluation harness for SkillHub's isolated Docker OpenCode runner.

Security & isolation invariants:
- Container runs with `--network none`, `--read-only`, `--cap-drop ALL`, `--pids-limit`,
  and non-root UID/GID 10001:10001.
- Zero real upstream LLM API keys enter the container. A local loopback HTTP proxy
  (`127.0.0.1:<random_port>`) guarded by an ephemeral in-RAM bearer token bridges OpenCode
  chat-completion calls over a private framed stdio pipe (`@@SKILLHUB_EVAL@@ <json>`) to
  the host-side controlled LLM gateway.
- Child `opencode` processes execute with `close_fds=True` and separate pipes so untrusted
  Skill scripts cannot read or spoof host protocol frames, and each test case runs inside
  a freshly recreated `/workspace/case-<n>` directory wiped immediately upon completion.
"""
import http.server
import json
import os
import pathlib
import queue
import secrets
import shutil
import subprocess
import sys
import threading
import time
import uuid

FRAME_PREFIX = b"@@SKILLHUB_EVAL@@ "
MAX_PROXY_REQ_BYTES = 4 * 1024 * 1024
MAX_CASE_OUTPUT_CHARS = 65_536
MAX_TRAJECTORY_EVENTS_PER_CASE = 128

PROTO_OUT = sys.stdout.buffer
# Redirect Python stdout to stderr so stray prints never corrupt protocol frames on PROTO_OUT.
sys.stdout = sys.stderr

write_lock = threading.Lock()
pending_lock = threading.Lock()
pending_responses: dict[str, "queue.Queue[dict]"] = {}
abort_event = threading.Event()
active_child_lock = threading.Lock()
active_child: subprocess.Popen | None = None
current_case_id_ref = ["init"]


def emit_frame(payload: dict) -> None:
    encoded = FRAME_PREFIX + json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n"
    with write_lock:
        PROTO_OUT.write(encoded)
        PROTO_OUT.flush()


def emit_log(message: str) -> None:
    emit_frame({"type": "log", "line": message})


def stdin_reader_loop() -> None:
    """Reads raw fd 0 via os.read() to avoid CPython BufferedReader shutdown lock contention."""
    buf = bytearray()
    while not abort_event.is_set():
        try:
            chunk = os.read(0, 8192)
        except OSError:
            break
        if not chunk:
            break
        buf.extend(chunk)
        while True:
            nl = buf.find(b"\n")
            if nl < 0:
                break
            raw_line = bytes(buf[:nl])
            del buf[: nl + 1]
            if raw_line.endswith(b"\r"):
                raw_line = raw_line[:-1]
            if not raw_line.startswith(FRAME_PREFIX):
                continue
            try:
                frame = json.loads(raw_line[len(FRAME_PREFIX):].decode("utf-8", errors="replace"))
            except ValueError:
                continue
            f_type = frame.get("type")
            if f_type == "llm_response":
                req_id = str(frame.get("id", ""))
                with pending_lock:
                    q = pending_responses.get(req_id)
                if q is not None:
                    q.put(frame)
            elif f_type == "abort":
                abort_event.set()
                with active_child_lock:
                    if active_child is not None and active_child.poll() is None:
                        try:
                            active_child.kill()
                        except OSError:
                            pass
                return


def is_internal_title_request(parsed_body: dict) -> bool:
    if parsed_body.get("tools"):
        return False
    for msg in parsed_body.get("messages") or []:
        content = str(msg.get("content") or "").lower()
        if "title" in content and ("generate" in content or "concise" in content or "summary" in content):
            return True
    return False


def build_completion_object(model: str, content: str | None, tool_calls: list | None = None) -> dict:
    message: dict = {"role": "assistant", "content": content}
    finish_reason = "stop"
    if tool_calls:
        message["tool_calls"] = tool_calls
        finish_reason = "tool_calls"
    return {
        "id": "chatcmpl-" + uuid.uuid4().hex[:12],
        "object": "chat.completion",
        "created": int(time.time()),
        "model": model,
        "choices": [
            {
                "index": 0,
                "message": message,
                "finish_reason": finish_reason,
            }
        ],
        "usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
    }


def write_sse_from_completion(wfile, completion: dict) -> None:
    choice = (completion.get("choices") or [{}])[0]
    msg = choice.get("message") or {}
    finish_reason = choice.get("finish_reason") or "stop"
    comp_id = completion.get("id") or ("chatcmpl-" + uuid.uuid4().hex[:10])
    model = completion.get("model") or "eval-model"
    created = completion.get("created") or int(time.time())

    delta: dict = {"role": "assistant"}
    if msg.get("content") is not None:
        delta["content"] = msg.get("content")
    if msg.get("tool_calls"):
        streamed_calls = []
        for idx, tc in enumerate(msg["tool_calls"]):
            fn = tc.get("function") or {}
            streamed_calls.append({
                "index": idx,
                "id": tc.get("id") or f"call_{idx}",
                "type": "function",
                "function": {
                    "name": fn.get("name") or "",
                    "arguments": fn.get("arguments") or "{}",
                },
            })
        delta["tool_calls"] = streamed_calls

    chunk = {
        "id": comp_id,
        "object": "chat.completion.chunk",
        "created": created,
        "model": model,
        "choices": [
            {
                "index": 0,
                "delta": delta,
                "finish_reason": finish_reason,
            }
        ],
        "usage": completion.get("usage") or {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
    }
    wfile.write(f"data: {json.dumps(chunk, ensure_ascii=False)}\n\ndata: [DONE]\n\n".encode("utf-8"))
    wfile.flush()


def make_proxy_handler(expected_token: str, llm_timeout_seconds: int):
    class LocalLlmProxyHandler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_POST(self):
            auth = self.headers.get("Authorization", "")
            if auth != f"Bearer {expected_token}":
                self._send_json(401, {"error": {"message": "Unauthorized local proxy request"}})
                return
            if not (self.path.endswith("/chat/completions") or self.path.startswith("/v1/chat/completions")):
                self._send_json(404, {"error": {"message": "Endpoint not allowed in eval sandbox"}})
                return
            try:
                content_len = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                content_len = 0
            if content_len <= 0 or content_len > MAX_PROXY_REQ_BYTES:
                self._send_json(413, {"error": {"message": "LLM request payload out of bounds"}})
                return

            raw_body = self.rfile.read(content_len)
            try:
                parsed = json.loads(raw_body.decode("utf-8"))
            except ValueError:
                self._send_json(400, {"error": {"message": "Invalid JSON body"}})
                return

            wants_stream = bool(parsed.get("stream"))
            req_model = str(parsed.get("model") or "eval-model")

            # Short-circuit OpenCode internal background session-title requests locally.
            if is_internal_title_request(parsed):
                synthetic = build_completion_object(req_model, "Eval Session")
                self._deliver_completion(wants_stream, synthetic)
                return

            forward_body = dict(parsed)
            forward_body["stream"] = False
            req_id = "req-" + uuid.uuid4().hex[:16]
            resp_queue: "queue.Queue[dict]" = queue.Queue(maxsize=1)
            with pending_lock:
                pending_responses[req_id] = resp_queue
            try:
                emit_frame({
                    "type": "llm_request",
                    "id": req_id,
                    "caseId": current_case_id_ref[0],
                    "body": forward_body,
                })
                host_resp = resp_queue.get(timeout=max(10, llm_timeout_seconds))
            except queue.Empty:
                self._send_json(504, {"error": {"message": "Host LLM gateway timed out"}})
                return
            finally:
                with pending_lock:
                    pending_responses.pop(req_id, None)

            status = int(host_resp.get("status") or 502)
            body = host_resp.get("body")
            if status < 200 or status >= 300 or not isinstance(body, dict):
                err_msg = str(host_resp.get("error") or "Host LLM gateway error")
                self._send_json(status if status >= 400 else 502, {"error": {"message": err_msg}})
                return

            self._deliver_completion(wants_stream, body)

        def _deliver_completion(self, wants_stream: bool, completion: dict) -> None:
            if wants_stream:
                encoded_chunk_probe = b""
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "close")
                self.end_headers()
                write_sse_from_completion(self.wfile, completion)
                _ = encoded_chunk_probe
            else:
                self._send_json(200, completion)

        def _send_json(self, status: int, obj: dict) -> None:
            data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(data)
            self.wfile.flush()

        def log_message(self, fmt, *args):
            pass

    return LocalLlmProxyHandler


def parse_opencode_ndjson(case_id: str, raw_stdout: str) -> tuple[str, list[dict]]:
    events: list[dict] = []
    text_by_msg: dict[str, list[str]] = {}
    msg_order: list[str] = []
    fallback_texts: list[str] = []

    for line in raw_stdout.splitlines():
        stripped = line.strip()
        if not stripped.startswith("{"):
            continue
        try:
            evt = json.loads(stripped)
        except ValueError:
            continue

        evt_type = str(evt.get("type") or "")
        part = evt.get("part") if isinstance(evt.get("part"), dict) else {}

        if evt_type == "tool_use":
            state = part.get("state") if isinstance(part.get("state"), dict) else {}
            tool_name = str(part.get("tool") or "")
            tool_status = str(state.get("status") or "")
            emit_log(f"[case {case_id}] opencode tool={tool_name} status={tool_status}")
            if len(events) < MAX_TRAJECTORY_EVENTS_PER_CASE:
                events.append({
                    "caseId": case_id,
                    "type": "tool_use",
                    "tool": tool_name,
                    "status": tool_status,
                    "input": state.get("input"),
                    "error": state.get("error"),
                    "timestamp": evt.get("timestamp"),
                })
        elif evt_type == "text":
            txt = str(part.get("text") or "")
            msg_id = str(part.get("messageID") or "")
            if msg_id:
                if msg_id not in text_by_msg:
                    text_by_msg[msg_id] = []
                    msg_order.append(msg_id)
                text_by_msg[msg_id].append(txt)
            else:
                fallback_texts.append(txt)
            if len(events) < MAX_TRAJECTORY_EVENTS_PER_CASE:
                events.append({
                    "caseId": case_id,
                    "type": "text",
                    "length": len(txt),
                    "timestamp": evt.get("timestamp"),
                })
        elif evt_type in ("step_start", "step_finish", "error"):
            if len(events) < MAX_TRAJECTORY_EVENTS_PER_CASE:
                events.append({
                    "caseId": case_id,
                    "type": evt_type,
                    "reason": part.get("reason"),
                    "timestamp": evt.get("timestamp"),
                })

    if msg_order:
        final_answer = "".join(text_by_msg[msg_order[-1]])
    else:
        final_answer = "\n".join(fallback_texts)
    return final_answer[:MAX_CASE_OUTPUT_CHARS], events


def run_single_case(
    idx: int,
    case_spec: dict,
    skill_slug: str,
    staged_skill_dir: pathlib.Path,
    model_id: str,
    proxy_port: int,
    proxy_token: str,
    case_timeout_sec: int,
) -> dict:
    global active_child
    case_id = str(case_spec.get("caseId") or f"case-{idx + 1}")
    case_input = str(case_spec.get("input") or "")
    current_case_id_ref[0] = case_id

    case_work = pathlib.Path(f"/workspace/case-{idx}")
    case_home = pathlib.Path(f"/tmp/oc-home/case-{idx}")
    shutil.rmtree(case_work, ignore_errors=True)
    shutil.rmtree(case_home, ignore_errors=True)

    target_skill_dir = case_work / ".opencode" / "skills" / skill_slug
    target_skill_dir.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(staged_skill_dir, target_skill_dir, symlinks=False)
    case_home.mkdir(parents=True, exist_ok=True)

    full_model_ref = f"openrouter/{model_id}"
    opencode_cfg = {
        "$schema": "https://opencode.ai/config.json",
        "model": full_model_ref,
        "small_model": full_model_ref,
        "provider": {
            "openrouter": {
                "options": {
                    "baseURL": f"http://127.0.0.1:{proxy_port}/v1",
                    "apiKey": proxy_token,
                },
                "models": {
                    model_id: {
                        "name": model_id,
                    }
                },
            }
        },
    }
    (case_work / "opencode.json").write_text(json.dumps(opencode_cfg), encoding="utf-8")

    child_env = {
        "PATH": "/usr/local/bin:/usr/bin:/bin",
        "HOME": str(case_home),
        "XDG_CONFIG_HOME": str(case_home / ".config"),
        "XDG_DATA_HOME": str(case_home / ".local" / "share"),
        "XDG_CACHE_HOME": str(case_home / ".cache"),
        "XDG_STATE_HOME": str(case_home / ".local" / "state"),
        "OPENCODE_DISABLE_AUTOUPDATE": "true",
        "OPENCODE_DISABLE_MODELS_FETCH": "true",
        "LANG": "C.UTF-8",
    }

    prompt = (
        f"Load and apply the '{skill_slug}' skill to complete the user task below. "
        f"Follow the skill's instructions and output the final result clearly.\n\n"
        f"{case_input}"
    )

    emit_log(f"[case {case_id}] starting opencode run (skill={skill_slug}, model={model_id})")
    started = time.monotonic()
    exit_code = -1
    raw_stdout = ""
    raw_stderr = ""

    try:
        proc = subprocess.Popen(
            [
                "/usr/local/bin/opencode",
                "run",
                "--pure",
                "--auto",
                "--format",
                "json",
                "-m",
                full_model_ref,
                prompt,
            ],
            cwd=str(case_work),
            env=child_env,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            close_fds=True,
        )
        with active_child_lock:
            active_child = proc
        try:
            raw_stdout, raw_stderr = proc.communicate(timeout=max(5, case_timeout_sec))
            exit_code = proc.returncode
        except subprocess.TimeoutExpired:
            proc.kill()
            raw_stdout, raw_stderr = proc.communicate()
            exit_code = 124
            emit_log(f"[case {case_id}] opencode timed out after {case_timeout_sec}s")
        finally:
            with active_child_lock:
                active_child = None
    finally:
        shutil.rmtree(case_work, ignore_errors=True)
        shutil.rmtree(case_home, ignore_errors=True)

    duration_ms = int((time.monotonic() - started) * 1000)
    output_text, events = parse_opencode_ndjson(case_id, raw_stdout)
    if exit_code != 0 and not output_text and raw_stderr:
        tail_err = " | ".join(raw_stderr.strip().splitlines()[-3:])[:400]
        emit_log(f"[case {case_id}] opencode exited={exit_code} stderr={tail_err}")
    else:
        emit_log(f"[case {case_id}] completed exit={exit_code} durationMs={duration_ms} chars={len(output_text)}")

    return {
        "type": "case_result",
        "caseId": case_id,
        "output": output_text,
        "exitCode": exit_code,
        "durationMs": duration_ms,
        "events": events,
    }


def main() -> int:
    input_root = pathlib.Path("/eval-input")
    task_meta = json.loads((input_root / "task.json").read_text(encoding="utf-8"))
    dataset_spec = json.loads((input_root / "dataset" / "snapshot.json").read_text(encoding="utf-8"))

    task_id = task_meta["taskId"]
    skill_slug = str(task_meta["skillSlug"])
    model_id = str(task_meta.get("model") or "deepseek/deepseek-v4.1-flash-1214")
    per_case_timeout = int(task_meta.get("perCaseTimeoutSeconds") or 120)
    llm_timeout = int(task_meta.get("llmTimeoutSeconds") or 60)

    staged_skill_dir = input_root / "skill" / skill_slug
    if not staged_skill_dir.is_dir():
        emit_log(f"[harness] staged skill directory missing for slug={skill_slug}")
        return 2

    reader_thread = threading.Thread(target=stdin_reader_loop, daemon=True)
    reader_thread.start()

    proxy_token = secrets.token_hex(32)
    server = http.server.ThreadingHTTPServer(
        ("127.0.0.1", 0),
        make_proxy_handler(proxy_token, llm_timeout),
    )
    server.daemon_threads = True
    proxy_port = server.server_address[1]
    threading.Thread(target=server.serve_forever, daemon=True).start()

    cases = dataset_spec.get("cases") or []
    emit_log(
        f"[docker-opencode-runner] started task={task_id} skill={skill_slug} "
        f"cases={len(cases)} uid={os.getuid()} network=none"
    )

    for idx, case_spec in enumerate(cases):
        if abort_event.is_set():
            emit_log("[docker-opencode-runner] aborted before remaining cases")
            server.shutdown()
            return 130
        result_frame = run_single_case(
            idx=idx,
            case_spec=case_spec,
            skill_slug=skill_slug,
            staged_skill_dir=staged_skill_dir,
            model_id=model_id,
            proxy_port=proxy_port,
            proxy_token=proxy_token,
            case_timeout_sec=per_case_timeout,
        )
        emit_frame(result_frame)

    emit_frame({"type": "complete", "caseCount": len(cases)})
    server.shutdown()
    reader_thread.join(timeout=2.0)
    return 0


if __name__ == "__main__":
    sys.exit(main())
