# The machine of Jenkins, in an account of its own. It has no keys and no open port, only a role that may take on the
# one of the pipeline in the accounts of the platform. People reach it through Session Manager, see docs/jenkins.md.
# An administrator applies this by hand, and rarely.

data "aws_region" "current" {}

data "aws_ssm_parameter" "image" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

# The network: one subnet with a way out. A NAT gateway would cost more than half of what the machine does, and a
# public address is no door as long as nothing may connect to it.

resource "aws_vpc" "this" {
  cidr_block           = "10.1.0.0/24"
  enable_dns_support   = true
  enable_dns_hostnames = true

  tags = { Name = "jenkins" }
}

resource "aws_default_security_group" "closed" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "jenkins-default-closed" }
}

resource "aws_subnet" "this" {
  vpc_id     = aws_vpc.this.id
  cidr_block = aws_vpc.this.cidr_block

  tags = { Name = "jenkins" }
}

resource "aws_internet_gateway" "this" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "jenkins" }
}

resource "aws_default_route_table" "this" {
  default_route_table_id = aws_vpc.this.default_route_table_id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.this.id
  }

  tags = { Name = "jenkins" }
}

resource "aws_security_group" "this" {
  name        = "jenkins"
  description = "Jenkins. Nothing may connect"
  vpc_id      = aws_vpc.this.id
}

resource "aws_vpc_security_group_egress_rule" "https" {
  security_group_id = aws_security_group.this.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "GitHub, AWS, packages, container images, and staging for the tests"
}

# The password of admin. The value is in no state: it goes from one of AWS's services into the other.

ephemeral "aws_secretsmanager_random_password" "admin" {
  password_length     = 24
  exclude_punctuation = true
}

resource "aws_secretsmanager_secret" "admin" {
  name        = "jenkins/admin"
  description = "The password of admin in Jenkins"
}

resource "aws_secretsmanager_secret_version" "admin" {
  secret_id                = aws_secretsmanager_secret.admin.id
  secret_string_wo         = ephemeral.aws_secretsmanager_random_password.admin.random_password
  secret_string_wo_version = var.password_version
}

# Its role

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
  # The accounts of the platform trust it by this name, see infra/account/environments.
  name               = "jenkins"
  assume_role_policy = data.aws_iam_policy_document.trust.json
}

resource "aws_iam_instance_profile" "this" {
  name = "jenkins"
  role = aws_iam_role.this.name
}

resource "aws_iam_role_policy_attachment" "session_manager" {
  role       = aws_iam_role.this.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

data "aws_iam_policy_document" "this" {
  statement {
    sid       = "DeployAsThePipeline"
    actions   = ["sts:AssumeRole"]
    resources = var.pipeline_roles
  }

  statement {
    sid       = "ReadThePasswordOfAdmin"
    actions   = ["secretsmanager:GetSecretValue"]
    resources = [aws_secretsmanager_secret.admin.arn]
  }
}

resource "aws_iam_role_policy" "this" {
  name   = "jenkins"
  role   = aws_iam_role.this.id
  policy = data.aws_iam_policy_document.this.json
}

# The machine

# Builds, checkouts and images survive a new instance. Nothing in there is irreplaceable: the settings are in the
# repository, and the releases in the accounts.
resource "aws_ebs_volume" "data" {
  availability_zone = aws_subnet.this.availability_zone
  type              = "gp3"
  size              = 100
  encrypted         = true

  tags = { Name = "jenkins" }
}

resource "aws_volume_attachment" "data" {
  device_name = "/dev/sdf"
  volume_id   = aws_ebs_volume.data.id
  instance_id = aws_instance.this.id

  stop_instance_before_detaching = true
}

resource "aws_instance" "this" {
  ami                         = data.aws_ssm_parameter.image.insecure_value
  instance_type               = var.instance_type
  subnet_id                   = aws_subnet.this.id
  vpc_security_group_ids      = [aws_security_group.this.id]
  iam_instance_profile        = aws_iam_instance_profile.this.name
  associate_public_ip_address = true

  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/start.sh.tftpl", {
    repository = var.repository
    region     = data.aws_region.current.region
    # Not the password, only which one: a new one makes a new instance, and that reads it.
    secret  = aws_secretsmanager_secret.admin.name
    version = aws_secretsmanager_secret_version.admin.secret_string_wo_version
  })

  metadata_options {
    # Whoever gets a program on this machine to fetch an address for them does not get its credentials.
    http_tokens = "required"
  }

  root_block_device {
    volume_type = "gp3"
    encrypted   = true
  }

  tags = { Name = "jenkins" }

  # A new Amazon Linux comes with the next change. Without this every plan would replace the instance.
  lifecycle {
    ignore_changes = [ami]
  }

  depends_on = [aws_default_route_table.this, aws_iam_role_policy.this]
}
