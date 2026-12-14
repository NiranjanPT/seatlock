# infra/terraform: SeatLock on AWS

Two stacks, each with its own state:

| Stack | What | Lives |
|---|---|---|
| `stacks/shared` | ECR repositories (imported) + lifecycle rules, the CI's push policy for IAM user `jenkins-ci`, the monthly budget with email alerts | as long as the project |
| `stacks/prod` | VPC (one public subnet, IGW, S3 gateway endpoint, no NAT), the k3s node (EC2 m7i-flex.large, 30 GB gp3 encrypted, Elastic IP, security group, instance profile), the auto-stop safety nets, the posters bucket | only while you need prod |

The prod stack uses three modules: `modules/network`, `modules/k3s-node` and `modules/auto-stop`.

Use the Make targets in the repository root (`make aws-plan`, `aws-apply`, `aws-start`, `aws-stop`, `aws-status`,
`aws-myip`, ...; see `make help`). They call `scripts/aws.sh`, which adds the guard rails:
- the account check;
- the real-state sync before every plan;
- applies that refuse any change outside their scope;
- the "your IP changed" check.

## Variables and the files that set them (all git-ignored: `*.tfvars`)
| File | Variable | Written by |
|---|---|---|
| `stacks/shared/budget.auto.tfvars` | `budget_email` | you, once (never committed) |
| `stacks/prod/my_ip.auto.tfvars` | `my_ip` | `make aws-myip` (run it first in every session) |
| `stacks/prod/operator_cidr.auto.tfvars` | `operator_cidr` | `make aws-hotspot` (the carrier's block, see "Jio" below) / `aws-myip` (empty = only `my_ip`) |
| `stacks/prod/running.auto.tfvars` | `running` | `make aws-start` / `aws-stop`; synced with the real instance state before every plan |
| `stacks/prod/public_web.auto.tfvars` | `public_web` | `make aws-demo-open` / `aws-demo-close` |
| `stacks/prod/nightly_stop.auto.tfvars` | `nightly_stop_paused` | `make aws-autostop-pause` / `aws-autostop-resume` (only the schedule's state; the idle alarm stays) |

The defaults are in `stacks/*/variables.tf`:
- the pinned Ubuntu 24.04 AMI;
- the instance type and disk size;
- the auto-stop: 01:30 Asia/Kolkata and idle CPU < 20 % for 60 min (`auto_stop_enabled = false` turns both off).
  The 20 % is measured, not guessed (P16 F-A1): the node idles at 17.4–18.0 % average CPU (k3s, Kafka ~190m,
  PostgreSQL, ArgoCD, five JVMs) and light use runs at 21–25 %. The first value, 3 %, could never fire. Future work:
  an alarm on NetworkIn ("no traffic for an hour"), which does not depend on the stack's idle CPU.

The SSH key is `~/.ssh/seatlock-aws_ed25519` (generated locally with
`ssh-keygen -t ed25519 -f ~/.ssh/seatlock-aws_ed25519 -C seatlock-aws`). Only its public half goes to AWS (key pair
`seatlock-aws`).

## Every session: the operator's IP first
- **`make aws-myip` first, every session.** The security group allows SSH (22), the k3s API (6443) and HTTPS (443)
  only from your current IP (/32). The targets that need the instance compare checkip.amazonaws.com with the rule
  and stop with "your IP changed" instead of hanging.
- **On the Jio phone hotspot, `make aws-hotspot`** (the carrier block `152.56.0.0/14`) for SSH and kubectl. Jio's
  carrier-grade NAT uses **a different public IP per destination port** (P16 F-N1): web traffic left from
  152.58.6.205 while the node saw SSH from 152.58.7.169. So a /32 keeps 443 working but 22 and 6443 time out.
  `make aws-myip` ends hotspot mode: do it before you leave.
- **Check the clock before any AWS call** (`timedatectl`: "System clock synchronized: yes"). On 7 Dec the laptop's
  clock jumped **5 h 30 min ahead** after a suspend (the RTC is kept in local time for a Windows dual boot). AWS rejects
  requests signed with a skewed clock, so Terraform, the CLI and the CI's ECR login all failed, and Jenkins' branch
  scan was stamped in the future (it did not scan again until a manual "Scan now").

## State: the S3 backend, bootstrapped once by hand
Terraform cannot create the bucket that holds its own state (chicken and egg). So the bucket was created once with
the AWS CLI, outside both stacks, and is never destroyed with them. Both stacks use it with `use_lockfile = true`
(S3's native lock file, no DynamoDB table) and `encrypt = true`. The bucket is versioned, so an older state can be
restored after a mistake. It costs a few cents a year (KBs of state).

The exact commands (account 969788248493, ap-southeast-2):
```bash
B=seatlock-tfstate-969788248493
aws s3api create-bucket --bucket "$B" --region ap-southeast-2 \
  --create-bucket-configuration LocationConstraint=ap-southeast-2
aws s3api put-bucket-versioning --bucket "$B" --versioning-configuration Status=Enabled
aws s3api put-bucket-encryption --bucket "$B" --server-side-encryption-configuration \
  '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"},"BucketKeyEnabled":true}]}'
aws s3api put-public-access-block --bucket "$B" --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
```

How to check the bucket (read-only). On 7 Dec 2026 versioning was `Enabled`, encryption `AES256` and all four
public-access blocks `true`:
```bash
aws s3api get-bucket-versioning --bucket "$B"
aws s3api get-bucket-encryption --bucket "$B"
aws s3api get-public-access-block --bucket "$B"
```

## Destroy and recreate
- **`make aws-plan-destroy`** shows what would go.
- **`make aws-destroy`** removes the prod stack, after you type the account id:
  - the instance and its EBS volume (the database: the system comes back **empty**, Decision 10);
  - the Elastic IP;
  - the posters bucket;
  - the auto-stop resources.
- **How long:** the first prod apply took **12.5 min** (7 Dec, 17:06:14 → 17:18:46 IST by CloudTrail, including a
  state-lock wait over a slow uplink), then Ansible (k3s, Traefik, ArgoCD, Secrets, root app) and the first ArgoCD
  sync, then the Let's Encrypt switch below. Plan for about an hour from nothing to a trusted certificate.
- **Reviewed, not applied (14 Dec):** `make aws-plan-destroy` = 0 to add, 0 to change, **32 to destroy**: the VPC
  (subnet, IGW, route table and association, default SG, S3 gateway endpoint), the node (instance with its EBS volume,
  instance state, EIP and association, SG and its 5 rules, key pair, instance profile, role and policy), the
  auto-stop (schedule, its role and policy, the idle alarm) and the posters bucket (`force_destroy`) with its 6
  configurations. The shared stack and the state bucket stay.
- **A new `make aws-up`** gets a **new Elastic IP**, so a new `<ip>.sslip.io` host:
  - commit the new `publicUrl` (and the S3 ranges) to `seatlock-gitops/charts/seatlock/values-aws.yaml`
    (`make aws-status` shows the drift);
  - the S3 CORS origin follows from Terraform by itself;
  - k3s and the Let's Encrypt certificate are new.
  - This is also why HSTS has a short `max-age` (1 day).
- **`make aws-destroy-all`** also destroys the shared stack. ECR repositories that still hold images refuse to go
  (`force_delete = false`).

## The CI user (`jenkins-ci`)
- Its only policy is `seatlock-ci-ecr-push` (shared stack): `ecr:GetAuthorizationToken`, and on the six
  `seatlock/*` repositories only the push and read actions (`InitiateLayerUpload`, `UploadLayerPart`,
  `CompleteLayerUpload`, `PutImage`, `BatchCheckLayerAvailability`, `BatchGetImage`, `GetDownloadUrlForLayer`,
  `DescribeImages`). No AWS credentials for Terraform in CI: plan and apply stay manual.
- **Blob mounting** (on in the shared stack): a layer that exists in another `seatlock/*` repository is mounted, not
  uploaded again, so the four Spring images reuse gateway's JRE and OS layers. Mounting needs
  `ecr:GetDownloadUrlForLayer` on the **source** repository; CloudTrail records it as a `MountLayer` event, which is
  not an IAM action of its own.
- **AmazonEC2ContainerRegistryPowerUser was detached on 14 Dec 2026** (P16 F-I1) with
  `aws iam detach-user-policy --user-name jenkins-ci --policy-arn arn:aws:iam::aws:policy/AmazonEC2ContainerRegistryPowerUser`.
  The attachment predated Terraform (made by hand before P16), so it was removed by hand, not through a stack. Evidence
  first: a month of CloudTrail showed CI calling only actions the Terraform policy grants. Rollback: attach it again.

