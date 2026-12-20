# AGP's Linux aapt2 binary is linux/amd64-only (runs via Rosetta/QEMU on arm64 hosts)
FROM --platform=linux/amd64 eclipse-temurin:21-jdk-jammy

ARG ANDROID_CMDLINE_TOOLS_URL=https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    ANDROID_USER_HOME=/home/gradle/.android \
    GRADLE_USER_HOME=/home/gradle/.gradle \
    HOME=/home/gradle \
    PATH="/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools:/opt/android-sdk/build-tools/35.0.0:${PATH}"

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        curl \
        unzip \
        git \
        ca-certificates \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p /opt/android-sdk/cmdline-tools /tmp/cmdline-tools \
    && curl -fsSL "${ANDROID_CMDLINE_TOOLS_URL}" -o /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline-tools \
    && mv /tmp/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest \
    && rm -rf /tmp/cmdline-tools /tmp/cmdline-tools.zip

RUN mkdir -p /home/gradle/.gradle /home/gradle/.android /home/gradle/.m2 /workspace \
    && yes | sdkmanager --licenses >/dev/null \
    && sdkmanager --install \
        "platform-tools" \
        "platforms;android-35" \
        "build-tools;34.0.0" \
        "build-tools;35.0.0" \
    && rm -rf /opt/android-sdk/.temp \
    && groupadd --gid 1000 gradle \
    && useradd --uid 1000 --gid 1000 --home-dir /home/gradle --shell /bin/bash gradle \
    && chown -R gradle:gradle /home/gradle /workspace \
    && chmod -R a+rX /opt/android-sdk \
    && chmod -R a+rwX /home/gradle \
    && chmod 0777 /workspace

USER gradle
WORKDIR /workspace
