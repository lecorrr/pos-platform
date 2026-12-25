account     = "333333333333"
environment = "prod"
host        = "pos.example.com"
zone        = "example.com"
alarm_email = "oncall@example.com"

# Two of everything that a shop would miss.
capacity = { min = 2, max = 6 }
database = { instance_class = "db.t4g.medium", multi_az = true }

# One, although the network has two zones: while it is gone nothing starts and receipts wait, but tills keep selling
# and hand over their sales afterwards. See docs/costs.md.
nat_gateways = 1

is_protected = true
