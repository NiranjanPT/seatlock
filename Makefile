# Developer shortcuts. Run `make` (or `make help`) to list the targets.
.DEFAULT_GOAL := help

COMPOSE := docker compose
MVNW    := ./mvnw -B

.PHONY: help infra-up infra-down infra-ps build test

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
