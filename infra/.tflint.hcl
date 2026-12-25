# What terraform validate does not see: instance types that do not exist, names that AWS refuses, unused variables.

config {
  # The modules are checked with what the configurations give them.
  call_module_type = "local"
}

plugin "terraform" {
  enabled = true
  preset  = "recommended"
}

# The configurations pin Terraform and the provider. Only they use the modules, so versions in the modules too would
# just be ten more places to forget.
rule "terraform_required_version" {
  enabled = false
}

rule "terraform_required_providers" {
  enabled = false
}

# The version that ci/tools/Dockerfile puts into the image.
plugin "aws" {
  enabled = true
  version = "0.50.0"
  source  = "github.com/terraform-linters/tflint-ruleset-aws"
}
