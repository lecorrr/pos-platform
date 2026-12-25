account     = "222222222222"
environment = "staging"
host        = "pos.staging.example.com"
zone        = "staging.example.com"
alarm_email = "oncall@example.com"

capacity     = { min = 1, max = 2 }
database     = { instance_class = "db.t4g.micro", multi_az = false }
nat_gateways = 1

is_protected = false
log_days     = 14

working_hours = { start = 8, stop = 20, time_zone = "Europe/Kyiv" }
