# A queue, and a second one for the messages that failed five times. An alarm watches the second one, and the runbook
# says how to put its messages back.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  # As much as SQS takes. By itself the provider sets a quarter of that, and the longest receipts would never get in.
  max_message_size = 1024 * 1024
}

resource "aws_sqs_queue" "failed" {
  name                      = "${var.name}-failed"
  max_message_size          = local.max_message_size
  message_retention_seconds = 14 * 24 * 60 * 60
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "this" {
  name                       = var.name
  max_message_size           = local.max_message_size
  message_retention_seconds  = 4 * 24 * 60 * 60
  receive_wait_time_seconds  = 20
  visibility_timeout_seconds = var.visibility_timeout_seconds
  sqs_managed_sse_enabled    = true

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.failed.arn
    maxReceiveCount     = 5
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "failed" {
  queue_url = aws_sqs_queue.failed.url

  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.this.arn]
  })
}
