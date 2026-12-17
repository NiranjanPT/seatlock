#!/usr/bin/env bash
# SeatLock on AWS (P16): one entry point for the Make targets aws-*. Terraform does every AWS change; this script only
# adds the guard rails around it:
#   - the account is checked before anything (969788248493, ap-southeast-2);
#   - running.auto.tfvars is synced with the REAL instance state first, so a stop by the nightly schedule, the idle
#     alarm or the console is never undone by the next apply;
#   - start/stop/myip/demo apply a saved plan only if it changes exactly what they are meant to change;
#   - steps that need the instance check that your current IP is the one the security group allows.
#
# Usage: scripts/aws.sh <plan|apply|up|start|stop|status|myip|hotspot|demo-open|demo-close|autostop-pause|autostop-resume|
#                        ssh|kubeconfig|ansible|smoke|
#                        secrets-plan|secrets-apply|secrets-sync|secrets-check|secrets-new <name>|
#                        plan-destroy|destroy|destroy-all|inventory>
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TF_DIR="$ROOT/infra/terraform/stacks"
PROD="$TF_DIR/prod"
SHARED="$TF_DIR/shared"
SECRETS="$TF_DIR/secrets"
ANSIBLE_DIR="$ROOT/infra/ansible"
GITOPS_DIR="${GITOPS_DIR:-$ROOT/../seatlock-gitops}"
ACCOUNT=969788248493
export AWS_REGION=ap-southeast-2 AWS_DEFAULT_REGION=ap-southeast-2 AWS_PAGER=""
export TF_PLUGIN_CACHE_DIR="${TF_PLUGIN_CACHE_DIR:-$HOME/.terraform.d/plugin-cache}" TF_IN_AUTOMATION=1
SSH_KEY="$HOME/.ssh/seatlock-aws_ed25519"
KUBECONFIG_AWS="$HOME/.kube/seatlock-aws"
APP_NAMESPACE=seatlock-prod
# The operator's copy of prod's secret values (0700, files 0600): the input of stacks/secrets and aws-smoke's login
SECRETS_DIR="$HOME/.config/seatlock/aws"
SECRET_FILES=(jwt_secret db_password admin_email admin_password)
# A dedicated known_hosts: the Elastic IP's host key changes only when the instance is recreated
KNOWN_HOSTS="$HOME/.ssh/known_hosts_seatlock_aws"
SSH_OPTS=(-i "$SSH_KEY" -o IdentitiesOnly=yes -o UserKnownHostsFile="$KNOWN_HOSTS" -o StrictHostKeyChecking=accept-new
          -o ConnectTimeout=10)

red() { printf '\033[31m%s\033[0m\n' "$*"; }
yellow() { printf '\033[33m%s\033[0m\n' "$*"; }
green() { printf '\033[32m%s\033[0m\n' "$*"; }
die() { red "aws.sh: $*" >&2; exit 1; }
mkdir -p "$TF_PLUGIN_CACHE_DIR"

# ------------------------------------------------------------------------------------------------------------ basics
check_account() {
    local account
    account=$(aws sts get-caller-identity --query Account --output text 2>/dev/null) ||
        die "AWS CLI has no working credentials (aws sts get-caller-identity failed)"
    [ "$account" = "$ACCOUNT" ] || die "wrong AWS account $account (expected $ACCOUNT): check AWS_PROFILE"
}

# terraform init with the S3 backend, 3 attempts (the provider download is ~100 MB and registries are slow some days)
tf_init() {
    local dir=$1 i
    # Already initialised with the S3 backend (the marker file holds the backend config): nothing to download
    if [ -f "$dir/.terraform/terraform.tfstate" ] && grep -q '"type": "s3"' "$dir/.terraform/terraform.tfstate"; then
        return 0
    fi
    for i in 1 2 3; do
        if terraform -chdir="$dir" init -input=false -no-color >/dev/null 2>"$dir/.init.err"; then
            rm -f "$dir/.init.err"
            return 0
        fi
        yellow "terraform init ($(basename "$dir")) failed, attempt $i/3: $(tail -1 "$dir/.init.err")"
        sleep 15
    done
    die "terraform init failed 3 times in $dir (see $dir/.init.err)"
}

tf_out() { terraform -chdir="$PROD" output -raw "$1" 2>/dev/null || true; }

instance_id() { tf_out instance_id; }

# The real state from EC2 (pending|running|stopping|stopped|...), empty if there is no instance yet
real_state() {
    local id
    id=$(instance_id)
    [ -n "$id" ] || return 0
    aws ec2 describe-instances --instance-ids "$id" --query 'Reservations[0].Instances[0].State.Name' --output text
}

desired_running() {
    if [ -f "$PROD/running.auto.tfvars" ] && grep -q 'running *= *false' "$PROD/running.auto.tfvars"; then
        echo false
    else
        echo true
    fi
}

write_running() {
    printf '# Written by scripts/aws.sh (make aws-start / aws-stop). Never committed.\nrunning = %s\n' "$1" \
        > "$PROD/running.auto.tfvars"
}

# F33: a stop outside Terraform (nightly schedule, idle alarm, console) must not be undone by the next apply
sync_running() {
    local state desired id reason
    state=$(real_state)
    [ -n "$state" ] || return 0
    desired=$(desired_running)
    id=$(instance_id)
    if [[ "$state" =~ ^(stopped|stopping)$ ]] && [ "$desired" = true ]; then
        reason=$(aws ec2 describe-instances --instance-ids "$id" \
                   --query 'Reservations[0].Instances[0].StateTransitionReason' --output text)
        yellow "The instance is $state although Terraform expects it running: stopped outside Terraform"
        yellow "  ($reason; the nightly schedule, the idle alarm or the console). Recording running = false."
        write_running false
    elif [[ "$state" =~ ^(running|pending)$ ]] && [ "$desired" = false ]; then
        yellow "The instance is $state although Terraform expects it stopped: recording running = true."
        write_running true
    fi
}

current_ip() {
    local ip i
    for i in 1 2 3; do
        ip=$(curl -fsS --max-time 10 https://checkip.amazonaws.com 2>/dev/null | tr -d '[:space:]') && [ -n "$ip" ] &&
            { echo "$ip"; return 0; }
        sleep 3
    done
    die "could not find your public IP (checkip.amazonaws.com)"
}

# What the security group really allows for SSH (not what a tfvars file says): a CIDR, e.g. 203.0.113.7/32
sg_cidr() {
    local sg
    sg=$(tf_out security_group_id)
    [ -n "$sg" ] || return 0
    aws ec2 describe-security-group-rules --filters "Name=group-id,Values=$sg" \
        --query 'SecurityGroupRules[?FromPort==`22` && !IsEgress].CidrIpv4 | [0]' --output text
}

# Is IP $1 inside CIDR $2?
ip_in() { python3 -I -c 'import ipaddress,sys; sys.exit(0 if ipaddress.ip_address(sys.argv[1]) in ipaddress.ip_network(sys.argv[2]) else 1)' "$1" "$2"; }

# F34: a changed IP (phone hotspot) gives hanging SSH and TLS timeouts; say what to do instead
require_ip() {
    local mine allowed
    mine=$(current_ip)
    allowed=$(sg_cidr)
    [ -n "$allowed" ] || die "no security group yet: run make aws-up first"
    ip_in "$mine" "$allowed" ||
        die "Your IP changed (the security group allows $allowed, you are $mine): run \`make aws-myip\` first (or \`make aws-hotspot\` on the Jio hotspot)"
}

require_running() {
    local state
    state=$(real_state)
    [ "$state" = running ] || die "the instance is ${state:-not created}: run make aws-start first"
}

write_myip() {
    local ip=$1
    printf '# Written by scripts/aws.sh (make aws-myip). Never committed.\nmy_ip = "%s"\n' "$ip" > "$PROD/my_ip.auto.tfvars"
}

# Plans into a file and applies it only if every changed resource address matches the regex (and asks nothing:
# the targets that use it are narrow by construction). Anything else in the plan = stop and show it.
guarded_apply() {
    local allowed=$1 what=$2 changes bad
    terraform -chdir="$PROD" plan -input=false -no-color -out=tfplan >/dev/null
    changes=$(terraform -chdir="$PROD" show -json tfplan |
        jq -r '.resource_changes[] | select(.change.actions != ["no-op"]) | "\(.change.actions | join(",")) \(.address)"')
    if [ -z "$changes" ]; then
        green "$what: nothing to change"
        rm -f "$PROD/tfplan"
        return 0
    fi
    bad=$(printf '%s\n' "$changes" | awk '{print $2}' | grep -Ev "$allowed" || true)
    if [ -n "$bad" ]; then
        red "$what: the plan would also change resources it must not touch:"
        printf '%s\n' "$changes"
        rm -f "$PROD/tfplan"
        die "refused. Run make aws-plan to see the whole plan."
    fi
    printf '%s\n' "$changes"
    terraform -chdir="$PROD" apply -input=false -no-color tfplan | tail -2
    rm -f "$PROD/tfplan"
}

write_inventory() {
    local ip host
    ip=$(tf_out public_ip)
    host=$(tf_out host)
    [ -n "$ip" ] || die "no public IP in the Terraform outputs"
    mkdir -p "$ANSIBLE_DIR/inventory"
    cat > "$ANSIBLE_DIR/inventory/aws.yml" <<EOF
# Generated by scripts/aws.sh from Terraform's outputs. Never committed.
all:
  hosts:
    seatlock-k3s:
      ansible_host: $ip
      ansible_user: ubuntu
      ansible_ssh_private_key_file: $SSH_KEY
      ansible_ssh_common_args: -o IdentitiesOnly=yes -o UserKnownHostsFile=$KNOWN_HOSTS -o StrictHostKeyChecking=accept-new
  vars:
    public_ip: $ip
    public_host: $host
EOF
    green "inventory: $ANSIBLE_DIR/inventory/aws.yml ($host)"
}

preflight() {
    command -v terraform >/dev/null && command -v jq >/dev/null && command -v aws >/dev/null ||
        die "needs terraform, jq and the AWS CLI"
    check_account
    tf_init "$SHARED"
    tf_init "$PROD"
}

# ------------------------------------------------------------------------------------------------------------ plan/up
show_plan() {
    local dir=$1
    terraform -chdir="$dir" plan -input=false -no-color -out=tfplan > "$dir/tfplan.txt" 2>&1 ||
        { cat "$dir/tfplan.txt"; die "plan failed in $dir"; }
    sed -n '/Terraform will perform/,$p' "$dir/tfplan.txt" | grep -Ev '^\s*$' || cat "$dir/tfplan.txt" | tail -5
}

check_inputs() {
    [ -f "$SSH_KEY.pub" ] || die "no SSH key: ssh-keygen -t ed25519 -f $SSH_KEY -C seatlock-aws"
    [ -f "$SHARED/budget.auto.tfvars" ] ||
        die "no $SHARED/budget.auto.tfvars (budget_email = \"...\"): create it (git-ignored), see infra/terraform/README.md"
    [ -f "$PROD/my_ip.auto.tfvars" ] || { write_myip "$(current_ip)"; yellow "my_ip set to your current IP"; }
}

cmd_plan() {
    preflight
    check_inputs
    sync_running
    echo "== shared (ECR, CI policy, budget)"; show_plan "$SHARED"
    echo "== prod (network, k3s node, auto-stop, posters bucket)"; show_plan "$PROD"
    yellow "Plans saved (tfplan, tfplan.txt in each stack). Apply them unchanged with: scripts/aws.sh apply"
}

cmd_apply() {
    preflight
    local dir
    for dir in "$SHARED" "$PROD"; do
        [ -f "$dir/tfplan" ] || die "no saved plan in $dir: run make aws-plan first"
    done
    read -r -p "Apply the saved plans for shared and prod in account $ACCOUNT? Type yes: " answer
    [ "$answer" = yes ] || die "not applied"
    for dir in "$SHARED" "$PROD"; do
        echo "== apply $(basename "$dir")"
        terraform -chdir="$dir" apply -input=false -no-color tfplan | tail -25
        rm -f "$dir/tfplan" "$dir/tfplan.txt"
    done
    write_inventory
    terraform -chdir="$PROD" output
}

cmd_up() { cmd_plan; cmd_apply; }

# ------------------------------------------------------------------------------------------------------------ state
wait_https() {
    local url i
    url="$(tf_out public_url)/healthz"
    for i in $(seq 1 60); do
        if curl -fsS --max-time 5 -o /dev/null "$url"; then
            green "up: $url"
            return 0
        fi
        sleep 10
    done
    yellow "not answering yet after 10 min: $url (make aws-status; ArgoCD may still be syncing)"
}

# /healthz is nginx in the web pod: it answers long before the JVMs. The APIs need ~4-5 min more after a start
# (Spring Boot, Flyway, Kafka). Wait until gateway + catalog serve GET /api/v1/movies (200) and auth answers its
# refresh endpoint (401 without a cookie; 502/503 while starting). Booking sits behind the gateway's JWT check, so it
# cannot be probed without a login; it starts together with the others. API_WAIT_S overrides the 8-min timeout.
wait_api() {
    local base=$1 waited=0 limit=${API_WAIT_S:-480} movies auth
    yellow "warming up: the page is up, the APIs (JVMs) are usually ready ~4-5 min after it. Waiting up to $((limit / 60)) min..."
    while :; do
        movies=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$base/api/v1/movies" || true)
        auth=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -X POST -H 'X-Auth-Client: web' \
            "$base/api/v1/auth/refresh" || true)
        if [ "$movies" = 200 ] && [ "$auth" = 401 ]; then
            green "APIs ready after ${waited} s: GET /api/v1/movies 200, auth refresh 401 (no cookie)"
            return 0
        fi
        if [ "$waited" -ge "$limit" ]; then
            red "APIs not ready after $((limit / 60)) min (movies $movies, auth $auth): make aws-status, then the pods (make aws-kubeconfig)"
            return 1
        fi
        printf '  %3d s: movies %s, auth %s\n' "$waited" "$movies" "$auth"
        sleep 15
        waited=$((waited + 15))
    done
}

cmd_start() {
    preflight
    sync_running
    write_running true
    guarded_apply '^module\.node\.aws_ec2_instance_state\.node$' "aws-start"
    aws ec2 wait instance-running --instance-ids "$(instance_id)"
    green "instance running: $(tf_out public_url)"
    if ! ip_in "$(current_ip)" "$(sg_cidr)"; then
        yellow "Your IP is not the one the security group allows: run make aws-myip to reach the site"
    else
        wait_https && wait_api "$(tf_out public_url)"
    fi
}

cmd_stop() {
    preflight
    sync_running
    write_running false
    guarded_apply '^module\.node\.aws_ec2_instance_state\.node$' "aws-stop"
    aws ec2 wait instance-stopped --instance-ids "$(instance_id)"
    green "instance stopped. Still billed while stopped: the EBS volume (30 GB gp3 ~\$2.88/month) and the Elastic IP"
    green "(~\$3.65/month); ECR images and S3 objects by the GB. Nothing per hour of compute."
}

write_operator_cidr() {
    printf '# Written by scripts/aws.sh (make aws-hotspot / aws-myip). Never committed.\noperator_cidr = "%s"\n' "$1" \
        > "$PROD/operator_cidr.auto.tfvars"
}

# Strict mode: only your current IP (/32)
cmd_myip() {
    preflight
    sync_running
    local ip
    ip=$(current_ip)
    write_myip "$ip"
    write_operator_cidr ""
    guarded_apply '^module\.node\.aws_vpc_security_group_ingress_rule\.(ssh|k3s_api|https)$' "aws-myip ($ip/32)"
}

# Hotspot mode: the carrier's block, because its CGNAT rotates the public IPv4 every few minutes (P16, 7 Dec)
HOTSPOT_CIDR="${HOTSPOT_CIDR:-152.56.0.0/14}"
cmd_hotspot() {
    preflight
    sync_running
    local ip
    ip=$(current_ip)
    ip_in "$ip" "$HOTSPOT_CIDR" || die "your IP $ip is not in $HOTSPOT_CIDR: use make aws-myip (or HOTSPOT_CIDR=...)"
    write_operator_cidr "$HOTSPOT_CIDR"
    guarded_apply '^module\.node\.aws_vpc_security_group_ingress_rule\.(ssh|k3s_api|https)$' "aws-hotspot ($HOTSPOT_CIDR)"
    yellow "SSH, the k3s API and HTTPS are open to $HOTSPOT_CIDR (your carrier). Back to strict: make aws-myip"
}

# A session that runs past 01:30 IST: pause only the nightly schedule (state DISABLED, in place); the idle alarm stays.
# Resume before you leave: make aws-status shows the schedule's state.
cmd_autostop() {
    local paused=$1
    preflight
    sync_running
    printf '# Written by scripts/aws.sh (make aws-autostop-pause / aws-autostop-resume). Never committed.\nnightly_stop_paused = %s\n' \
        "$paused" > "$PROD/nightly_stop.auto.tfvars"
    guarded_apply '^module\.auto_stop\.aws_scheduler_schedule\.nightly_stop\[0\]$' "nightly stop paused = $paused"
    [ "$paused" = false ] || yellow "The 01:30 IST stop will not fire until: make aws-autostop-resume (the idle alarm still works)"
}

cmd_demo() {
    local open=$1
    preflight
    sync_running
    printf '# Written by scripts/aws.sh (make aws-demo-open / aws-demo-close). Never committed.\npublic_web = %s\n' \
        "$open" > "$PROD/public_web.auto.tfvars"
    guarded_apply '^module\.node\.aws_vpc_security_group_ingress_rule\.https$' "HTTPS open to everyone = $open"
}

# ------------------------------------------------------------------------------------------------------------ status
next_stop() {
    local name=$1 expr tz state
    read -r state expr tz < <(aws scheduler get-schedule --name "$name" \
        --query '[State, ScheduleExpression, ScheduleExpressionTimezone]' --output text 2>/dev/null) || return 0
    if [[ "$expr" =~ ^cron\(([0-9]+)\ ([0-9]+)\ \*\ \*\ \?\ \*\)$ ]]; then
        local m=${BASH_REMATCH[1]} h=${BASH_REMATCH[2]} today next
        today=$(TZ="$tz" date +%Y-%m-%d)
        next=$(TZ="$tz" date -d "$today $h:$m" +%s)
        [ "$next" -gt "$(date +%s)" ] || next=$(TZ="$tz" date -d "$today $h:$m + 1 day" +%s)
        if [ "$state" = DISABLED ]; then
            echo "DISABLED: paused, no nightly stop (make aws-autostop-resume) ($expr $tz)"
        else
            echo "$state, next stop $(TZ="$tz" date -d "@$next" '+%a %d %b %H:%M %Z') ($expr $tz)"
        fi
    else
        echo "$state, $expr $tz"
    fi
}

cmd_status() {
    preflight
    sync_running
    local id state ip host url mine allowed
    id=$(instance_id)
    if [ -z "$id" ]; then
        yellow "No prod environment (make aws-plan, then aws-up)."
    else
        state=$(real_state)
        ip=$(tf_out public_ip); host=$(tf_out host); url=$(tf_out public_url)
        echo "Instance   $id  $(aws ec2 describe-instances --instance-ids "$id" \
            --query 'Reservations[0].Instances[0].[InstanceType,LaunchTime]' --output text)  state: $state"
        echo "Address    $ip  $url"
        mine=$(current_ip); allowed=$(sg_cidr)
        if ip_in "$mine" "$allowed"; then
            echo "Your IP    $mine (allowed: $allowed$( [ "${allowed#*/}" != 32 ] && echo ', hotspot mode: make aws-myip for strict'))"
        else
            red "Your IP    $mine, but the security group allows $allowed: make aws-myip (or aws-hotspot)"
        fi
        echo "HTTPS      $(grep -q 'public_web *= *true' "$PROD/public_web.auto.tfvars" 2>/dev/null &&
            echo 'open to everyone (demo: make aws-demo-close)' || echo 'your IP only')"
        echo "Auto-stop  schedule: $(next_stop "$(terraform -chdir="$PROD" output -json auto_stop | jq -r .schedule)")"
        echo "           idle alarm: $(aws cloudwatch describe-alarms --alarm-names seatlock-idle-stop \
            --query 'MetricAlarms[0].[StateValue, Threshold]' --output text 2>/dev/null | awk '{print $1", CPU < "$2" % for 60 min"}')"
        if [ "$state" = running ] && ip_in "$mine" "$allowed" && [ -f "$KUBECONFIG_AWS" ]; then
            echo "ArgoCD:"
            KUBECONFIG="$KUBECONFIG_AWS" kubectl get applications -n argocd --request-timeout=10s \
                -o custom-columns='  NAME:.metadata.name,SYNC:.status.sync.status,HEALTH:.status.health.status,REVISION:.status.sync.revision' \
                2>/dev/null || yellow "  (k3s API not reachable)"
        fi
        if [ "$state" = stopped ]; then
            echo "Stopped: billed for the EBS volume and the Elastic IP only (+ ECR/S3 storage)."
        fi
        drift_checks "$url"
    fi
    echo "Budget     $(aws budgets describe-budget --account-id "$ACCOUNT" --budget-name seatlock-monthly \
        --query 'Budget.CalculatedSpend.[ActualSpend.Amount, ForecastedSpend.Amount]' --output text 2>/dev/null |
        awk '{printf "this month $%.2f actual, $%.2f forecast (gross, credits not subtracted)", $1, $2}')"
    echo "Credits    $(aws freetier get-account-plan-state \
        --query '[accountPlanType, accountPlanRemainingCredits.amount, accountPlanExpirationDate]' --output text 2>/dev/null |
        awk '{printf "%s plan, $%.2f left, expires %s", $1, $2, substr($3,1,10)}')"
}

# values-aws.yaml must agree with Terraform: the public URL (cookie, CORS, CSP, S3 CORS) and S3's address ranges
drift_checks() {
    local url=$1 values="$GITOPS_DIR/charts/seatlock/values-aws.yaml" committed tf_cidrs git_cidrs
    [ -f "$values" ] || return 0
    committed=$(grep -E '^publicUrl:' "$values" | awk '{print $2}')
    if [ "$committed" != "$url" ]; then
        red "Drift      values-aws.yaml publicUrl is $committed, Terraform says $url"
    fi
    tf_cidrs=$(terraform -chdir="$PROD" output -json s3_prefix_list_cidrs | jq -r '.[]' | sort | tr '\n' ' ')
    git_cidrs=$(grep -A200 'catalogExtraEgress:' "$values" | grep -Eo 'cidr: *[0-9./]+' | awk '{print $2}' |
        grep -v '^169\.254\.169\.254/32$' | sort | tr '\n' ' ')
    if [ "$tf_cidrs" != "$git_cidrs" ]; then
        red "Drift      catalogExtraEgress S3 ranges differ from AWS' prefix list: [$git_cidrs] vs [$tf_cidrs]"
    fi
}

# ------------------------------------------------------------------------------------------------------------ access
cmd_ssh() {
    preflight >/dev/null
    require_running
    require_ip
    exec ssh "${SSH_OPTS[@]}" "ubuntu@$(tf_out public_ip)" "$@"
}

cmd_kubeconfig() {
    preflight >/dev/null
    require_running
    require_ip
    local ip
    ip=$(tf_out public_ip)
    mkdir -p "$(dirname "$KUBECONFIG_AWS")"
    umask 077
    ssh "${SSH_OPTS[@]}" "ubuntu@$ip" sudo cat /etc/rancher/k3s/k3s.yaml |
        sed -e "s#https://127.0.0.1:6443#https://$ip:6443#" -e 's/: default$/: seatlock-aws/' > "$KUBECONFIG_AWS.tmp"
    mv "$KUBECONFIG_AWS.tmp" "$KUBECONFIG_AWS"
    chmod 600 "$KUBECONFIG_AWS"
    green "kubeconfig: $KUBECONFIG_AWS (0600, server https://$ip:6443). KUBECONFIG=$KUBECONFIG_AWS kubectl get nodes"
}

# The playbook runs with ONE known Ansible: the pipx install (package "ansible", which bundles the collections), never
# whatever comes first on PATH. Another ansible-playbook earlier on PATH (Anaconda's, for example) has no collections
# and fails only at the first task that needs one. Override: ANSIBLE_PLAYBOOK=/path/to/ansible-playbook make aws-ansible
ANSIBLE_PLAYBOOK="${ANSIBLE_PLAYBOOK:-$HOME/.local/bin/ansible-playbook}"
# Every collection the playbook (or a role) may use; checked before anything connects to the node
ANSIBLE_COLLECTIONS=(ansible.posix kubernetes.core amazon.aws community.general)

# Fail fast, before the node is touched, unless that ansible-playbook exists and sees every required collection.
# The ansible-galaxy next to it is asked, so the check sees the same Python environment the playbook will run in.
check_ansible() {
    local galaxy installed c missing=()
    [ -x "$ANSIBLE_PLAYBOOK" ] ||
        die "no ansible-playbook at $ANSIBLE_PLAYBOOK. Install: pipx install --include-deps ansible (or set ANSIBLE_PLAYBOOK)"
    galaxy="$(dirname "$ANSIBLE_PLAYBOOK")/ansible-galaxy"
    [ -x "$galaxy" ] || die "no ansible-galaxy next to $ANSIBLE_PLAYBOOK: cannot check the collections"
    installed=$("$galaxy" collection list 2>/dev/null | awk '{print $1}') ||
        die "$galaxy collection list failed"
    for c in "${ANSIBLE_COLLECTIONS[@]}"; do
        grep -qxF "$c" <<<"$installed" || missing+=("$c")
    done
    [ ${#missing[@]} -eq 0 ] ||
        die "$ANSIBLE_PLAYBOOK is missing the collection(s) ${missing[*]}. Install: $galaxy collection install ${missing[*]}"
    echo "ansible: $ANSIBLE_PLAYBOOK ($("$ANSIBLE_PLAYBOOK" --version 2>/dev/null | head -1)), collections OK: ${ANSIBLE_COLLECTIONS[*]}"
}

cmd_ansible() {
    check_ansible
    preflight >/dev/null
    require_running
    require_ip
    write_inventory
    cd "$ANSIBLE_DIR"
    "$ANSIBLE_PLAYBOOK" -i inventory/aws.yml site.yml "$@"
}

cmd_smoke() {
    preflight >/dev/null
    require_running
    require_ip
    [ -f "$SECRETS_DIR/admin_email" ] && [ -f "$SECRETS_DIR/admin_password" ] ||
        die "no admin credentials in $SECRETS_DIR (created by make aws-secrets-plan)"
    BASE_URL=$(tf_out public_url) ADMIN_EMAIL=$(cat "$SECRETS_DIR/admin_email") \
        ADMIN_PASSWORD=$(cat "$SECRETS_DIR/admin_password") "$ROOT/scripts/smoke.sh"
}

# ------------------------------------------------------------------------------------------------------------ secrets
# P17: file (operator) -> Terraform value_wo -> SSM /seatlock/prod/* -> External Secrets Operator -> Kubernetes Secret.
# No value is ever printed or passed as a command-line argument (visible in `ps`).
param_name() { echo "/seatlock/prod/${1//_/-}"; }

# A new random value into $SECRETS_DIR/<name>: letters and digits only, safe in YAML, URLs and shells
generate_secret() {
    local name=$1 length
    case "$name" in
        jwt_secret) length=64 ;;
        db_password) length=32 ;;
        admin_password) length=24 ;;
        *) die "cannot generate $name (jwt_secret, db_password or admin_password)" ;;
    esac
    (umask 077; python3 -I -c 'import secrets, string, sys
print("".join(secrets.choice(string.ascii_letters + string.digits) for _ in range(int(sys.argv[1]))))' "$length" \
        > "$SECRETS_DIR/$name")
}

# Every value file exists. A missing one is generated only for a NEW environment: if SSM already has that parameter, a
# fresh value would silently differ from what prod uses.
ensure_secret_files() {
    local name existing
    (umask 077; mkdir -p "$SECRETS_DIR")
    for name in "${SECRET_FILES[@]}"; do
        [ ! -s "$SECRETS_DIR/$name" ] || continue
        existing=$(aws ssm get-parameters --names "$(param_name "$name")" --query 'length(Parameters)' --output text)
        [ "$existing" = 0 ] ||
            die "$SECRETS_DIR/$name is missing but $(param_name "$name") exists in SSM: restore the file, do not generate"
        if [ "$name" = admin_email ]; then
            (umask 077; sed -n 's/^ADMIN_EMAIL=//p' "$ROOT/.env" | tail -1 > "$SECRETS_DIR/admin_email")
            [ -s "$SECRETS_DIR/admin_email" ] || die "no ADMIN_EMAIL in .env"
        else
            generate_secret "$name"
        fi
        yellow "created $SECRETS_DIR/$name"
    done
}

# Call only in a subshell: the values live in the environment of that one terraform process
load_secret_vars() {
    local name
    # Terraform's and the SDK's debug logs contain request bodies, i.e. the values
    unset TF_LOG TF_LOG_CORE TF_LOG_PROVIDER TF_LOG_PATH
    for name in "${SECRET_FILES[@]}"; do
        export "TF_VAR_$name=$(cat "$SECRETS_DIR/$name")"
    done
}

# scan <what> <file>: no secret value may be in the file. grep -c reads to the end (-q could stop early), and the
# positive control proves that the file really holds what we think it does.
scan() {
    local what=$1 file=$2 name hits bad=0
    if ! grep -qa seatlock "$file"; then
        red "FAIL  $what: empty or unreadable, nothing was checked"
        return 1
    fi
    for name in "${SECRET_FILES[@]}"; do
        hits=$(grep -caFf "$SECRETS_DIR/$name" "$file" || true)
        if [ "$hits" != 0 ]; then
            red "FAIL  $what contains $name"
            bad=1
        fi
    done
    [ $bad = 1 ] || green "OK    $what: none of the ${#SECRET_FILES[@]} values"
    return $bad
}

scan_plan() {
    local tmp rc=0
    tmp=$(mktemp -d)
    # A plan file is a zip: scan what is inside
    unzip -p "$SECRETS/tfplan" > "$tmp/plan"
    terraform -chdir="$SECRETS" show -json tfplan >> "$tmp/plan"
    scan "the saved plan" "$tmp/plan" || rc=1
    rm -r "$tmp"
    return $rc
}

cmd_secrets_plan() {
    check_account
    tf_init "$SECRETS"
    ensure_secret_files
    (load_secret_vars; show_plan "$SECRETS")
    scan_plan || { rm -f "$SECRETS/tfplan"; die "a value is in the plan file: plan deleted"; }
    yellow "Plan saved. Apply it unchanged with: make aws-secrets-apply"
}

cmd_secrets_apply() {
    check_account
    tf_init "$SECRETS"
    [ -f "$SECRETS/tfplan" ] || die "no saved plan: run make aws-secrets-plan first"
    read -r -p "Write the planned secrets to SSM /seatlock/prod in account $ACCOUNT? Type yes: " answer
    [ "$answer" = yes ] || die "not applied"
    (load_secret_vars; terraform -chdir="$SECRETS" apply -input=false -no-color tfplan | tail -15)
    rm -f "$SECRETS/tfplan" "$SECRETS/tfplan.txt"
}

kube() { KUBECONFIG="$KUBECONFIG_AWS" kubectl --request-timeout=20s "$@"; }

# Ask ESO to read SSM now instead of at the next refreshInterval, and wait until it has
cmd_secrets_sync() {
    preflight >/dev/null
    require_running
    require_ip
    local es before after ready i
    for es in seatlock-jwt seatlock-db seatlock-admin; do
        before=$(kube get externalsecret "$es" -n "$APP_NAMESPACE" -o jsonpath='{.status.refreshTime}')
        # refreshTime has a resolution of one second
        sleep 1
        kube annotate externalsecret "$es" -n "$APP_NAMESPACE" "force-sync=$(date +%s)" --overwrite >/dev/null
        for i in $(seq 1 30); do
            read -r after ready < <(kube get externalsecret "$es" -n "$APP_NAMESPACE" \
                -o jsonpath='{.status.refreshTime} {.status.conditions[?(@.type=="Ready")].status}{"\n"}')
            [ "$after" != "$before" ] && [ "$ready" = True ] && break
            [ "$i" != 30 ] || die "$es did not sync: kubectl -n $APP_NAMESPACE describe externalsecret $es"
            sleep 2
        done
        green "$es synced at $after"
    done
    yellow "The pods still run with the old values until their revision is bumped in values-aws.yaml (docs/runbooks.md)"
}

# Read-only proof: file = SSM = Kubernetes Secret, and no value in the Terraform states or in git. Prints OK/FAIL only.
cmd_secrets_check() {
    check_account
    local name rc=0 tmp dir value key secret
    tmp=$(mktemp -d)
    for name in "${SECRET_FILES[@]}"; do
        value=$(aws ssm get-parameter --name "$(param_name "$name")" --with-decryption --query Parameter.Value --output text)
        if [ "$value" = "$(cat "$SECRETS_DIR/$name")" ]; then green "OK    SSM $(param_name "$name") = your file"
        else red "FAIL  SSM $(param_name "$name") differs from your file"; rc=1; fi
        if [ "$(real_state)" = running ]; then
            secret="seatlock-${name%%_*}"
            key=${name^^}
            if [ "$value" = "$(kube get secret "$secret" -n "$APP_NAMESPACE" -o "jsonpath={.data.$key}" | base64 -d)" ]; then
                green "OK    Secret $secret/$key = SSM"
            else red "FAIL  Secret $secret/$key differs from SSM (make aws-secrets-sync?)"; rc=1; fi
        fi
    done
    unset value
    for dir in "$SECRETS" "$PROD" "$SHARED"; do
        tf_init "$dir"
        terraform -chdir="$dir" state pull > "$tmp/state"
        scan "Terraform state $(basename "$dir")" "$tmp/state" || rc=1
    done
    for dir in "$ROOT" "$GITOPS_DIR" "$ROOT/../seatlock-jenkins-lib"; do
        # Contents and messages. Not the author lines: the admin logs in with the address the commits are signed with,
        # which is public by nature (a login name, not a credential)
        git -C "$dir" log --all -p --format='commit %H%n%B' > "$tmp/git"
        scan "git history of $(basename "$(cd "$dir" && pwd)")" "$tmp/git" || rc=1
    done
    rm -r "$tmp"
    return $rc
}

# First step of a rotation: a new value on this machine only (the old one is kept as <name>.prev). Nothing reaches AWS
# until its number in stacks/secrets/main.tf is bumped and the plan is applied.
cmd_secrets_new() {
    local name=${1:-}
    [ -s "$SECRETS_DIR/$name" ] && [ -n "$name" ] || die "usage: scripts/aws.sh secrets-new jwt_secret|db_password|admin_password"
    cp -p "$SECRETS_DIR/$name" "$SECRETS_DIR/$name.prev"
    generate_secret "$name"
    green "new $name in $SECRETS_DIR (old: $name.prev). Next: bump ${name//_/-} in infra/terraform/stacks/secrets/main.tf"
}

# ------------------------------------------------------------------------------------------------------------ destroy
cmd_plan_destroy() {
    preflight
    terraform -chdir="$PROD" plan -destroy -input=false -no-color | sed -n '/Terraform will perform/,$p' | grep -Ev '^\s*$'
    yellow "Not applied. make aws-destroy would do exactly this (shared stack and the state bucket stay)."
}

confirm_account() {
    read -r -p "$1 Type the account id ($ACCOUNT) to confirm: " answer
    [ "$answer" = "$ACCOUNT" ] || die "not confirmed"
}

cmd_destroy() {
    preflight
    terraform -chdir="$PROD" plan -destroy -input=false -no-color -out=tfplan | sed -n '/Terraform will perform/,$p' |
        grep -Ev '^\s*$'
    confirm_account "Destroy the PROD stack (instance, its EBS volume = the database, the Elastic IP, the posters bucket)?"
    terraform -chdir="$PROD" apply -input=false -no-color tfplan | tail -3
    rm -f "$PROD/tfplan" "$ANSIBLE_DIR/inventory/aws.yml" "$PROD/running.auto.tfvars"
    [ -f "$KNOWN_HOSTS" ] && rm -f "$KNOWN_HOSTS"
    green "prod destroyed. A new aws-up starts EMPTY (Decision 10) on a NEW Elastic IP, i.e. a new host: commit the new"
    green "publicUrl and S3 ranges to values-aws.yaml (make aws-status shows the drift); k3s and the certificate are new."
}

cmd_destroy_all() {
    cmd_destroy
    preflight
    tf_init "$SECRETS"
    confirm_account "Also delete the secrets in SSM /seatlock/prod (your copies in $SECRETS_DIR stay)?"
    (load_secret_vars; terraform -chdir="$SECRETS" destroy -input=false -no-color -auto-approve | tail -3)
    confirm_account "Also destroy the SHARED stack (ECR repositories: refused while they hold images; CI policy; budget)?"
    terraform -chdir="$SHARED" destroy -input=false -no-color -auto-approve | tail -3
}

case "${1:-}" in
    plan) cmd_plan ;;
    apply) cmd_apply ;;
    up) cmd_up ;;
    start) cmd_start ;;
    stop) cmd_stop ;;
    status) cmd_status ;;
    myip) cmd_myip ;;
    hotspot) cmd_hotspot ;;
    demo-open) cmd_demo true ;;
    demo-close) cmd_demo false ;;
    autostop-pause) cmd_autostop true ;;
    autostop-resume) cmd_autostop false ;;
    ssh) shift; cmd_ssh "$@" ;;
    kubeconfig) cmd_kubeconfig ;;
    ansible) shift; cmd_ansible "$@" ;;
    smoke) cmd_smoke ;;
    secrets-plan) cmd_secrets_plan ;;
    secrets-apply) cmd_secrets_apply ;;
    secrets-sync) cmd_secrets_sync ;;
    secrets-check) cmd_secrets_check ;;
    secrets-new) shift; cmd_secrets_new "$@" ;;
    plan-destroy) cmd_plan_destroy ;;
    destroy) cmd_destroy ;;
    destroy-all) cmd_destroy_all ;;
    inventory) preflight >/dev/null; write_inventory ;;
    *) sed -n '2,14p' "$0"; exit 2 ;;
esac
