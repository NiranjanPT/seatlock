# SeatLock's Jenkins controller: the official LTS image + the docker CLI (builds, scans and pushes go through the
# host's Docker daemon via the mounted docker.sock) + the AWS CLI (P16) + every plugin pinned in plugins.txt.
#
#   make devtools-up            (builds this image as seatlock/jenkins:2.580.3 and starts it; devtools/docker-compose.yml)
#
# Configuration lives in casc/casc.yaml (Configuration as Code), credentials only in Jenkins itself (never in git).
# Builds do not run on this image's JDK: the pipeline runs Maven and Node in pinned agent containers
# (maven:3.9.16-eclipse-temurin-25, node:24.23.0-alpine3.25), so the controller stays small and toolchain-free.

# The LTS line, pinned to the exact release (checked against updates.jenkins.io/stable on 6 Dec 2026). JDK 21 is the
# controller's own runtime; it is unrelated to the Java 25 the application is built with.
FROM jenkins/jenkins:2.580.3-lts-jdk21

USER root

# Docker CLI + buildx plugin from the official image, pinned (no apt repository, nothing else from that image)
COPY --from=docker:29.10.1-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=docker:29.10.1-cli /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx

# AWS CLI v2 pinned to an exact version (P16: ECR login). unzip is only needed for the installer.
ARG AWSCLI_VERSION=2.43.2
RUN apt-get update \
 && apt-get install -y --no-install-recommends unzip \
 && curl -fsSL "https://awscli.amazonaws.com/awscli-exe-linux-x86_64-${AWSCLI_VERSION}.zip" -o /tmp/awscliv2.zip \
 && unzip -q /tmp/awscliv2.zip -d /tmp \
 && /tmp/aws/install \
 && rm -rf /tmp/aws /tmp/awscliv2.zip \
 && apt-get purge -y unzip && apt-get autoremove -y \
 && rm -rf /var/lib/apt/lists/*

USER jenkins

# Every plugin, transitive dependencies included, at an exact version (resolved once against the 2.580.3 update center
# and frozen). They land in /usr/share/jenkins/ref/plugins; with PLUGINS_FORCE_UPGRADE=true (compose) the entrypoint
# copies them over the versions in the jenkins_home volume on every start, so plugins.txt is the source of truth.
COPY --chown=jenkins:jenkins plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --verbose --plugin-file /usr/share/jenkins/ref/plugins.txt
