# One small instance with Prometheus, Alertmanager and Grafana, for what CloudWatch cannot see: how many sales arrive,
# which entries end up in quarantine, how long the outbox is. The files are those in monitoring/ of the repository, and
# the local stack runs the same. Nobody reaches it but through Session Manager, see docs/runbook.md.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  files = fileset(var.files, "**")
  # The instance is replaced when one of its files changes, and not at every release.
  version = substr(sha256(join("", [for file in local.files : "${file}${filesha256("${var.files}/${file}")}"])), 0, 16)
  prefix  = "monitoring/${local.version}"

  instance_types = { arm64 = "t4g.small", x86_64 = "t3.small" }
}

data "aws_region" "current" {}

data "aws_ssm_parameter" "image" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-${var.architecture}"
}

resource "aws_s3_object" "files" {
  for_each = local.files

  bucket = var.bucket.name
  key    = "${local.prefix}/${each.key}"
  source = "${var.files}/${each.key}"
}

resource "aws_security_group" "this" {
  name        = "${var.name}-monitoring"
  description = "Prometheus and Grafana. Nothing may connect"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "https" {
  security_group_id = aws_security_group.this.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "The services of AWS, packages and container images"
}

resource "aws_vpc_security_group_egress_rule" "metrics" {
  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = var.api_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 8081
  to_port                      = 8081
  description                  = "Metrics of the API"
}

resource "aws_vpc_security_group_ingress_rule" "metrics" {
  security_group_id            = var.api_security_group_id
  referenced_security_group_id = aws_security_group.this.id
  ip_protocol                  = "tcp"
  from_port                    = 8081
  to_port                      = 8081
  description                  = "Prometheus"
}

data "aws_iam_policy_document" "trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "this" {
  name                 = "${var.name}-monitoring"
  assume_role_policy   = data.aws_iam_policy_document.trust.json
  permissions_boundary = var.permissions_boundary
}

resource "aws_iam_instance_profile" "this" {
  name = "${var.name}-monitoring"
  role = aws_iam_role.this.name
}

resource "aws_iam_role_policy_attachment" "session_manager" {
  role       = aws_iam_role.this.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

data "aws_iam_policy_document" "this" {
  statement {
    sid       = "FindTheInstances"
    actions   = ["ec2:DescribeInstances"]
    resources = ["*"]
  }

  statement {
    sid       = "RaiseAlarms"
    actions   = ["sns:Publish"]
    resources = [var.topic_arn]
  }

  statement {
    sid       = "ReadItsFiles"
    actions   = ["s3:GetObject"]
    resources = ["${var.bucket.arn}/monitoring/*"]
  }

  statement {
    sid       = "ListItsFiles"
    actions   = ["s3:ListBucket"]
    resources = [var.bucket.arn]

    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["monitoring/*"]
    }
  }
}

resource "aws_iam_role_policy" "this" {
  name   = "monitoring"
  role   = aws_iam_role.this.id
  policy = data.aws_iam_policy_document.this.json
}

data "aws_subnet" "this" {
  id = var.subnet_id
}

# The numbers of the last weeks survive a new instance.
resource "aws_ebs_volume" "data" {
  availability_zone = data.aws_subnet.this.availability_zone
  type              = "gp3"
  size              = 20
  encrypted         = true

  tags = { Name = "${var.name}-monitoring" }
}

resource "aws_volume_attachment" "data" {
  device_name = "/dev/sdf"
  volume_id   = aws_ebs_volume.data.id
  instance_id = aws_instance.this.id

  stop_instance_before_detaching = true
}

resource "aws_instance" "this" {
  ami                    = data.aws_ssm_parameter.image.insecure_value
  instance_type          = local.instance_types[var.architecture]
  subnet_id              = var.subnet_id
  vpc_security_group_ids = [aws_security_group.this.id]
  iam_instance_profile   = aws_iam_instance_profile.this.name

  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/start.sh.tftpl", {
    source      = "s3://${var.bucket.name}/${local.prefix}"
    region      = data.aws_region.current.region
    machine     = var.architecture == "arm64" ? "aarch64" : "x86_64"
    environment = var.name
    topic_arn   = var.topic_arn
  })

  metadata_options {
    http_tokens = "required"
    # One more than the instances of the API have: Prometheus asks for its credentials from inside a container.
    http_put_response_hop_limit = 2
  }

  root_block_device {
    volume_type = "gp3"
    encrypted   = true
  }

  tags = { Name = "${var.name}-monitoring" }

  # A new Amazon Linux comes with the next change of a file. Without this every plan would replace the instance.
  lifecycle {
    ignore_changes = [ami]
  }

  depends_on = [aws_s3_object.files, aws_iam_role_policy.this]
}

# Who watches the watchman.
resource "aws_cloudwatch_metric_alarm" "down" {
  alarm_name          = "${var.name}-monitoring-down"
  alarm_description   = "Prometheus and Grafana are gone. The shop does not notice. Runbook: Monitoring is down"
  namespace           = "AWS/EC2"
  metric_name         = "StatusCheckFailed"
  dimensions          = { InstanceId = aws_instance.this.id }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 5
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "breaching"
  alarm_actions       = [var.topic_arn]
  ok_actions          = [var.topic_arn]
}
