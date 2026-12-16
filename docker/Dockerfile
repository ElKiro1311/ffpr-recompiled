# Image for the Linux x86-64 test program and for the tests of jit/. The app itself is built on Windows (README.md).
#   docker build -t ffpr-dev docker
#   docker run --rm -v "$PWD:/w" ffpr-dev sh -c "sh tools/fetch_deps.sh && sh tools/build_host_lazy.sh"
FROM debian:bookworm

RUN apt-get update && apt-get install -y --no-install-recommends \
      clang lld cmake ninja-build make gdb git curl ca-certificates xz-utils file binutils \
      python3 python3-pip pkg-config g++ glslang-tools spirv-tools libvulkan-dev mesa-vulkan-drivers vulkan-tools \
      xvfb x11-utils imagemagick libx11-dev libxext-dev \
 && rm -rf /var/lib/apt/lists/*
RUN pip3 install --no-cache-dir --break-system-packages pefile==2024.8.26

ENV RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo PATH=/opt/cargo/bin:$PATH
RUN curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal --default-toolchain stable
WORKDIR /w
