# One environment. Staging, production and the emulator on a laptop are this same configuration with other variables.

locals {
  name = "pos-${var.environment}"

  boundary = data.aws_iam_policy.boundary.arn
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
  clients    = {}

  instance_class       = var.database.instance_class
  multi_az             = var.database.multi_az
  is_protected         = var.is_protected
  password_version     = var.password_version
  working_hours        = var.working_hours
  permissions_boundary = local.boundary
}
