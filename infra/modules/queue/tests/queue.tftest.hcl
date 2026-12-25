# What the API counts on when it sends. AWS's answers are made up, so no account is needed.

mock_provider "aws" {}

variables {
  name                       = "pos-test-receipts"
  visibility_timeout_seconds = 60
}

run "the_longest_receipt" {
  command = plan

  assert {
    condition     = aws_sqs_queue.this.max_message_size == 1048576 && aws_sqs_queue.failed.max_message_size == 1048576
    error_message = "500 lines with long names in Chinese are 342 KB, and the provider sets a limit of 256 KiB by itself."
  }
}
