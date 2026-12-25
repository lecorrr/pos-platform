# What an AWS account needs once, before the platform can live in it. Production, staging and the emulator are an
# account each, so a mistake in one cannot touch another. An administrator applies this by hand, and rarely.

data "aws_caller_identity" "current" {}

locals {
  account = data.aws_caller_identity.current.account_id
}

# Everything the pipeline has built and tested: the functions, the page of the back office, and the files for the
# monitoring host. Images are in the registry below.
resource "aws_s3_bucket" "releases" {
  bucket = "pos-${local.account}-releases"
}

resource "aws_s3_bucket_public_access_block" "releases" {
  bucket                  = aws_s3_bucket.releases.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# A release that is out is never changed. This keeps the old one if somebody tries.
resource "aws_s3_bucket_versioning" "releases" {
  bucket = aws_s3_bucket.releases.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "releases" {
  bucket = aws_s3_bucket.releases.id

  rule {
    id     = "forget-old-releases"
    status = "Enabled"

    filter {
      prefix = "releases/"
    }

    expiration {
      days = 180
    }

    noncurrent_version_expiration {
      noncurrent_days = 7
    }
  }

  depends_on = [aws_s3_bucket_versioning.releases]
}

resource "aws_ecr_repository" "api" {
  name = "pos-api"
  # What was tested under a tag is what runs under it.
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.is_emulator

  # A new vulnerability in an old image shows up here without a new build.
  image_scanning_configuration {
    scan_on_push = true
  }
}

resource "aws_ecr_lifecycle_policy" "api" {
  repository = aws_ecr_repository.api.name

  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the last 30 releases to go back to"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 30 }
      action       = { type = "expire" }
    }]
  })
}

# Its name servers go to the registrar of the domain by hand, once, or to the account above it, see below.
resource "aws_route53_zone" "this" {
  name = var.zone
}

# Staging has a part of the domain in an account of its own. Here is where the world learns about that.
resource "aws_route53_record" "delegated" {
  for_each = var.delegated_zones

  zone_id = aws_route53_zone.this.zone_id
  name    = each.key
  type    = "NS"
  ttl     = 3600
  records = each.value
}

# The bill, before it is a surprise.
resource "aws_budgets_budget" "monthly" {
  count = var.is_emulator ? 0 : 1

  name         = "pos-monthly"
  budget_type  = "COST"
  limit_amount = var.monthly_budget_dollars
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  dynamic "notification" {
    for_each = { ACTUAL = 80, FORECASTED = 100 }

    content {
      notification_type          = notification.key
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      comparison_operator        = "GREATER_THAN"
      subscriber_email_addresses = [var.budget_email]
    }
  }
}
