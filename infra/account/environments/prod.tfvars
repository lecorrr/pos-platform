account                = "333333333333"
zone                   = "example.com"
pipeline_principals    = ["arn:aws:iam::111111111111:role/jenkins"]
monthly_budget_dollars = 300
budget_email           = "oncall@example.com"

# The output name_servers of staging goes here, see docs/aws.md.
delegated_zones = {
  # "staging.example.com" = ["ns-1.awsdns-01.com", "ns-2.awsdns-02.net", "ns-3.awsdns-03.org", "ns-4.awsdns-04.co.uk"]
}
