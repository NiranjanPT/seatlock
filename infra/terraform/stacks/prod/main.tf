# SeatLock prod: k3s on one EC2 instance (Ansible installs k3s, ArgoCD deploys the app from seatlock-gitops).
# Costs money only while it runs, except the EBS volume and the Elastic IP (README "Deploy to AWS": cost table).

data "aws_caller_identity" "current" {}

locals {
  name = "seatlock"
}

module "network" {
  source            = "../../modules/network"
  name              = local.name
  region            = var.region
  availability_zone = var.availability_zone
}

module "node" {
  source    = "../../modules/k3s-node"
  name      = local.name
  region    = var.region
  vpc_id    = module.network.vpc_id
  subnet_id = module.network.public_subnet_id
  # Strict: my_ip/32. On a mobile hotspot whose carrier rotates the address every few minutes: the carrier's block
  # (operator_cidr, set by `make aws-hotspot`, cleared by `make aws-myip`)
  operator_cidr      = var.operator_cidr != "" ? var.operator_cidr : "${var.my_ip}/32"
  public_web         = var.public_web
  ssh_public_key     = file(pathexpand(var.ssh_public_key_path))
  ami_id             = var.ami_id
  instance_type      = var.instance_type
  root_volume_gb     = var.root_volume_gb
  running            = var.running
  posters_bucket_arn = aws_s3_bucket.posters.arn
}

module "auto_stop" {
  source             = "../../modules/auto-stop"
  enabled            = var.auto_stop_enabled
  paused             = var.nightly_stop_paused
  name               = local.name
  region             = var.region
  account_id         = data.aws_caller_identity.current.account_id
  instance_id        = module.node.instance_id
  instance_arn       = module.node.instance_arn
  idle_cpu_threshold = var.idle_cpu_threshold
}
