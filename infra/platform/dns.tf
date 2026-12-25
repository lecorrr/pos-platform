# Names and the certificate for them. The zone is made once per account, see infra/account.

data "aws_route53_zone" "this" {
  name = var.zone
}

resource "aws_acm_certificate" "this" {
  domain_name               = local.hosts.office
  subject_alternative_names = [local.hosts.receipts, local.hosts.api]
  validation_method         = "DNS"

  lifecycle {
    create_before_destroy = true
  }
}

locals {
  # Asked for by host, because the hosts are known before there is a certificate and what it wants to see is not.
  validations = {
    for name, host in local.hosts :
    name => one([for option in aws_acm_certificate.this.domain_validation_options : option if option.domain_name == host])
  }
}

resource "aws_route53_record" "certificate" {
  for_each = local.hosts

  zone_id = data.aws_route53_zone.this.zone_id
  name    = local.validations[each.key].resource_record_name
  type    = local.validations[each.key].resource_record_type
  records = [local.validations[each.key].resource_record_value]
  ttl     = 300

  allow_overwrite = true
}

resource "aws_acm_certificate_validation" "this" {
  certificate_arn         = aws_acm_certificate.this.arn
  validation_record_fqdns = [for record in aws_route53_record.certificate : record.fqdn]
}

resource "aws_route53_record" "hosts" {
  for_each = merge([
    for type in ["A", "AAAA"] : {
      "office ${type}"   = { host = local.hosts.office, type = type, distribution = module.office.distribution }
      "receipts ${type}" = { host = local.hosts.receipts, type = type, distribution = module.receipts.distribution }
    }
  ]...)

  zone_id = data.aws_route53_zone.this.zone_id
  name    = each.value.host
  type    = each.value.type

  alias {
    name                   = each.value.distribution.domain_name
    zone_id                = each.value.distribution.hosted_zone_id
    evaluate_target_health = false
  }
}
