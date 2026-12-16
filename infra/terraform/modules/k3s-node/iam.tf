# The instance profile: what the node (and, through IMDS, catalog-service) may do in AWS. No access keys anywhere on
# the instance: the SDKs and the kubelet's ECR credential provider fetch short-lived role credentials from IMDSv2.

data "aws_caller_identity" "current" {}

locals {
  account = data.aws_caller_identity.current.account_id
}

data "aws_iam_policy_document" "assume_ec2" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "node" {
  name               = "${var.name}-k3s-node"
  description        = "SeatLock k3s node: pull seatlock/* from ECR, posters in S3, read /seatlock/* SSM parameters"
  assume_role_policy = data.aws_iam_policy_document.assume_ec2.json
}

resource "aws_iam_instance_profile" "node" {
  name = "${var.name}-k3s-node"
  role = aws_iam_role.node.name
}

data "aws_iam_policy_document" "node" {
  # ECR pull (kubelet image credential provider). GetAuthorizationToken has no resource-level permissions.
  statement {
    sid       = "EcrToken"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid       = "EcrPullSeatlock"
    actions   = ["ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability"]
    resources = ["arn:aws:ecr:${var.region}:${local.account}:repository/seatlock/*"]
  }

  # Posters (catalog-service). ListBucket: without it a HEAD of a missing key is 403, not 404, and the "nothing
  # uploaded yet" answer would become a 500.
  statement {
    sid       = "PostersList"
    actions   = ["s3:ListBucket"]
    resources = [var.posters_bucket_arn]
  }
  statement {
    sid     = "PostersObjects"
    actions = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
    # uploads/: presigned browser PUTs (signed with these credentials) and the confirm's HEAD + delete;
    # movies/: the confirmed copy, presigned GETs, deletes
    resources = ["${var.posters_bucket_arn}/uploads/*", "${var.posters_bucket_arn}/movies/*"]
  }

  # External Secrets Operator (P17) reads the app's secrets from SSM Parameter Store: read only, prod's path only.
  # k3s has no IAM roles per pod (that needs a public OIDC issuer, as on EKS), so every pod that may reach IMDS gets
  # this role, catalog-service included. Two things keep the secrets to ESO:
  #   - inside the cluster, NetworkPolicy: catalog may connect to S3's addresses only, not to SSM;
  #   - outside, aws:SourceIp: the credentials read parameters only from this node's Elastic IP, so a stolen copy
  #     is useless for that anywhere else.
  statement {
    sid     = "SsmReadSeatlock"
    actions = ["ssm:GetParameter", "ssm:GetParameters", "ssm:GetParametersByPath"]
    resources = [
      "arn:aws:ssm:${var.region}:${local.account}:parameter/seatlock/prod",
      "arn:aws:ssm:${var.region}:${local.account}:parameter/seatlock/prod/*",
    ]
    condition {
      test     = "IpAddress"
      variable = "aws:SourceIp"
      values   = ["${aws_eip.this.public_ip}/32"]
    }
  }
  statement {
    sid       = "SsmDecrypt"
    actions   = ["kms:Decrypt"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["ssm.${var.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "node" {
  name   = "seatlock-node"
  role   = aws_iam_role.node.id
  policy = data.aws_iam_policy_document.node.json
}
