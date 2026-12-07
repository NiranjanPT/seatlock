# Movie posters. Private: the browser uploads and downloads only through URLs presigned by catalog-service (with the
# instance profile's credentials), so the bucket never needs a public policy.

resource "aws_s3_bucket" "posters" {
  bucket = "seatlock-posters-${data.aws_caller_identity.current.account_id}"
  # Posters belong to the data of this environment (the database on the EBS volume): destroyed with it
  force_destroy = true
}

resource "aws_s3_bucket_ownership_controls" "posters" {
  bucket = aws_s3_bucket.posters.id
  rule {
    # ACLs off: only the bucket policy and IAM decide
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "posters" {
  bucket                  = aws_s3_bucket.posters.id
  block_public_acls       = true
  ignore_public_acls      = true
  block_public_policy     = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "posters" {
  bucket = aws_s3_bucket.posters.id
  rule {
    # SSE-S3: free (SSE-KMS with a customer key would cost $1/month + requests)
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# Only HTTPS: a request over plain HTTP is refused, whoever signed it
data "aws_iam_policy_document" "posters_tls_only" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    resources = [aws_s3_bucket.posters.arn, "${aws_s3_bucket.posters.arn}/*"]
    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "posters" {
  bucket = aws_s3_bucket.posters.id
  policy = data.aws_iam_policy_document.posters_tls_only.json
  # The public access block must exist first, or S3 may judge the policy before it
  depends_on = [aws_s3_bucket_public_access_block.posters]
}

# The admin's browser PUTs the poster straight to S3 from the site's origin (one value: the Elastic IP's sslip.io
# host, the same publicUrl as values-aws.yaml). Only PUT and the one signed header; ETag readable for the client.
resource "aws_s3_bucket_cors_configuration" "posters" {
  bucket = aws_s3_bucket.posters.id
  cors_rule {
    allowed_origins = ["https://${module.node.host}"]
    allowed_methods = ["PUT"]
    allowed_headers = ["Content-Type"]
    expose_headers  = ["ETag"]
    max_age_seconds = 3000
  }
}

# Unconfirmed uploads (catalog-service presigns to uploads/<movie>/..., confirm copies to movies/<movie>/...):
# anything still under uploads/ after a day was never confirmed and nothing references it.
resource "aws_s3_bucket_lifecycle_configuration" "posters" {
  bucket = aws_s3_bucket.posters.id

  rule {
    id     = "expire-unconfirmed-uploads"
    status = "Enabled"
    filter {
      prefix = "uploads/"
    }
    expiration {
      days = 1
    }
  }

  rule {
    id     = "abort-incomplete-multipart"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}
