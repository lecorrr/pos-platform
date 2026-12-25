# One environment. Staging, production and the emulator on a laptop are this same configuration with other variables.

locals {
  name = "pos-${var.environment}"

  # The emulator speaks plain HTTP.
  https = var.emulator == null

  hosts = {
    office   = var.host
    receipts = "receipts.${var.host}"
    # Only on the certificate of the load balancer, and in no DNS.
    api = "api.${var.host}"
  }

  office_address   = local.https ? "https://${local.hosts.office}" : "http://${local.hosts.office}:4566"
  receipts_address = local.https ? "https://${local.hosts.receipts}" : "http://${local.hosts.receipts}:4566"

  # What the pipeline has put into the account, see infra/account.
  code = {
    bucket = data.aws_s3_bucket.releases.bucket
    prefix = "releases/${var.release}"
  }

  # The operator has the certificates of RDS beside it. The database of the emulator has no TLS.
  jdbc = "jdbc:postgresql://${module.database.address}:${module.database.port}/pos"
  tls = {
    operator = local.https ? "?sslmode=verify-full&sslrootcert=/var/task/rds-ca.pem" : ""
  }

  boundary = data.aws_iam_policy.boundary.arn
}

data "aws_caller_identity" "current" {}

data "aws_s3_bucket" "releases" {
  bucket = "pos-${data.aws_caller_identity.current.account_id}-releases"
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
