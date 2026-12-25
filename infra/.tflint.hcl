# What terraform validate does not see: instance types that do not exist, names that AWS refuses, unused variables.

plugin "terraform" {
  enabled = true
  preset  = "recommended"
}

# The version that ci/tools/Dockerfile puts into the image.
plugin "aws" {
  enabled = true
  version = "0.50.0"
  source  = "github.com/terraform-linters/tflint-ruleset-aws"
}
