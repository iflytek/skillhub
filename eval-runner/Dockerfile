FROM python:3.11-slim-trixie

ARG TARGETARCH
ARG OPENCODE_VERSION=1.19.6
ARG OPENCODE_X64_SHA1=167f49072a7af90684417ac1b7aab69d417e5cdc
ARG OPENCODE_ARM64_SHA1=304953cc58d65afb091e637368c099f0a0f8a1b1

WORKDIR /app

RUN if [ -f /etc/apt/sources.list.d/debian.sources ]; then \
        sed -i 's|http://deb.debian.org|https://deb.debian.org|g' /etc/apt/sources.list.d/debian.sources; \
    fi && \
    apt-get -o Acquire::Retries=3 update && \
    apt-get -o Acquire::Retries=3 install -y --no-install-recommends ripgrep && \
    rm -rf /var/lib/apt/lists/* && \
    groupadd --gid 10001 runner && \
    useradd --uid 10001 --gid 10001 --home-dir /tmp/runner-home --no-create-home --shell /bin/bash runner

COPY opencode_riscv64_shim.py /app/opencode_riscv64_shim.py
COPY install_opencode.py /tmp/install_opencode.py

RUN python3 /tmp/install_opencode.py && \
    rm -f /tmp/install_opencode.py && \
    chmod 0555 /app/opencode_riscv64_shim.py && \
    /usr/local/bin/opencode --version && \
    rg --version

COPY eval_harness.py /app/eval_harness.py
RUN chmod 0555 /app/eval_harness.py

USER 10001:10001

ENTRYPOINT ["python3", "-u", "/app/eval_harness.py"]
