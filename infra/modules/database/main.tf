# PostgreSQL on RDS and the two passwords for it: the owner's, which only the operator's function reads, and the
# application's, whose role cannot change the schema and sees one merchant at a time.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

# Made anew at every run and never kept in the state. They are written only when password_version changes.
ephemeral "aws_secretsmanager_random_password" "owner" {
  password_length     = 40
  exclude_punctuation = true
}

ephemeral "aws_secretsmanager_random_password" "app" {
  password_length     = 40
  exclude_punctuation = true
}

resource "aws_secretsmanager_secret" "owner" {
  name                    = "${var.name}/database-owner"
  description             = "The owner of the tables. Only the operator's function reads it"
  recovery_window_in_days = var.is_protected ? 7 : 0
}

resource "aws_secretsmanager_secret_version" "owner" {
  secret_id                = aws_secretsmanager_secret.owner.id
  secret_string_wo         = jsonencode({ POS_OWNER_PASSWORD = ephemeral.aws_secretsmanager_random_password.owner.random_password })
  secret_string_wo_version = var.password_version
}

resource "aws_secretsmanager_secret" "app" {
  name                    = "${var.name}/database-app"
  description             = "The role of the API. The operator's function sets it in the database"
  recovery_window_in_days = var.is_protected ? 7 : 0
}

resource "aws_secretsmanager_secret_version" "app" {
  secret_id                = aws_secretsmanager_secret.app.id
  secret_string_wo         = jsonencode({ POS_DB_PASSWORD = ephemeral.aws_secretsmanager_random_password.app.random_password })
  secret_string_wo_version = var.password_version
}

# The database gets what the secret holds, and not the random value above. If a run stops between the two, the next
# one has another random value, and the secret would no longer open the database.
ephemeral "aws_secretsmanager_secret_version" "owner" {
  secret_id = aws_secretsmanager_secret_version.owner.secret_id
}

resource "aws_db_subnet_group" "this" {
  name       = var.name
  subnet_ids = var.subnet_ids
}

resource "aws_security_group" "this" {
  name        = "${var.name}-database"
  description = "PostgreSQL, from the API and the operator only"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "clients" {
  for_each = var.clients

  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "PostgreSQL from ${each.key}"
}

resource "aws_db_parameter_group" "this" {
  name   = "${var.name}-postgres18"
  family = "postgres18"

  # Connections without TLS are refused.
  parameter {
    name  = "rds.force_ssl"
    value = "1"
  }

  # Statements that take longer than half a second go to the log, without their values: one could be a phone number.
  parameter {
    name  = "log_min_duration_statement"
    value = "500"
  }

  parameter {
    name  = "log_parameter_max_length"
    value = "0"
  }

  # What it costs to read a page from somewhere else on the disk, compared with the next one. The default of 4 is meant
  # for disks that turn. With it a monthly report reads whole tables and takes ten times as long, see
  # docs/performance.md.
  parameter {
    name  = "random_page_cost"
    value = "1.1"
  }

  # A transaction that was forgotten holds its locks for a minute at most.
  parameter {
    name  = "idle_in_transaction_session_timeout"
    value = "60000"
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_db_instance" "this" {
  identifier     = var.name
  engine         = "postgres"
  engine_version = "18"
  instance_class = var.instance_class
  multi_az       = var.multi_az

  db_name             = "pos"
  username            = "pos_owner"
  password_wo         = jsondecode(ephemeral.aws_secretsmanager_secret_version.owner.secret_string)["POS_OWNER_PASSWORD"]
  password_wo_version = var.password_version

  storage_type          = "gp3"
  allocated_storage     = 20
  max_allocated_storage = 200
  storage_encrypted     = true

  db_subnet_group_name   = aws_db_subnet_group.this.name
  vpc_security_group_ids = [aws_security_group.this.id]
  parameter_group_name   = aws_db_parameter_group.this.name
  publicly_accessible    = false

  # Any second of the last two weeks can be restored. Tills keep their journals for 90 days, so what the restored
  # database lacks comes back from them.
  backup_retention_period = var.is_protected ? 14 : 1
  # At night in the United States.
  backup_window              = "07:00-08:00"
  maintenance_window         = "sun:08:30-sun:09:30"
  auto_minor_version_upgrade = true
  copy_tags_to_snapshot      = true

  deletion_protection       = var.is_protected
  skip_final_snapshot       = !var.is_protected
  final_snapshot_identifier = var.is_protected ? "${var.name}-final" : null

  enabled_cloudwatch_logs_exports = ["postgresql"]
  # Which statements the database waits for. CloudWatch shows it as "Database Insights". Seven days of it are free.
  performance_insights_enabled          = true
  performance_insights_retention_period = 7
}
