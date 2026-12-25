# One environment. Staging, production and the emulator on a laptop are this same configuration with other variables.

locals {
  name = "pos-${var.environment}"

  # The emulator speaks plain HTTP.
  https = var.emulator == null

  hosts = {
    office   = var.host
    receipts = "receipts.${var.host}"
    # Only on the certificate of the load balancer and in no DNS, see the module office.
    api = "api.${var.host}"
  }

  office_address   = local.https ? "https://${local.hosts.office}" : "http://${local.hosts.office}:4566"
  receipts_address = local.https ? "https://${local.hosts.receipts}" : "http://${local.hosts.receipts}:4566"

  # What the pipeline has put into the account, see infra/account and ci/publish.sh.
  code = {
    bucket = data.aws_s3_bucket.releases.bucket
    prefix = "releases/${var.release}"
  }

  # The API and the operator both have the certificates of RDS beside them. The emulator's database has no TLS.
  jdbc = "jdbc:postgresql://${module.database.address}:${module.database.port}/pos"
  tls = {
    api      = local.https ? "?sslmode=verify-full&sslrootcert=/opt/pos/rds-ca.pem" : ""
    operator = local.https ? "?sslmode=verify-full&sslrootcert=/var/task/rds-ca.pem" : ""
  }

  boundary = data.aws_iam_policy.boundary.arn
}

data "aws_caller_identity" "current" {}

data "aws_s3_bucket" "releases" {
  bucket = "pos-${data.aws_caller_identity.current.account_id}-releases"
}

data "aws_ecr_repository" "api" {
  name = "pos-api"
}

# Every role here has this limit, and the pipeline cannot make one without it, see infra/account.
data "aws_iam_policy" "boundary" {
  name = "pos-boundary"
}

module "network" {
  source = "../modules/network"

  name         = local.name
  nat_gateways = var.nat_gateways
}

module "database" {
  source = "../modules/database"

  name       = local.name
  vpc_id     = module.network.vpc_id
  subnet_ids = module.network.database_subnet_ids
  clients = {
    api      = module.api.security_group_id
    operator = module.operator.security_group_id
  }

  instance_class       = var.database.instance_class
  multi_az             = var.database.multi_az
  is_protected         = var.is_protected
  password_version     = var.password_version
  working_hours        = var.working_hours
  permissions_boundary = local.boundary
}

module "operator" {
  source = "../modules/operator"

  name                 = local.name
  release              = var.release
  code                 = local.code
  architecture         = var.architecture
  permissions_boundary = local.boundary
  vpc_id               = module.network.vpc_id
  subnet_ids           = module.network.private_subnet_ids
  password_version     = var.password_version

  database = {
    url               = "${local.jdbc}${local.tls.operator}"
    owner             = module.database.owner
    port              = module.database.port
    security_group_id = module.database.security_group_id
    owner_secret_arn  = module.database.owner_secret_arn
    app_secret_arn    = module.database.app_secret_arn
  }
}

module "receipts" {
  source = "../modules/receipts"

  name                 = local.name
  host                 = local.hosts.receipts
  certificate_arn      = aws_acm_certificate_validation.this.certificate_arn
  code                 = local.code
  architecture         = var.architecture
  permissions_boundary = local.boundary
  receipt_days         = var.receipt_days
  https                = local.https
  is_protected         = var.is_protected
}

module "settlements" {
  source = "../modules/settlements"

  name           = local.name
  office_address = local.office_address
  https          = local.https
  is_protected   = var.is_protected
}

module "api" {
  source = "../modules/api"

  name                 = local.name
  release              = var.release
  schema_version       = module.operator.schema_version
  password_version     = var.password_version
  image                = "${data.aws_ecr_repository.api.repository_url}:${var.release}"
  repository_arn       = data.aws_ecr_repository.api.arn
  architecture         = var.architecture
  instance_type        = var.instance_type
  capacity             = var.capacity
  working_hours        = var.working_hours
  stand_ins            = local.https ? [] : var.emulator.api_containers
  permissions_boundary = local.boundary

  vpc_id                     = module.network.vpc_id
  subnet_ids                 = module.network.private_subnet_ids
  certificate_arn            = local.https ? aws_acm_certificate_validation.this.certificate_arn : null
  database_security_group_id = module.database.security_group_id
  receipts_queue_arn         = module.receipts.queue.arn

  secret = {
    name = module.database.app_secret_name
    arn  = module.database.app_secret_arn
  }

  settlements = {
    bucket_arn = module.settlements.bucket.arn
    queue_arn  = module.settlements.queue.arn
  }

  environment = {
    POS_DB_URL             = "${local.jdbc}${local.tls.api}"
    POS_RECEIPTS_QUEUE     = module.receipts.queue.name
    POS_RECEIPTS_ADDRESS   = local.receipts_address
    POS_SETTLEMENTS_BUCKET = module.settlements.bucket.name
    POS_SETTLEMENTS_QUEUE  = module.settlements.queue.name
    POS_SECURE_COOKIES     = local.https
  }

  log_days         = var.log_days
  alarm_topic_arns = [aws_sns_topic.alarms.arn]
  is_protected     = var.is_protected
}

module "office" {
  source = "../modules/office"

  name                 = local.name
  host                 = local.hosts.office
  certificate_arn      = aws_acm_certificate_validation.this.certificate_arn
  load_balancer        = module.api.load_balancer
  api_certificate_name = local.hosts.api
  upload_address       = local.https ? "https://${module.settlements.bucket.domain_name}" : var.emulator.address
  requests_per_address = var.requests_per_address
  https                = local.https
}

module "alarms" {
  source = "../modules/alarms"

  name          = local.name
  topic_arns    = [aws_sns_topic.alarms.arn]
  host          = local.hosts.office
  https         = local.https
  is_always_on  = var.working_hours == null
  load_balancer = module.api.load_balancer.arn_suffix
  database      = module.database.identifier
  queues        = { receipts = module.receipts.queue, settlements = module.settlements.queue }
}

module "monitoring" {
  source = "../modules/monitoring"

  name                  = local.name
  files                 = "${path.root}/../../monitoring"
  bucket                = { name = data.aws_s3_bucket.releases.bucket, arn = data.aws_s3_bucket.releases.arn }
  architecture          = var.architecture
  permissions_boundary  = local.boundary
  vpc_id                = module.network.vpc_id
  subnet_id             = module.network.private_subnet_ids[0]
  api_security_group_id = module.api.security_group_id
  topic_arn             = aws_sns_topic.alarms.arn
}

# Alarms go to people through this topic.
resource "aws_sns_topic" "alarms" {
  name = "${local.name}-alarms"
}

resource "aws_sns_topic_subscription" "email" {
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = var.alarm_email
}
