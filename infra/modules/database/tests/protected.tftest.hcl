# What the database is like where the data matters. AWS's answers are made up, so no account is needed.

mock_provider "aws" {
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{}" }
  }

  mock_ephemeral "aws_secretsmanager_secret_version" {
    defaults = { secret_string = "{\"POS_OWNER_PASSWORD\": \"made-up\"}" }
  }
}

variables {
  name                 = "pos-test"
  vpc_id               = "vpc-1"
  subnet_ids           = ["subnet-1", "subnet-2"]
  clients              = { api = "sg-1" }
  instance_class       = "db.t4g.medium"
  multi_az             = true
  is_protected         = true
  password_version     = 1
  permissions_boundary = "arn:aws:iam::333333333333:policy/pos-boundary"
}

run "where_the_data_matters" {
  command = plan

  assert {
    condition     = aws_db_instance.this.deletion_protection && !aws_db_instance.this.skip_final_snapshot
    error_message = "Nobody deletes it by accident, and if somebody does it on purpose, a copy stays."
  }

  assert {
    condition     = aws_db_instance.this.backup_retention_period == 14
    error_message = "Any second of the last 14 days can be restored. The tills keep their journals much longer."
  }

  assert {
    condition     = aws_db_instance.this.storage_encrypted && !aws_db_instance.this.publicly_accessible
    error_message = "The storage is encrypted, and the internet has no way to it."
  }

  assert {
    condition     = contains(aws_db_parameter_group.this.parameter[*].name, "rds.force_ssl")
    error_message = "A connection without TLS is refused."
  }
}

run "where_it_does_not" {
  command = plan

  variables {
    is_protected  = false
    multi_az      = false
    working_hours = { start = 8, stop = 20, time_zone = "Europe/Kyiv" }
  }

  assert {
    condition     = !aws_db_instance.this.deletion_protection && aws_db_instance.this.storage_encrypted
    error_message = "A trial can be thrown away. It is encrypted all the same."
  }

  assert {
    condition     = length(aws_scheduler_schedule.this) == 2
    error_message = "It is stopped in the evening and started in the morning."
  }
}
