# The single k3s node: one EC2 instance with an Elastic IP, a security group that only lets the operator's IP in
# (plus port 80 for Let's Encrypt), an instance profile instead of access keys, and its running/stopped state as code.

locals {
  # The host name every browser-facing setting derives from (publicUrl in values-aws.yaml, S3 CORS, the certificate):
  # sslip.io resolves a-b-c-d.sslip.io to a.b.c.d, so the Elastic IP alone gives a stable name with no DNS to run
  host = "${replace(aws_eip.this.public_ip, ".", "-")}.sslip.io"
}

# ---------------------------------------------------------------------------------------------------- firewall
# Rule descriptions: AWS allows only a-zA-Z0-9, spaces and ._-:/()#,@[]+=&;{}!$* (no apostrophes, no ~)
resource "aws_security_group" "node" {
  name        = "${var.name}-node"
  description = "k3s node: SSH and the k3s API from the operator only; HTTP for ACME + redirect; HTTPS operator or demo"
  vpc_id      = var.vpc_id
  tags        = { Name = "${var.name}-node" }
}

resource "aws_vpc_security_group_ingress_rule" "ssh" {
  security_group_id = aws_security_group.node.id
  description       = "SSH (Ansible) from the operator IP"
  cidr_ipv4         = var.operator_cidr
  ip_protocol       = "tcp"
  from_port         = 22
  to_port           = 22
}

resource "aws_vpc_security_group_ingress_rule" "k3s_api" {
  security_group_id = aws_security_group.node.id
  description       = "k3s API (kubectl) from the operator IP"
  cidr_ipv4         = var.operator_cidr
  ip_protocol       = "tcp"
  from_port         = 6443
  to_port           = 6443
}

resource "aws_vpc_security_group_ingress_rule" "http" {
  security_group_id = aws_security_group.node.id
  # Let's Encrypt's HTTP-01 validators connect from many places on the internet: 80 must be open to everyone, or
  # the certificate can neither be issued nor renewed. Traefik serves only the challenge and a redirect to https here.
  description = "HTTP: ACME HTTP-01 challenge and the redirect to HTTPS only"
  cidr_ipv4   = "0.0.0.0/0"
  ip_protocol = "tcp"
  from_port   = 80
  to_port     = 80
}

resource "aws_vpc_security_group_ingress_rule" "https" {
  security_group_id = aws_security_group.node.id
  description       = var.public_web ? "HTTPS: open to everyone (demo mode)" : "HTTPS: the operator IP only"
  cidr_ipv4         = var.public_web ? "0.0.0.0/0" : var.operator_cidr
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_egress_rule" "all" {
  security_group_id = aws_security_group.node.id
  description       = "Outbound: package mirrors, GitHub (ArgoCD), ECR, S3, Lets Encrypt"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

# ---------------------------------------------------------------------------------------------------- instance
# The public half of a key generated on the operator's machine (never in git, never in AWS as a private key)
resource "aws_key_pair" "node" {
  key_name   = "${var.name}-aws"
  public_key = var.ssh_public_key
}

resource "aws_instance" "node" {
  ami                    = var.ami_id
  instance_type          = var.instance_type
  subnet_id              = var.subnet_id
  vpc_security_group_ids = [aws_security_group.node.id]
  iam_instance_profile   = aws_iam_instance_profile.node.name
  key_name               = aws_key_pair.node.key_name
  # Basic 5-minute metrics are free; detailed monitoring is not
  monitoring = false

  metadata_options {
    http_endpoint = "enabled"
    # IMDSv2 only: a session token (PUT) first, which blocks the classic SSRF read of credentials
    http_tokens = "required"
    # 2, not 1: catalog-service runs in a pod, one network hop behind the node, and needs the instance profile's
    # credentials for S3. Which pods may reach IMDS at all is limited by NetworkPolicy (only catalog in seatlock-prod).
    http_put_response_hop_limit = 2
    instance_metadata_tags      = "disabled"
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = var.root_volume_gb
    # Encrypted with the AWS-managed EBS key (free); deleted with the instance (aws-destroy)
    encrypted             = true
    delete_on_termination = true
    tags                  = { Name = "${var.name}-root" }
  }

  tags = { Name = "${var.name}-k3s" }
}

# A stable public address: the host name, the certificate, publicUrl and the S3 CORS origin survive stop/start.
# Costs $0.005/h always (in use or idle), which is the price of not changing all of the above on every start.
resource "aws_eip" "this" {
  domain = "vpc"
  tags   = { Name = "${var.name}-k3s" }
}

resource "aws_eip_association" "this" {
  instance_id   = aws_instance.node.id
  allocation_id = aws_eip.this.id
}

# Running or stopped, as code: `make aws-stop` / `aws-start` change only this (scripts/aws.sh checks the plan)
resource "aws_ec2_instance_state" "node" {
  instance_id = aws_instance.node.id
  state       = var.running ? "running" : "stopped"
}
