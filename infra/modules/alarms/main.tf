# What wakes somebody up. Each alarm stands for something a shop notices or soon will, and its description names the
# section of docs/runbook.md that says what to do. The alarm for failing requests is in the module api, because it also
# stops a rollout.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

resource "aws_route53_health_check" "outside" {
  count = var.https ? 1 : 0

  type              = "HTTPS"
  fqdn              = var.host
  port              = 443
  resource_path     = "/api/health"
  request_interval  = 30
  failure_threshold = 3

  tags = { Name = "${var.name}-outside" }
}

resource "aws_cloudwatch_metric_alarm" "outside" {
  count = var.https ? 1 : 0

  alarm_name          = "${var.name}-unreachable"
  alarm_description   = "Nobody reaches the API from outside. Runbook: The API cannot be reached"
  namespace           = "AWS/Route53"
  metric_name         = "HealthCheckStatus"
  dimensions          = { HealthCheckId = aws_route53_health_check.outside[0].id }
  statistic           = "Minimum"
  period              = 60
  evaluation_periods  = 2
  threshold           = 1
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = var.is_always_on ? "breaching" : "notBreaching"
  alarm_actions       = var.topic_arns
  ok_actions          = var.topic_arns
}

resource "aws_cloudwatch_metric_alarm" "slow" {
  alarm_name          = "${var.name}-slow"
  alarm_description   = "One request in a hundred takes longer than two seconds. Runbook: The API is slow"
  namespace           = "AWS/ApplicationELB"
  metric_name         = "TargetResponseTime"
  dimensions          = { LoadBalancer = var.load_balancer }
  extended_statistic  = "p99"
  period              = 300
  evaluation_periods  = 3
  threshold           = 2
  comparison_operator = "GreaterThanThreshold"
  # With few requests one slow one is a percent.
  evaluate_low_sample_count_percentiles = "ignore"
  treat_missing_data                    = "notBreaching"
  alarm_actions                         = var.topic_arns
  ok_actions                            = var.topic_arns
}

resource "aws_cloudwatch_metric_alarm" "database_cpu" {
  alarm_name          = "${var.name}-database-busy"
  alarm_description   = "The database has been working at its limit for a quarter of an hour. Runbook: The database is busy"
  namespace           = "AWS/RDS"
  metric_name         = "CPUUtilization"
  dimensions          = { DBInstanceIdentifier = var.database }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 80
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.topic_arns
  ok_actions          = var.topic_arns
}

# The storage grows by itself up to its limit, so this one means that the limit is near.
resource "aws_cloudwatch_metric_alarm" "database_storage" {
  alarm_name          = "${var.name}-database-full"
  alarm_description   = "Less than 3 GB are left for the database. Runbook: The database is full"
  namespace           = "AWS/RDS"
  metric_name         = "FreeStorageSpace"
  dimensions          = { DBInstanceIdentifier = var.database }
  statistic           = "Minimum"
  period              = 300
  evaluation_periods  = 2
  threshold           = 3 * 1024 * 1024 * 1024
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.topic_arns
  ok_actions          = var.topic_arns
}

# A message that failed five times. Every single one is a receipt or a settlement file that somebody misses.
resource "aws_cloudwatch_metric_alarm" "failed_messages" {
  for_each = var.queues

  alarm_name          = "${var.name}-failed-${each.key}"
  alarm_description   = "Messages about ${each.key} were given up. Runbook: Messages were given up"
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = each.value.failed_name }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.topic_arns
  ok_actions          = var.topic_arns
}

resource "aws_cloudwatch_metric_alarm" "waiting_messages" {
  for_each = var.queues

  alarm_name          = "${var.name}-waiting-${each.key}"
  alarm_description   = "Messages about ${each.key} have been waiting for 15 minutes. Runbook: Messages are waiting"
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateAgeOfOldestMessage"
  dimensions          = { QueueName = each.value.name }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 2
  threshold           = 900
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.topic_arns
  ok_actions          = var.topic_arns
}
