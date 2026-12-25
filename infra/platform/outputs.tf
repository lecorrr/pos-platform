output "release" {
  value = var.release
}

output "office_address" {
  value = local.office_address
}

output "receipts_address" {
  value = local.receipts_address
}

output "operator_function" {
  value = module.operator.function_name
}

output "schema_version" {
  value = module.operator.schema_version
}
