#!/usr/bin/env bash
# Docker HEALTHCHECK for the Spring services: is GET /actuator/health/readiness answering 200?
#
# The JRE base image has bash but no curl or wget (Temurin removes them), and installing curl just for this would add
# a package and its CVEs to every image. Bash can open a TCP connection itself (/dev/tcp/<host>/<port>), and an
# HTTP/1.0 request needs nothing more. A Java check would start a second JVM inside the container's memory limit every
# 15 s.
#
# `timeout 2` ends the whole exchange (connect, send, read) below the HEALTHCHECK --timeout of 3 s, so a hung socket
# can never keep a check running. Exit 0 only for an "HTTP/1.x 200" status line; anything else (connection refused,
# timeout, 503 OUT_OF_SERVICE, an empty reply) is exit 1 = unhealthy.
set -u
PORT="${SERVER_PORT:?SERVER_PORT is set in the image}"

status_line="$(timeout 2 bash -c '
  exec 3<>"/dev/tcp/127.0.0.1/$1" || exit 1
  printf "GET /actuator/health/readiness HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n" >&3
  IFS= read -r line <&3
  printf "%s" "$line"
' _ "$PORT" 2>/dev/null)"

[[ "$status_line" =~ ^HTTP/1\.[01]\ 200\  ]] && exit 0
exit 1
