# A throwaway SSH server with both the herdr TUI and herdr-core, for the HerdrDroid backend tests.
FROM ubuntu:24.04
RUN for i in 1 2 3 4 5; do apt-get -o Acquire::Retries=5 update -qq && apt-get -o Acquire::Retries=5 install -y -qq openssh-server curl ca-certificates python3 procps git bash >/dev/null && break; [ "$i" -lt 5 ] || exit 1; sleep $((i * 15)); done && rm -rf /var/lib/apt/lists/* && mkdir -p /run/sshd
RUN useradd -m -s /bin/bash dev
USER dev
RUN curl -fsSL https://releases.herdr.dev/core/install.sh | sh && curl -fsSL https://herdr.dev/install.sh | sh
USER root
RUN echo 'export PATH=$HOME/.local/bin:$PATH' >> /home/dev/.profile && echo 'export PATH=$HOME/.local/bin:$PATH' >> /home/dev/.bashrc
COPY entry.sh /entry.sh
COPY fake-claude /usr/local/bin/claude
CMD ["bash", "/entry.sh"]
