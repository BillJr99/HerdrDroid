# A throwaway SSH server with both the herdr TUI and herdr-core, for the HerdrDroid backend tests.
FROM ubuntu:24.04
# apt retries five times with growing sleeps; after a failed try it moves to the Azure mirror of
# the Ubuntu archive, since archive.ubuntu.com has failed a whole CI build on its own.
RUN for i in 1 2 3 4 5; do apt-get -o Acquire::Retries=5 update -qq && apt-get -o Acquire::Retries=5 install -y -qq openssh-server curl ca-certificates python3 procps git bash >/dev/null && break; [ "$i" -lt 5 ] || exit 1; sleep $((i * 15)); sed -i "s#http://\(archive\|security\).ubuntu.com#http://azure.archive.ubuntu.com#" /etc/apt/sources.list.d/ubuntu.sources; done && rm -rf /var/lib/apt/lists/* && mkdir -p /run/sshd
RUN useradd -m -s /bin/bash dev
USER dev
# Each installer gets four tries with growing sleeps: one refused download has failed a whole CI build on its own.
RUN for url in https://releases.herdr.dev/core/install.sh https://herdr.dev/install.sh; do for i in 1 2 3 4; do curl -fsSL "$url" -o /tmp/install.sh && sh /tmp/install.sh && break; [ "$i" -lt 4 ] || exit 1; sleep $((i * 15)); done; done && rm /tmp/install.sh
USER root
RUN echo 'export PATH=$HOME/.local/bin:$PATH' >> /home/dev/.profile && echo 'export PATH=$HOME/.local/bin:$PATH' >> /home/dev/.bashrc
COPY entry.sh /entry.sh
COPY fake-claude /usr/local/bin/claude
CMD ["bash", "/entry.sh"]
