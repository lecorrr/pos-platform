# Nobody works with staging at night, and a database that is stopped costs only its storage.

locals {
  # Starting takes some minutes, so the database is half an hour ahead of the instances.
  schedule = var.working_hours == null ? {} : {
    start = { action = "startDBInstance", cron = "cron(30 ${var.working_hours.start - 1} ? * MON-FRI *)" }
    stop  = { action = "stopDBInstance", cron = "cron(10 ${var.working_hours.stop} ? * MON-FRI *)" }
  }
}

data "aws_iam_policy_document" "scheduler_trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "scheduler" {
  count = var.working_hours == null ? 0 : 1

  name                 = "${var.name}-database-schedule"
  assume_role_policy   = data.aws_iam_policy_document.scheduler_trust.json
  permissions_boundary = var.permissions_boundary
}

data "aws_iam_policy_document" "scheduler" {
  statement {
    actions   = ["rds:StartDBInstance", "rds:StopDBInstance"]
    resources = [aws_db_instance.this.arn]
  }
}

resource "aws_iam_role_policy" "scheduler" {
  count = var.working_hours == null ? 0 : 1

  name   = "start-and-stop"
  role   = aws_iam_role.scheduler[0].id
  policy = data.aws_iam_policy_document.scheduler.json
}

resource "aws_scheduler_schedule" "this" {
  for_each = local.schedule

  name                         = "${var.name}-database-${each.key}"
  schedule_expression          = each.value.cron
  schedule_expression_timezone = var.working_hours.time_zone

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = "arn:aws:scheduler:::aws-sdk:rds:${each.value.action}"
    role_arn = aws_iam_role.scheduler[0].arn
    input    = jsonencode({ DbInstanceIdentifier = aws_db_instance.this.identifier })
  }
}
