# Developer shortcuts. Run `make` (or `make help`) to list the targets.
.DEFAULT_GOAL := help

COMPOSE := docker compose
MVNW    := ./mvnw -B
FE      := cd frontend &&

# The app containers run in the same compose project as the infra ("seatlock"), from both files together
COMPOSE_APP  := $(COMPOSE) -f docker-compose.yml -f docker-compose.app.yml
APP_SERVICES := gateway auth-service catalog-service booking-service notification-service web
APP_IMAGES   := gateway auth-service catalog-service booking-service notification-service frontend
# Image tag and OCI labels: the commit, marked -dirty when the working tree has uncommitted changes (such an image is
# not exactly that commit). VERSION is the Maven project version.
GIT_SHA ?= $(shell git rev-parse --short HEAD)$(shell git diff --quiet HEAD -- || echo -dirty)
VERSION ?= $(shell sed -n '/<artifactId>seatlock-parent<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}' pom.xml)

.PHONY: help infra-up infra-down infra-ps build test run stop status smoke fe-install fe-dev fe-lint fe-test fe-build \
        images app-guard app-up app-down app-logs app-ps devtools-up devtools-down devtools-status \
        k8s-up k8s-down k8s-secrets k8s-tls k8s-push-minio argocd-up k8s-status \
        monitoring-secrets monitoring-status argocd-pause argocd-resume drill-redis drill-service drill-dlt \
        aws-plan aws-apply aws-up aws-start aws-stop aws-status aws-myip aws-hotspot aws-demo-open aws-demo-close aws-autostop-pause aws-autostop-resume aws-ssh \
        aws-kubeconfig aws-ansible aws-smoke aws-secrets-plan aws-secrets-apply aws-secrets-sync aws-secrets-check aws-plan-destroy aws-destroy aws-destroy-all

help: ## List the available targets
	@grep -E '^[a-zA-Z0-9_-]+:.*## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "}; {printf "  \033[36m%-18s\033[0m %s\n", $$1, $$2}'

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

status: ## Infra containers, app containers, local JVMs and the dev tools (with health)
	@scripts/status.sh

smoke: ## End-to-end smoke test (admin from .env); default the gateway :8080, containers: BASE_URL=http://localhost:8088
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

# ---- Containers (docker-compose.app.yml: the five services + nginx, against the infra above)

images: .env ## Build all six images: seatlock/<name>:local and :<git-sha> (no tests: `make test` / CI run them)
	GIT_SHA=$(GIT_SHA) VERSION=$(VERSION) $(COMPOSE_APP) build $(APP_SERVICES)
	@for image in $(APP_IMAGES); do docker tag seatlock/$$image:local seatlock/$$image:$(GIT_SHA); done
	@docker images --filter 'reference=seatlock/*' --format 'table {{.Repository}}\t{{.Tag}}\t{{.Size}}' \
		| grep -v minio | grep -E 'REPOSITORY|local|$(GIT_SHA)'

app-guard:
	@if scripts/run-local.sh running; then \
		echo "Local services from 'make run' are running (see 'make status'). Stop them first ('make stop'):" \
		     "both copies would share the databases and Kafka consumer groups." >&2; exit 1; fi

app-up: app-guard infra-up images ## Full stack in Docker: infra + images + app containers, waits until all are healthy
	$(COMPOSE_APP) up -d --wait --no-build $(APP_SERVICES)
	@echo "SeatLock is up: http://$$($(COMPOSE_APP) port web 8080)  (make status, make app-logs, make app-down)"

app-down: ## Stop and remove the app containers only (the infra keeps running; no volume is ever removed)
	$(COMPOSE_APP) rm --stop --force $(APP_SERVICES)

app-logs: ## Follow the app containers' logs (one service: make app-logs S=booking-service)
	$(COMPOSE_APP) logs -f --tail=100 $(if $(S),$(S),$(APP_SERVICES))

app-ps: ## Show the app containers and their health
	$(COMPOSE_APP) ps -a $(APP_SERVICES)

# ---- Dev tools (devtools/docker-compose.yml: Jenkins, SonarQube + PostgreSQL, Nexus; first-time setup in
#      scripts/ci-bootstrap.md). Separate compose project; Jenkins and Nexus reuse the volumes of ~/devops-tools.

DEVTOOLS := $(COMPOSE) -f devtools/docker-compose.yml

devtools/.env:
	@echo "devtools/.env is missing: copy devtools/.env.example and fill it in (scripts/ci-bootstrap.md)" >&2; exit 1

devtools-up: devtools/.env ## Build the Jenkins image if needed, start Jenkins, SonarQube, Nexus, wait until healthy, check names
	$(DEVTOOLS) up -d --build --wait
	scripts/devtools-network-check.sh --fix
	@scripts/sonar-webhook-check.sh

devtools-down: ## Stop and remove the dev-tool containers (every volume is kept; never -v)
	$(DEVTOOLS) down

devtools-status: ## Show the dev-tool containers and their health
	$(DEVTOOLS) ps -a

# ---- Kubernetes (minikube + ArgoCD; the chart and the ArgoCD apps live in ../seatlock-gitops, GITOPS_DIR overrides).
#      Order on a new cluster: k8s-up, k8s-secrets, k8s-tls, k8s-push-minio, argocd-up. After that, git deploys:
#      every green main build bumps the image tag in seatlock-gitops and ArgoCD rolls it out.

k8s-up: ## Start minikube (4 CPU, 7 GB, K8s v1.37.0, ingress + metrics-server), attach Nexus, check the pull path
	scripts/k8s-up.sh

k8s-down: ## Stop minikube (keeps the cluster and its data; deleting it is a deliberate manual step)
	minikube stop

k8s-secrets: .env ## Create/update the app Secrets in seatlock-dev from .env (+ the seatlock-pull password prompt)
	scripts/k8s-secrets.sh

k8s-tls: ## mkcert certificate for seatlock.local, s3., argocd., mail., grafana. -> Secret seatlock-tls (3 namespaces)
	scripts/k8s-tls.sh

k8s-push-minio: ## Push seatlock/minio:2025-10-15 to Nexus if it is not there yet (seatlock-ci password prompt)
	scripts/k8s-push-minio.sh

argocd-up: ## Install/upgrade ArgoCD (pinned in seatlock-gitops) and apply the app-of-apps
	scripts/argocd-up.sh

k8s-status: ## minikube, ArgoCD sync/health, pods, image tag, HPA, Nexus attachment, free disk
	@scripts/k8s-status.sh

# ---- Monitoring (P15: kube-prometheus-stack, Loki, Alloy from seatlock-gitops argocd/apps/{monitoring,loki,alloy}.yaml).
#      Before the first sync: monitoring-secrets (and k8s-tls for grafana.seatlock.local). The drills pause ArgoCD
#      self-heal, take one component down, prove the alert fires and resolves in Slack, and always resume (trap).

monitoring-secrets: ## Grafana admin, Alertmanager's Slack token (checked first) and the postgres-exporter role (prompts)
	scripts/monitoring-secrets.sh

monitoring-status: ## Monitoring apps, pods, Prometheus targets, firing alerts, Slack counters, Loki, Grafana URL
	@scripts/monitoring-status.sh

argocd-pause: ## Pause ArgoCD self-heal for seatlock-dev (REASON="..." required); make status shows it in red
	@[ -n "$(REASON)" ] || { echo 'usage: make argocd-pause REASON="why"'; exit 2; }
	scripts/argocd-maintenance.sh pause "$(REASON)"

argocd-resume: ## Resume ArgoCD self-heal: root.yaml re-applied, every app Synced + Healthy, no drift
	scripts/argocd-maintenance.sh resume

drill-redis: ## Alert drill: Redis to 0 -> RedisDown + RedisCircuitBreakerOpen -> Slack -> back -> resolved
	scripts/drills/redis-down.sh

drill-service: ## Alert drill: a service to 0 (S=catalog-service) -> SeatlockServiceMissing -> Slack -> resolved
	scripts/drills/service-down.sh

drill-dlt: ## Alert drill: Mailpit to 0 + smoke.sh -> dead letters -> NotificationDeadLetters -> Slack -> resolved
	scripts/drills/dlt.sh

# ---- AWS (P16: k3s on one EC2 instance, Terraform in infra/terraform, Ansible in infra/ansible; scripts/aws.sh).
#      Every session: `make aws-myip` FIRST (the security group allows one IP: SSH, the k3s API, HTTPS).
#      Costs: ~$0.13/h running; stopped ~$6.9/month (EBS + Elastic IP); README "Deploy to AWS".

aws-plan: ## Terraform plan of both stacks (shared, prod), saved for review; nothing applied
	scripts/aws.sh plan

aws-apply: ## Apply the plans saved by aws-plan, unchanged (asks "yes"), then write the Ansible inventory
	scripts/aws.sh apply

aws-up: ## aws-plan + aws-apply in one go (still asks "yes")
	scripts/aws.sh up

aws-start: ## Start the instance (applies only the state change), wait for /healthz, then until the APIs answer (~4-5 min)
	scripts/aws.sh start

aws-stop: ## Stop the instance (EBS and Elastic IP kept, data kept); applies only the state change
	scripts/aws.sh stop

aws-status: ## State, host, your IP vs the allowed one, next auto-stop, ArgoCD, budget, credits left, drift
	@scripts/aws.sh status

aws-myip: ## Allow only your CURRENT public IP (/32; SSH, k3s API, HTTPS): run first in every session
	scripts/aws.sh myip

aws-hotspot: ## On the Jio phone hotspot (IP rotates every few minutes): allow the carrier's block 152.56.0.0/14 instead
	scripts/aws.sh hotspot

aws-demo-open: ## Open HTTPS (443) to everyone for a demo (80 is always open: ACME + redirect only)
	scripts/aws.sh demo-open

aws-demo-close: ## Back to HTTPS from your IP only
	scripts/aws.sh demo-close

aws-autostop-pause: ## Skip the 01:30 IST nightly stop (a long session); only the schedule changes, the idle alarm stays
	scripts/aws.sh autostop-pause

aws-autostop-resume: ## Re-enable the 01:30 IST nightly stop (always before you leave)
	scripts/aws.sh autostop-resume

aws-ssh: ## SSH to the node (checks your IP first)
	scripts/aws.sh ssh

aws-kubeconfig: ## Fetch the k3s kubeconfig to ~/.kube/seatlock-aws (0600, never committed)
	scripts/aws.sh kubeconfig

aws-ansible: ## Run the Ansible playbook (k3s, Traefik, ArgoCD, Secrets, root app); a second run must be changed=0
	scripts/aws.sh ansible

aws-smoke: ## scripts/smoke.sh against https://<host> with the AWS admin (credentials from ~/.config/seatlock/aws)
	scripts/aws.sh smoke

aws-secrets-plan: ## Plan the secrets in SSM Parameter Store (values from ~/.config/seatlock/aws, never in state or plan)
	scripts/aws.sh secrets-plan

aws-secrets-apply: ## Write the planned secrets to SSM (asks "yes"). Rotation: docs/runbooks.md "Rotating a secret"
	scripts/aws.sh secrets-apply

aws-secrets-sync: ## External Secrets reads SSM now instead of within the hour, and waits for it
	scripts/aws.sh secrets-sync

aws-secrets-check: ## Proof, OK/FAIL only: file = SSM = Secret, and no value in any Terraform state or git history
	scripts/aws.sh secrets-check

aws-plan-destroy: ## Show what aws-destroy would remove (nothing applied)
	scripts/aws.sh plan-destroy

aws-destroy: ## Destroy the prod stack (asks for the account id); a new aws-up starts EMPTY on a new host
	scripts/aws.sh destroy

aws-destroy-all: ## aws-destroy + the shared stack (ECR repos only if empty, CI policy, budget)
	scripts/aws.sh destroy-all
