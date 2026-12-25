# Receipts that customers open on their phones. The API puts each one into a queue, a function makes a page of it, and
# CloudFront serves the pages from a host of their own: they show what merchants typed, and nobody is signed in there.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

data "aws_caller_identity" "current" {}

module "queue" {
  source = "../queue"

  name = "${var.name}-receipts"
  # Six times the timeout of the function, as Lambda recommends.
  visibility_timeout_seconds = 180
}

# The pages

resource "aws_s3_bucket" "this" {
  bucket        = "${var.name}-${data.aws_caller_identity.current.account_id}-receipts"
  force_destroy = !var.is_protected
}

resource "aws_s3_bucket_public_access_block" "this" {
  bucket                  = aws_s3_bucket.this.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "this" {
  bucket = aws_s3_bucket.this.id

  rule {
    id     = "delete-old-receipts"
    status = "Enabled"

    # Not the page for those that are not there yet.
    filter {
      prefix = "receipts/"
    }

    expiration {
      days = var.receipt_days
    }
  }
}

# The function

data "aws_iam_policy_document" "trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "this" {
  name                 = "${var.name}-receipts"
  assume_role_policy   = data.aws_iam_policy_document.trust.json
  permissions_boundary = var.permissions_boundary
}

data "aws_iam_policy_document" "function" {
  statement {
    sid       = "TakeMessages"
    actions   = ["sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:ReceiveMessage"]
    resources = [module.queue.arn]
  }

  statement {
    sid       = "PutPages"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.this.arn}/receipts/*"]
  }

  statement {
    sid       = "WriteItsLog"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["${aws_cloudwatch_log_group.this.arn}:*"]
  }
}

resource "aws_iam_role_policy" "this" {
  name   = "receipts"
  role   = aws_iam_role.this.id
  policy = data.aws_iam_policy_document.function.json
}

resource "aws_cloudwatch_log_group" "this" {
  name              = "/aws/lambda/${var.name}-receipts"
  retention_in_days = 30
}

resource "aws_lambda_function" "this" {
  function_name = "${var.name}-receipts"
  description   = "Makes a page of every receipt"
  role          = aws_iam_role.this.arn

  runtime       = "java21"
  handler       = "platform.pos.functions.receipts.ReceiptsHandler"
  architectures = [var.architecture]
  s3_bucket     = var.code.bucket
  s3_key        = "${var.code.prefix}/receipts.zip"

  memory_size = 512
  timeout     = 30

  # Lambda starts the function once at every release and keeps a picture of it. A new copy then goes on from the
  # picture, which takes a fraction of the seconds that a JVM needs to start.
  publish = true

  snap_start {
    apply_on = "PublishedVersions"
  }

  environment {
    variables = merge(
      { RECEIPTS_BUCKET = aws_s3_bucket.this.bucket },
      var.https ? {} : { S3_PATH_STYLE = "true" },
    )
  }

  logging_config {
    log_format = "JSON"
    log_group  = aws_cloudwatch_log_group.this.name
  }

  depends_on = [aws_iam_role_policy.this]
}

resource "aws_lambda_alias" "live" {
  name             = "live"
  function_name    = aws_lambda_function.this.function_name
  function_version = aws_lambda_function.this.version
}

resource "aws_lambda_event_source_mapping" "this" {
  event_source_arn = module.queue.arn
  function_name    = aws_lambda_alias.live.arn
  batch_size       = 10
  # One bad message comes back alone, and the nine others are done.
  function_response_types = ["ReportBatchItemFailures"]

  # A till that was offline for days hands over thousands of sales at once. Their receipts can wait a minute.
  scaling_config {
    maximum_concurrency = 5
  }
}
