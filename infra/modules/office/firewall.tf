# A firewall in front of the page and the API. The API protects its sign-in itself, see access/. This is for floods.

resource "aws_wafv2_web_acl" "this" {
  name        = "${var.name}-office"
  description = "Slows down floods and drops requests that only an attacker sends"
  scope       = "CLOUDFRONT"

  default_action {
    allow {}
  }

  # All tills of a store share one address, and a chain may even have one for all of its stores. A till that is refused
  # sells on and tries again later.
  rule {
    name     = "too-many-requests"
    priority = 1

    action {
      block {
        custom_response {
          response_code = 429
        }
      }
    }

    statement {
      rate_based_statement {
        limit                 = var.requests_per_address
        evaluation_window_sec = 300
        aggregate_key_type    = "IP"
      }
    }

    visibility_config {
      cloudwatch_metrics_enabled = true
      metric_name                = "too-many-requests"
      sampled_requests_enabled   = false
    }
  }

  # Not the common rule set: it refuses bodies above 8 KB, and a journal is larger than that.
  rule {
    name     = "known-bad-inputs"
    priority = 2

    override_action {
      none {}
    }

    statement {
      managed_rule_group_statement {
        vendor_name = "AWS"
        name        = "AWSManagedRulesKnownBadInputsRuleSet"
      }
    }

    visibility_config {
      cloudwatch_metrics_enabled = true
      metric_name                = "known-bad-inputs"
      sampled_requests_enabled   = false
    }
  }

  visibility_config {
    cloudwatch_metrics_enabled = true
    metric_name                = "${var.name}-office"
    sampled_requests_enabled   = false
  }
}
