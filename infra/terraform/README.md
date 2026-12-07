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
| `stacks/prod/running.auto.tfvars` | `running` | `make aws-start` / `aws-stop`; synced with the real instance state before every plan |
| `stacks/prod/public_web.auto.tfvars` | `public_web` | `make aws-demo-open` / `aws-demo-close` |

The defaults are in `stacks/*/variables.tf`:
- the pinned Ubuntu 24.04 AMI;
- the instance type and disk size;
- the auto-stop: 01:30 Asia/Kolkata and idle CPU < 3 % for 60 min (`auto_stop_enabled = false` turns both off).

The SSH key is `~/.ssh/seatlock-aws_ed25519` (generated locally with
`ssh-keygen -t ed25519 -f ~/.ssh/seatlock-aws_ed25519 -C seatlock-aws`). Only its public half goes to AWS (key pair
`seatlock-aws`).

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
- **A new `make aws-up`** gets a **new Elastic IP**, so a new `<ip>.sslip.io` host:
  - commit the new `publicUrl` (and the S3 ranges) to `seatlock-gitops/charts/seatlock/values-aws.yaml`
    (`make aws-status` shows the drift);
  - the S3 CORS origin follows from Terraform by itself;
  - k3s and the Let's Encrypt certificate are new.
  - This is also why HSTS has a short `max-age` (1 day).
- **`make aws-destroy-all`** also destroys the shared stack. ECR repositories that still hold images refuse to go
  (`force_delete = false`).
