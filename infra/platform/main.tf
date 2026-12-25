# One environment. Staging, production and the emulator on a laptop are this same configuration with other variables.

locals {
  name = "pos-${var.environment}"
}

module "network" {
  source = "../modules/network"

  name         = local.name
  nat_gateways = var.nat_gateways
}
