# Fedora 44, manifest linux/amd64 verificato sul registro del progetto Fedora.
FROM registry.fedoraproject.org/fedora@sha256:e3bcb5630d8b3418f2dbac60823ea92d21dfa96e60050ec02573a3d57ec9d0a1
RUN dnf -y --setopt=install_weak_deps=False install \
      python3 tzdata openssl dbus-daemon pipewire pipewire-utils pipewire-pulseaudio \
      wireplumber pulseaudio-utils shadow-utils && \
    dnf clean all && \
    useradd --uid 10001 --home-dir /tmp/home --no-create-home tester
USER tester
ENV HOME=/tmp/home XDG_RUNTIME_DIR=/tmp/runtime PYTHONDONTWRITEBYTECODE=1
WORKDIR /src
ENTRYPOINT ["bash", "ci/pipewire.sh"]
