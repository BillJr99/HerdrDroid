FROM python:3.14-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1 UV_LINK_MODE=copy
RUN apt-get update -o Acquire::Retries=3 && apt-get install -y --no-install-recommends git procps && rm -rf /var/lib/apt/lists/*
COPY hermes-agent.tgz /tmp/hermes-agent.tgz
RUN mkdir -p /opt && tar -xzf /tmp/hermes-agent.tgz -C /opt && rm /tmp/hermes-agent.tgz
WORKDIR /opt/hermes-agent
RUN pip install --no-cache-dir uv && uv sync --frozen --extra telegram --no-install-project --python /usr/local/bin/python3 \
 && uv pip install --python .venv/bin/python aiohttp pytest
ENV PATH=/opt/hermes-agent/.venv/bin:$PATH
RUN useradd -m -u 1000 tester && chown -R tester /opt/hermes-agent
USER tester
