variable "region" {
  type    = string
  default = "ap-southeast-2"
}

variable "availability_zone" {
  type    = string
  default = "ap-southeast-2a"
}

variable "my_ip" {
  description = "The operator's public IPv4 (no /32). Written to my_ip.auto.tfvars by `make aws-myip`, never committed."
  type        = string
  validation {
    condition     = can(cidrhost("${var.my_ip}/32", 0))
    error_message = "my_ip must be a plain IPv4 address, e.g. 203.0.113.7."
  }
}

variable "operator_cidr" {
  description = <<-EOT
    Instead of my_ip/32: a range for SSH, the k3s API and HTTPS, for a mobile hotspot whose carrier rotates the public
    IPv4 every few minutes (Reliance Jio: 152.56.0.0/14, RDAP). Written by `make aws-hotspot`, cleared by
    `make aws-myip`. Empty = strict my_ip/32. Never wider than a /14.
  EOT
  type        = string
  default     = ""
  validation {
    condition     = var.operator_cidr == "" || (can(cidrhost(var.operator_cidr, 0)) && tonumber(split("/", var.operator_cidr)[1]) >= 14)
    error_message = "operator_cidr must be empty or an IPv4 CIDR of /14 or narrower (never 0.0.0.0/0)."
  }
}

variable "public_web" {
  description = "HTTPS open to everyone (demo). `make aws-demo-open` / `aws-demo-close`."
  type        = bool
  default     = false
}

variable "running" {
  description = "Instance state. Written to running.auto.tfvars by `make aws-start` / `aws-stop` (and synced with reality first)."
  type        = bool
  default     = true
}

variable "auto_stop_enabled" {
  description = "Nightly stop at 01:30 IST + the idle-CPU stop alarm"
  type        = bool
  default     = true
}

variable "nightly_stop_paused" {
  description = "Skip the nightly stop until resumed (nightly_stop.auto.tfvars, written by make aws-autostop-pause/-resume)"
  type        = bool
  default     = false
}

variable "idle_cpu_threshold" {
  # Measured (P16 F-A1): the node idles at 17.4-18.0 % average CPU (k3s, Kafka ~190m, Postgres, ArgoCD, 5 JVMs);
  # light use runs at 21-25 %. 3 % could never fire. 20 % = idle for an hour. Trade-off: a quiet hour with the site
  # open can stop it too (aws-start again); the 01:30 IST nightly stop stays the main net. Future work: a
  # NetworkIn-based "no traffic" alarm, which does not depend on the idle CPU of the stack.
  description = "Idle alarm: average CPU % below this for 60 min stops the instance"
  type        = number
  default     = 20
}

variable "ssh_public_key_path" {
  type    = string
  default = "~/.ssh/seatlock-aws_ed25519.pub"
}

variable "ami_id" {
  # Ubuntu 24.04 LTS (noble) amd64, gp3, Canonical, 2026-12-05: from
  # /aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id (checked 7 Dec 2026).
  # Pinned: changing it replaces the instance (and its data), so only on purpose.
  description = "Pinned Ubuntu 24.04 LTS AMI"
  type        = string
  default     = "ami-02929a2256f3ab695"
}

variable "instance_type" {
  # The Free plan launches only free-tier-eligible types; m7i-flex.large is the only one with 8 GiB (2 vCPU, not
  # burstable: no CPU-credit surcharge). k3s + ArgoCD + 6 apps + PostgreSQL/Redis/Kafka/Mailpit need ~5-5.5 GiB.
  type    = string
  default = "m7i-flex.large"
}

variable "root_volume_gb" {
  # OS ~3 GB, container images ~5 GB (+ old ones until image GC), PVs ~3.5 GB (PostgreSQL 1, Kafka 2, Traefik's ACME)
  type    = number
  default = 30
}
