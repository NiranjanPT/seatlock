# The React app as a production image: built with Node, served by nginx, which is also the app's single entry point
# (same origin for the SPA, /api and /ws; see nginx/templates/default.conf.template).
#
#   docker build -t seatlock/frontend:local frontend/        (`make images` builds it with the five services)
#
# Tests, lint and type checks do NOT run here: CI runs them as their own pipeline stage (P13). `npm run build` still
# type-checks (tsc -b), so a type error fails the image build too.

# ------------------------------------------------------------------------------------------------ 1. build dist/
# Same major as local development (frontend/.nvmrc: 24), pinned to the exact patch release.
FROM node:24.23.0-alpine3.25 AS build
WORKDIR /app

# Dependencies first: this layer is reused until package.json / package-lock.json change. `npm ci` installs exactly
# the lock file. npm's download cache lives in a BuildKit cache mount, so even a lock-file change re-downloads little.
COPY package.json package-lock.json .npmrc ./
RUN --mount=type=cache,id=seatlock-npm,target=/root/.npm \
    npm ci --no-audit --no-fund

COPY . .
RUN npm run build

# ------------------------------------------------------------------------------------------------ 2. serve with nginx
# nginx-unprivileged: runs as uid 101 and listens on 8080 (no root needed to bind a port below 1024).
# The stable line (even minor), pinned to the exact patch release.
FROM nginxinc/nginx-unprivileged:1.30.6-alpine3.24

# The official entrypoint renders /etc/nginx/templates/*.template into /etc/nginx/conf.d/ with envsubst at start-up,
# substituting only variables that are set in the environment, so nginx's own $uri, $http_host, ... stay untouched.
# - PUBLIC_HOST and S3_PUBLIC_ENDPOINT feed the CSP. They have NO default here: every environment sets them
#   (docker-compose.app.yml, later Helm values), and 05-require-env.sh stops the start if one is missing.
# - GATEWAY_UPSTREAM: the gateway's service name, the same in compose and Kubernetes.
# - NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1: the entrypoint puts the container's DNS servers (/etc/resolv.conf: Docker's
#   127.0.0.11, or the cluster DNS in Kubernetes) into NGINX_LOCAL_RESOLVERS for the `resolver` directive.
ENV GATEWAY_UPSTREAM=gateway:8080 \
    NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1

COPY nginx/entrypoint/05-require-env.sh /docker-entrypoint.d/
COPY nginx/templates/ /etc/nginx/templates/
COPY --from=build /app/dist/ /usr/share/nginx/html/

EXPOSE 8080

# busybox wget exists in the alpine base; /healthz is answered by nginx itself (not proxied), so the check says
# "nginx serves", independent of the gateway.
HEALTHCHECK --start-period=10s --start-interval=2s --interval=15s --timeout=3s --retries=3 \
  CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/healthz"]

ARG GIT_SHA=unknown
ARG VERSION=unknown
LABEL org.opencontainers.image.title="seatlock-frontend" \
      org.opencontainers.image.source="https://github.com/NiranjanPT/seatlock" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.licenses="NONE"
