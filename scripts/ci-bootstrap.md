# CI bootstrap: one-time steps by hand

The dev tools (Jenkins, SonarQube + PostgreSQL, Nexus) are defined in `devtools/` and configured as code
(`devtools/jenkins/casc/casc.yaml`, the provisioning scripts). Secrets are the exception: they never go into git, so
these steps are done once by hand. Nothing here is needed again after a restart (`make devtools-down` / `-up`).

## 0. Start the dev tools
```bash
cp devtools/.env.example devtools/.env    # then edit: DOCKER_GID (getent group docker | cut -d: -f3) and
                                          # SONAR_DB_PASSWORD (openssl rand -hex 24)
make devtools-up                          # Jenkins :8090, SonarQube :9000, Nexus :8091 (+ Docker registry :8092)
make devtools-status
```
While a pipeline runs, keep only the dev tools up: `make infra-down` (volumes are kept; CI does not need the infra,
its ITs start their own containers with Testcontainers), no app containers, n8n and minikube stopped.

## 1. Nexus (http://localhost:8091)
The admin password was already changed from the initial one (the first setup in `~/devops-tools`).
```bash
devtools/nexus/provision.sh
```
It asks for the admin password and two new passwords:
- `seatlock-ci`: Jenkins deploys Maven artifacts and pushes images with it;
- `seatlock-pull`: read-only Docker pulls (the Kubernetes pull secret in P14).

It sets up:
- the Docker Bearer Token realm;
- the Maven repositories: `maven-central`, `maven-releases`, `maven-snapshots` and the `maven-public` group;
- `seatlock-docker`, a Docker hosted repository on `127.0.0.1:8092`;
- the two roles and users;
- three housekeeping tasks.

It is idempotent: a re-run also rotates both passwords.

## 2. SonarQube (http://localhost:9000)
1. Log in as `admin` / `admin`. SonarQube forces a new password: choose one and keep it in your password manager.
2. Run:
   ```bash
   devtools/sonar/provision.sh
   ```
   It asks for the admin password (or an admin token `squ_...`). It creates or repairs:
   - the quality gate **SeatLock way** (the default gate);
   - the projects `seatlock-backend` and `seatlock-frontend`;
   - the user `jenkins-ci` (Execute Analysis + Create Projects) with a user token `jenkins-ci-<timestamp>`;
   - webhook validation: `sonar.validateWebhooks` stays **on**, and `sonar.validateWebhooks.allowedAddresses` is set to
     the `seatlock-devtools` Docker subnet only (read from `docker network inspect`). SonarQube refuses webhooks to
     private addresses otherwise ("Invalid URL: ... private network addresses");
   - the webhook `Jenkins` → `http://jenkins:8080/sonarqube-webhook/`, with a secret. SonarQube reaches Jenkins by
     its compose service name on that network.

   The first run writes the token and the webhook secret to `devtools/.secrets/` (git-ignored, mode 600; the script
   refuses to write there if `git check-ignore` does not confirm it).

   **Re-runs keep the secrets:**
   - An existing `jenkins-ci-*` token and an existing webhook (with its secret) are left unchanged, so Jenkins needs
     no update. Everything else is checked and repaired.
   - If only the webhook's name or URL is wrong, the script asks for the current secret (`read -s`) and keeps it.
   - `devtools/sonar/provision.sh --rotate` replaces both: it revokes the old `jenkins-ci-*` tokens and issues a new
     one, gives the webhook a new secret and writes both files. Then update both Jenkins credentials.

## 3. Jenkins credentials (http://localhost:8090 → Manage Jenkins → Credentials → System → Global)
The pipeline expects exactly these IDs. Kind and value for each:

| ID | Kind | Value | Status |
|---|---|---|---|
| `github-creds` | Username with password | GitHub user + a personal access token (read access to both repos) | exists |
| `nexus-deploy` | Username with password | `seatlock-ci` + the password from step 1 | **new** |
| `sonar-token` | Secret text | contents of `devtools/.secrets/sonar-token` | **update** (the old one was for the H2 SonarQube) |
| `sonar-webhook-secret` | Secret text | contents of `devtools/.secrets/sonar-webhook-secret` | **new** |
| `nvd-api-key` | Secret text | NVD API key (https://nvd.nist.gov/developers/request-an-api-key) | exists |
| `slack-token` | Secret text | Slack bot token for workspace `niranjan-devops` (channel `#seatlock-ci`) | exists |
| `github-gitops-push` | Username with password | GitHub user + a **fine-grained** token for `seatlock-gitops` only, permission Contents: read and write (P14) | exists (6 Dec 2026) |

`github-gitops-push` is used only by the gitops bump (seatlock-lib `gitopsBump`): it commits the new image tag to
seatlock-gitops, which ArgoCD deploys. It is separate from `github-creds` on purpose: the token that can change what
runs in the cluster cannot touch the application repositories, and the checkout token every build uses cannot deploy.

Then delete the two files:
```bash
shred -u devtools/.secrets/sonar-token devtools/.secrets/sonar-webhook-secret
```

The other existing IDs (`aws-access-key-id`, `aws-secret-access-key`, `dockerhub-creds`) are not used by P13. Keep
them (ECR push in P16). The `nexus-creds` credential (Nexus **admin**) is also unused now: the pipeline only uses the
deploy user. You can delete it.

## 4. Optional: an API token for scripted checks
Jenkins → your user → Security → API Token → "Add new token". Put it into `devtools/.env` (git-ignored):
```
JENKINS_USER=<your user>
JENKINS_API_TOKEN=<token>
```
It lets scripts (and Claude Code) start builds and read stage times through the REST API. Revoke it when P13 is done.

## 5. ArgoCD on minikube (P14): first login and password reset
`make argocd-up` installs ArgoCD (chart pinned in `seatlock-gitops/bootstrap/argocd/versions.env`); UI and CLI at
https://argocd.seatlock.local (needs `make k8s-tls` and the /etc/hosts line).
- **First login:** `argocd admin initial-password -n argocd`, then `argocd login argocd.seatlock.local --grpc-web
  --username admin`, `argocd account update-password`, `kubectl -n argocd delete secret argocd-initial-admin-secret`.
- **Reset** (forgotten password, or the initial secret does not work, as on 6 Dec 2026): put a new bcrypt hash into
  `argocd-secret`; the exact commands, with the password read without echo, are in the seatlock-gitops README
  ("ArgoCD admin password"). A new `admin.passwordMtime` ends every older session. `make argocd-up` keeps the reset
  password (the chart renders argocd-secret without data keys; Helm's three-way merge leaves the live keys alone:
  checked by the hash's fingerprint before and after an upgrade).

## Why there is no webhook from GitHub
GitHub cannot reach a laptop behind NAT. The multibranch jobs `seatlock` and `seatlock-gitops` scan their repositories
every 2 minutes instead (`periodicFolderTrigger`, casc.yaml). They build every new commit of every branch, except
`renovate/*` (below); a release tag is built by hand.

## Renovate pull requests: run their pipeline by hand before merging
Renovate (the Mend GitHub App, `renovate.json` in each repository) opens dependency pull requests weekly and never
merges them. Its branches are named `renovate/...`.
- **`seatlock` and `seatlock-gitops`**: `renovate/*` branches are discovered but **never built automatically**
  (`buildStrategies` in casc.yaml, plugin basic-branch-build-strategies): a full pipeline for every bump would load
  this laptop for nothing.
- **Before merging a Renovate pull request**, open Jenkins → the job → the `renovate/...` branch → **Build Now**, and
  merge only when it is green (tests, quality gates, Dependency-Check and Trivy: Trivy is the real test of a base-image
  bump). A branch build publishes nothing and deploys nothing.
- **`seatlock-jenkins-lib`**: its job builds `main` only. Run `./mvnw test` on the Renovate branch (or the command in
  its README) before merging.

## Security trade-off, said out loud
Jenkins gets the host's `/var/run/docker.sock` (and so do its agent containers): whoever can run a pipeline here
controls the Docker daemon, which means root on this laptop. That is acceptable only for a single-user laptop. A real
setup uses ephemeral agents without the socket: Kubernetes agents, rootless BuildKit or a remote builder.

The Testcontainers ITs publish their throwaway Postgres/Redis/Kafka/MinIO/Mailpit ports on the host, on random high
ports, only while the build runs: Ryuk removes them when the test JVM ends, including after an aborted build.
