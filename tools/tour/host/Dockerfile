# The made-up computers of the app tour (docs/tour.md): one SSH server with two users, "harbor" and "meadow", each a server
# in the app. The password is made up and works only here. Build from the top of the repository:
#   docker build -t tour-host -f tools/tour/host/Dockerfile . && docker run -d --name tour-host -p 127.0.0.1:2222:22 tour-host
FROM ubuntu:24.04
RUN for i in 1 2 3 4 5; do apt-get -o Acquire::Retries=5 update -qq && apt-get -o Acquire::Retries=5 install -y -qq openssh-server python3 procps git bash >/dev/null && break; [ "$i" -lt 5 ] || exit 1; sleep $((i * 15)); done && rm -rf /var/lib/apt/lists/* && mkdir -p /run/sshd
RUN for u in harbor meadow; do useradd -m -s /bin/bash "$u" && echo "$u:made-up" | chpasswd && printf 'export PATH=$HOME/.local/bin:$PATH\n' >> "/home/$u/.profile"; done \
 && printf 'PasswordAuthentication yes\nMaxSessions 10\nMaxStartups 100\n' > /etc/ssh/sshd_config.d/00-tour.conf \
 && git config --system user.name "Sample User" && git config --system user.email "sample@example.invalid" && git config --system init.defaultBranch main
COPY app/src/test/resources/screens /screens
COPY app/src/test/resources/captures /screens/captures
COPY plugins /plugins
COPY tools/tour/host/herdr tools/tour/host/reset_guard.py tools/tour/host/gh /usr/local/bin/
COPY tools/tour/host/entry.sh /entry.sh
RUN touch /etc/herdr-tour-image
RUN chmod 755 /usr/local/bin/herdr /usr/local/bin/gh && chmod -R a+rX /screens /plugins
CMD ["bash", "/entry.sh"]
