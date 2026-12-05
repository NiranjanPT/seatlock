# Developer shortcuts. Run `make` (or `make help`) to list the targets.
.DEFAULT_GOAL := help

COMPOSE := docker compose
MVNW    := ./mvnw -B
FE      := cd frontend &&

.PHONY: help infra-up infra-down infra-ps build test run stop status smoke fe-install fe-dev fe-lint fe-test fe-build

help: ## List the available targets
	@grep -E '^[a-zA-Z_-]+:.*## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "}; {printf "  \033[36m%-12s\033[0m %s\n", $$1, $$2}'

# Create the local, git-ignored .env from the template the first time only (never overwrites your edits)
.env:
	cp .env.example .env
	@echo "Created .env from .env.example (local-only credentials)"

infra-up: .env ## Start local infra (Postgres, Redis, Kafka, Kafka UI, Mailpit, MinIO) and wait until healthy
	@# `--wait` treats any exited container as a failure, even a one-shot job that exits 0, so: wait for the
	@# long-running services with bucket-init scaled to 0, then run the job and use its real exit code.
	$(COMPOSE) up -d --wait --scale bucket-init=0
	$(COMPOSE) run --rm bucket-init

infra-down: ## Stop local infra (data volumes are kept; add -v manually to wipe them)
	$(COMPOSE) down

infra-ps: ## Show the status/health of the infra containers
	$(COMPOSE) ps -a

build: ## Compile and package every module (tests skipped)
	$(MVNW) package -DskipTests

test: ## Run unit tests (Surefire) and integration tests (Failsafe)
	$(MVNW) verify

run: ## Start all five services from their JARs (after `make build`); logs in .run/logs, e.g. LOG_FORMAT=json make run
	scripts/run-local.sh start

stop: ## Stop the services started by `make run` (SIGTERM: graceful shutdown)
	scripts/run-local.sh stop

status: ## Show which services run and whether they are ready
	scripts/run-local.sh status

smoke: ## End-to-end smoke test through the gateway (admin credentials from .env; BASE_URL to target another env)
	@set -a; . ./.env; set +a; scripts/smoke.sh

# ---- Frontend (React + Vite in frontend/; Node 24, see frontend/.nvmrc)

fe-install: ## Install the frontend's exact dependency tree from package-lock.json (npm ci)
	$(FE) npm ci

fe-dev: ## Vite dev server on http://localhost:5173, proxying /api and /ws to the gateway on :8080 (run `make run` too)
	$(FE) npm run dev

fe-lint: ## ESLint (incl. accessibility rules), Prettier check and TypeScript type check
	$(FE) npm run lint && npm run format:check && npm run typecheck

fe-test: ## Vitest + React Testing Library + MSW, with coverage (frontend/coverage/lcov.info)
	$(FE) npm test

fe-build: ## Type-check and build the production bundle into frontend/dist
	$(FE) npm run build
