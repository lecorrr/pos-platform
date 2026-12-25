account     = "222222222222"
environment = "staging"
host        = "pos.staging.example.com"
zone        = "staging.example.com"

database     = { instance_class = "db.t4g.micro", multi_az = false }
nat_gateways = 1

is_protected = false

working_hours = { start = 8, stop = 20, time_zone = "Europe/Kyiv" }
