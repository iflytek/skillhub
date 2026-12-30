# SkillHub Evaluation Sandbox Image (`skillhub-eval-runner`)

Isolated container image used by `DockerOpenCodeEvalRunner` (`runtimeType = "opencode"`) to execute pinned Skill versions inside a hardened one-shot Docker sandbox.

## Build

```bash
docker build -t skillhub-eval-runner:latest eval-runner
```

Multi-architecture builds (`linux/amd64`, `linux/arm64`, and `linux/riscv64` via the compatible Python OpenCode CLI fallback shim):

```bash
docker buildx build --platform linux/amd64,linux/arm64,linux/riscv64 -t skillhub-eval-runner:latest eval-runner
```

## Runtime Isolation Contract

`DockerOpenCodeEvalRunner` launches every task container with:

- `--network none` — zero outbound internet or internal network interfaces; OpenCode communicates exclusively through a loopback proxy bridged over the container's private framed stdio pipe to the host-side controlled `EvalAgentLlmGateway` (upstream LLM API keys never enter the container).
- `--read-only` — immutable root filesystem; staged Skill files and frozen Dataset Schema v1 snapshots are mounted `:ro` at `/eval-input`, while per-case execution uses size-capped `tmpfs` mounts (`/workspace` and `/tmp`) wiped between cases.
- `--cap-drop ALL --security-opt no-new-privileges --user 10001:10001` — unprivileged non-root execution with zero Linux capabilities.
- `--pids-limit 64 --cpus 1.0 --memory 512m --memory-swap 512m` — cgroups v2 process, CPU, and memory ceilings with swap expansion disabled.
